package com.navi.engine

import android.content.Context
import android.content.SharedPreferences

object NaviConfig {
    private const val PREFS_NAME = "navi_engine_prefs"

    const val PROVIDER_OPENROUTER = "OpenRouter"
    const val PROVIDER_OLLAMA = "Ollama"

    const val DEFAULT_OPENROUTER_MODEL = "meta-llama/llama-3.3-70b-instruct:free"
    const val DEFAULT_OLLAMA_URL = "http://192.168.1.10:11434/api/generate"
    const val FALLBACK_OLLAMA_URL = "http://127.0.0.1:11434/api/generate"
    const val DEFAULT_OLLAMA_MODEL = "llama3"
    const val DEFAULT_OSINT_URL = "http://127.0.0.1:8788"
    const val FALLBACK_OSINT_URL = "http://192.168.1.20:8788"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @JvmStatic
    fun getAiProvider(context: Context): String =
        prefs(context).getString("ai_provider", PROVIDER_OPENROUTER) ?: PROVIDER_OPENROUTER

    @JvmStatic
    fun setAiProvider(context: Context, provider: String) {
        prefs(context).edit().putString("ai_provider", provider).apply()
    }

    @JvmStatic
    fun getOpenRouterApiKey(context: Context): String =
        prefs(context).getString("openrouter_api_key", "") ?: ""

    @JvmStatic
    fun setOpenRouterApiKey(context: Context, key: String) {
        prefs(context).edit().putString("openrouter_api_key", key.trim()).apply()
    }

    @JvmStatic
    fun getOpenRouterModel(context: Context): String =
        prefs(context).getString("openrouter_model", DEFAULT_OPENROUTER_MODEL)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_OPENROUTER_MODEL

    @JvmStatic
    fun setOpenRouterModel(context: Context, model: String) {
        prefs(context).edit().putString("openrouter_model", model.trim()).apply()
    }

    @JvmStatic
    fun getOllamaUrl(context: Context): String =
        prefs(context).getString("ollama_url", DEFAULT_OLLAMA_URL)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_OLLAMA_URL

    @JvmStatic
    fun setOllamaUrl(context: Context, url: String) {
        prefs(context).edit().putString("ollama_url", url.trim()).apply()
    }

    @JvmStatic
    fun getOllamaModel(context: Context): String =
        prefs(context).getString("ollama_model", DEFAULT_OLLAMA_MODEL)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_OLLAMA_MODEL

    @JvmStatic
    fun setOllamaModel(context: Context, model: String) {
        prefs(context).edit().putString("ollama_model", model.trim()).apply()
    }

    @JvmStatic
    fun getOsintApiUrl(context: Context): String =
        prefs(context).getString("osint_api_url", DEFAULT_OSINT_URL)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_OSINT_URL

    @JvmStatic
    fun setOsintApiUrl(context: Context, url: String) {
        prefs(context).edit().putString("osint_api_url", url.trim()).apply()
    }

    @JvmStatic
    fun isStripExifEnabled(context: Context): Boolean =
        prefs(context).getBoolean("strip_exif_on_send", true)

    @JvmStatic
    fun setStripExifEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("strip_exif_on_send", enabled).apply()
    }

    @JvmStatic
    fun isRelayOnlyCalls(context: Context): Boolean =
        prefs(context).getBoolean("relay_only_calls", true)

    @JvmStatic
    fun setRelayOnlyCalls(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("relay_only_calls", enabled).apply()
    }

    @JvmStatic
    fun isRadarEnabled(context: Context): Boolean =
        prefs(context).getBoolean("radar_enabled", true)

    @JvmStatic
    fun setRadarEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("radar_enabled", enabled).apply()
    }

    @JvmStatic
    fun isTrackerEnabled(context: Context): Boolean =
        prefs(context).getBoolean("tracker_enabled", true)

    @JvmStatic
    fun setTrackerEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("tracker_enabled", enabled).apply()
    }
}
