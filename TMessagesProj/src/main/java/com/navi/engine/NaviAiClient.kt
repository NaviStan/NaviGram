package com.navi.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object NaviAiClient {
    enum class Mode(val promptPrefix: String) {
        SUMMARY("Сделай краткую выжимку следующего текста на русском языке:\n\n"),
        TRANSLATE("Переведи следующий текст на русский язык (если он уже на русском — на английский):\n\n"),
        REPLY("Предложи 3 кратких, уместных варианта ответа на следующее сообщение на русском языке:\n\n"),
        OCR_ANALYZE("Проанализируй текст/содержимое, извлеки ключевые факты, даты, контакты и выводы на русском языке:\n\n")
    }

    interface Callback {
        fun onSuccess(result: String)
        fun onError(error: String)
    }

    private val executor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())

    @JvmStatic
    fun analyzeMessage(context: Context, text: String, mode: Mode, callback: Callback) {
        ask(context, mode.promptPrefix + text, null, callback)
    }

    @JvmStatic
    fun draftReplyWithTone(context: Context, text: String, tone: String, callback: Callback) {
        val prompt = "Напиши готовый ответ на следующее сообщение в тоне «$tone» на русском языке. " +
            "Верни только текст ответа без лишних пояснений:\n\n$text"
        ask(context, prompt, null, callback)
    }

    @JvmStatic
    fun analyzeArchetype(context: Context, sampleMessages: String, callback: Callback) {
        val prompt = "На основе стиля общения пользователя за последние 90 дней определи его «Telegram-архетип» " +
            "(название архетипа, 3 сильные стороны, стиль коммуникации и краткий совет) на русском языке:\n\n$sampleMessages"
        ask(context, prompt, null, callback)
    }

    @JvmStatic
    fun handleCommand(context: Context, commandLine: String, recentMessages: List<String>, callback: Callback) {
        val trimmed = commandLine.trim()
        when {
            trimmed.startsWith("/summary") -> {
                val n = trimmed.removePrefix("/summary").trim().toIntOrNull()?.coerceIn(1, 100) ?: 20
                val slice = recentMessages.takeLast(n).joinToString("\n")
                ask(context, "Сделай краткую выжимку последних $n сообщений чата на русском:\n\n$slice", null, callback)
            }
            trimmed.startsWith("/extract") -> {
                val arg = trimmed.removePrefix("/extract").trim()
                val source = arg.ifBlank { recentMessages.takeLast(15).joinToString("\n") }
                ask(context, "Извлеки все структурированные данные (ссылки, контакты, даты, задачи, суммы) на русском:\n\n$source", null, callback)
            }
            trimmed.startsWith("/ollama") -> {
                val prompt = trimmed.removePrefix("/ollama").trim()
                ask(context, prompt, NaviConfig.PROVIDER_OLLAMA, callback)
            }
            trimmed.startsWith("/ask") -> {
                val prompt = trimmed.removePrefix("/ask").trim()
                ask(context, prompt, null, callback)
            }
            else -> ask(context, trimmed, null, callback)
        }
    }

    @JvmStatic
    fun ask(context: Context, prompt: String, forceProvider: String?, callback: Callback) {
        val appCtx = context.applicationContext
        executor.execute {
            try {
                val provider = forceProvider ?: NaviConfig.getAiProvider(appCtx)
                val response = if (provider == NaviConfig.PROVIDER_OLLAMA) {
                    callOllamaWithFallback(appCtx, prompt)
                } else {
                    callOpenRouter(appCtx, prompt)
                }
                mainHandler.post { callback.onSuccess(response) }
            } catch (e: Exception) {
                mainHandler.post { callback.onError(e.message ?: "Ошибка ИИ-запроса") }
            }
        }
    }

    private fun callOpenRouter(context: Context, prompt: String): String {
        val apiKey = NaviConfig.getOpenRouterApiKey(context)
        if (apiKey.isBlank()) {
            throw IllegalStateException("Не задан OpenRouter API Key (Настройки → NAVI Engine)")
        }
        val model = NaviConfig.getOpenRouterModel(context)
        val payload = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("content", prompt)
            }))
        }
        val raw = postJson(
            urlStr = "https://openrouter.ai/api/v1/chat/completions",
            body = payload.toString(),
            headers = mapOf(
                "Authorization" to "Bearer $apiKey",
                "HTTP-Referer" to "https://github.com/NaviStan/NaviGram",
                "X-Title" to "NaviGram"
            ),
            timeoutMs = 25000
        )
        val json = JSONObject(raw)
        val choices = json.optJSONArray("choices")
        if (choices != null && choices.length() > 0) {
            return choices.getJSONObject(0).getJSONObject("message").optString("content", raw)
        }
        return raw
    }

    private fun callOllamaWithFallback(context: Context, prompt: String): String {
        val primary = NaviConfig.getOllamaUrl(context)
        val model = NaviConfig.getOllamaModel(context)
        val payload = JSONObject().apply {
            put("model", model)
            put("prompt", prompt)
            put("stream", false)
        }.toString()

        return try {
            val raw = postJson(primary, payload, emptyMap(), 20000)
            JSONObject(raw).optString("response", raw)
        } catch (firstErr: Exception) {
            if (primary != NaviConfig.FALLBACK_OLLAMA_URL) {
                val raw = postJson(NaviConfig.FALLBACK_OLLAMA_URL, payload, emptyMap(), 20000)
                JSONObject(raw).optString("response", raw)
            } else {
                throw firstErr
            }
        }
    }

    private fun postJson(urlStr: String, body: String, headers: Map<String, String>, timeoutMs: Int): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${conn.responseCode}: $text")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }
}
