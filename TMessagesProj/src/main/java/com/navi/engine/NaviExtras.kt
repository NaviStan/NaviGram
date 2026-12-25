package com.navi.engine

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import tw.nekomimi.nekogram.NekoConfig
import tw.nekomimi.nekogram.utils.AyuGhostConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

object NaviExtras {

    const val DEFAULT_CALL_SERVER = "https://meet.jit.si"

    @JvmStatic
    fun getCallServerUrl(context: Context): String =
        context.applicationContext
            .getSharedPreferences("navi_engine_prefs", Context.MODE_PRIVATE)
            .getString("call_server_url", DEFAULT_CALL_SERVER)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_CALL_SERVER

    @JvmStatic
    fun setCallServerUrl(context: Context, url: String) {
        context.applicationContext
            .getSharedPreferences("navi_engine_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("call_server_url", url.trim().trimEnd('/'))
            .apply()
    }

    /**
     * One-Tap Privacy Settings: мгновенно включает максимальный профиль приватности NaviGram.
     */
    @JvmStatic
    fun applyOneTapPrivacy(context: Context, account: Int) {
        AyuGhostConfig.setGhostMode(account, true)
        AyuGhostConfig.saveDeletedMessages[account] = true
        AyuGhostConfig.saveTtlMedia[account] = true
        AyuGhostConfig.saveEditedMessages[account] = true
        AyuGhostConfig.putBoolean(account, "saveDeletedMessages", true)
        AyuGhostConfig.putBoolean(account, "saveTtlMedia", true)
        AyuGhostConfig.putBoolean(account, "saveEditedMessages", true)

        NekoConfig.hideProxySponsorChannel.setConfigBool(true)
        NekoConfig.hideSponsoredMessage.setConfigBool(true)
        NekoConfig.ignoreContentRestrictions.setConfigBool(true)
        NekoConfig.proxyAutoSwitch.setConfigBool(true)

        NaviConfig.setStripExifEnabled(context, true)
        NaviConfig.setRelayOnlyCalls(context, true)
    }

    /**
     * NaviGram Calls / Call Links: генерирует защищённую ссылку-приглашение на аудио/видеозвонок
     * (работает даже там, где заблокированы звонки Telegram, и не требует установки клиента).
     */
    @JvmStatic
    fun createCallLink(context: Context): String {
        val base = getCallServerUrl(context).trimEnd('/')
        val roomId = "NaviGram-" + UUID.randomUUID().toString().replace("-", "").take(12)
        val link = "$base/$roomId"
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("NaviGram Call Link", link))
        return link
    }

    /**
     * Export to LLM: формирует чистый Markdown-контекст переписки для вставки в любую ИИ-модель.
     */
    @JvmStatic
    fun exportToLlmMarkdown(context: Context, title: String, messages: List<String>): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val sb = StringBuilder()
        sb.append("# Chat Export for LLM: ").append(title).append("\n")
        sb.append("Exported at: ").append(sdf.format(Date())).append("\n\n")
        sb.append("## Messages\n")
        for (msg in messages) {
            sb.append("- ").append(msg.replace("\n", " ")).append("\n")
        }
        sb.append("\n## Task\nПроанализируй переписку, выдели ключевые темы, договорённости и риски.\n")
        val result = sb.toString()
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("NaviGram LLM Export", result))
        return result
    }

    /**
     * Voice Input: создаёт Intent для потокового распознавания речи в текст (ru-RU).
     */
    @JvmStatic
    fun createVoiceInputIntent(): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Говорите — NaviGram переведёт речь в текст")
        }
    }
}
