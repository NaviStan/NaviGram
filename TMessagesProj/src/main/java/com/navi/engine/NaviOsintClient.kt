package com.navi.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

object NaviOsintClient {
    private const val TIMEOUT_MS = 15000
    private val executor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())

    interface Callback {
        fun onSuccess(result: String)
        fun onError(error: String)
    }

    @JvmStatic
    fun lookup(context: Context, query: String, targetUserId: Long, callback: Callback) {
        val appCtx = context.applicationContext
        executor.execute {
            try {
                val primary = NaviConfig.getOsintApiUrl(appCtx).trimEnd('/')
                val encoded = URLEncoder.encode(query, "UTF-8")
                val response = try {
                    httpGet("$primary/lookup?q=$encoded")
                } catch (firstErr: Exception) {
                    val fallback = NaviConfig.FALLBACK_OSINT_URL.trimEnd('/')
                    if (primary != fallback) {
                        httpGet("$fallback/lookup?q=$encoded")
                    } else {
                        throw firstErr
                    }
                }
                NaviDatabase.getInstance(appCtx).saveOsintResult(query, targetUserId, response)
                mainHandler.post { callback.onSuccess(response) }
            } catch (e: Exception) {
                mainHandler.post { callback.onError(e.message ?: "Ошибка OSINT-запроса") }
            }
        }
    }

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
        }
        try {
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
