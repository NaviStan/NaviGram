package org.telegram.ui.NaviEngine;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;

public final class NaviConfig {

    public static final String PREFS_NAME = "navi_engine";

    public static final String PROVIDER_GEMINI = "gemini";
    public static final String PROVIDER_OPENROUTER = "openrouter";
    public static final String PROVIDER_BRIDGE = "bridge";

    public static final String MODEL_GEMINI_FLASH = "gemini-2.5-flash";
    public static final String MODEL_GEMINI_PRO = "gemini-2.5-pro";
    public static final String MODEL_OPENROUTER_AUTO = "openrouter/auto";

    public static final String DEFAULT_TONE = "кратко и по делу";
    public static final String BRIDGE_PRESET_LAN = "http://192.168.1.10:8090";
    public static final String BRIDGE_PRESET_LOCAL = "http://127.0.0.1:8090";

    public static final String THEME_NICEGRAM_BLUE = "nicegram_blue";
    public static final String THEME_STEALTH_GRAPHITE = "stealth_graphite";
    public static final String THEME_TACTICAL_DARK = "tactical_dark";

    private NaviConfig() {
    }

    private static SharedPreferences prefs() {
        Context ctx = ApplicationLoader.applicationContext;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static String getAiProvider() {
        String val = prefs().getString("ai_provider", PROVIDER_GEMINI);
        if (val == null || val.trim().isEmpty()) {
            return PROVIDER_GEMINI;
        }
        return val.trim();
    }

    public static void setAiProvider(String provider) {
        if (provider == null) provider = PROVIDER_GEMINI;
        prefs().edit().putString("ai_provider", provider.trim()).apply();
    }

    public static String getGeminiApiKey() {
        String val = prefs().getString("gemini_api_key", "");
        return val == null ? "" : val.trim();
    }

    public static void setGeminiApiKey(String key) {
        prefs().edit().putString("gemini_api_key", key == null ? "" : key.trim()).apply();
    }

    public static String getOpenRouterKey() {
        String val = prefs().getString("openrouter_key", "");
        return val == null ? "" : val.trim();
    }

    public static void setOpenRouterKey(String key) {
        prefs().edit().putString("openrouter_key", key == null ? "" : key.trim()).apply();
    }

    public static String getAiModel() {
        String val = prefs().getString("ai_model", MODEL_GEMINI_FLASH);
        return (val == null || val.trim().isEmpty()) ? MODEL_GEMINI_FLASH : val.trim();
    }

    public static void setAiModel(String model) {
        prefs().edit().putString("ai_model", (model == null || model.trim().isEmpty()) ? MODEL_GEMINI_FLASH : model.trim()).apply();
    }

    public static String getAiTone() {
        String val = prefs().getString("ai_tone", DEFAULT_TONE);
        return (val == null || val.trim().isEmpty()) ? DEFAULT_TONE : val.trim();
    }

    public static void setAiTone(String tone) {
        prefs().edit().putString("ai_tone", (tone == null || tone.trim().isEmpty()) ? DEFAULT_TONE : tone.trim()).apply();
    }

    public static String getBridgeUrl() {
        String val = prefs().getString("bridge_url", "");
        if (val == null) return "";
        String trimmed = val.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    public static void setBridgeUrl(String url) {
        String clean = url == null ? "" : url.trim();
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        prefs().edit().putString("bridge_url", clean).apply();
    }

    public static boolean isGhostPro() {
        return prefs().getBoolean("ghost_pro", true);
    }

    public static void setGhostPro(boolean enabled) {
        prefs().edit().putBoolean("ghost_pro", enabled).apply();
    }

    public static boolean isStripExif() {
        return prefs().getBoolean("strip_exif", true);
    }

    public static void setStripExif(boolean enabled) {
        prefs().edit().putBoolean("strip_exif", enabled).apply();
    }

    public static boolean isAutoSaveTtl() {
        return prefs().getBoolean("auto_save_ttl", true);
    }

    public static void setAutoSaveTtl(boolean enabled) {
        prefs().edit().putBoolean("auto_save_ttl", enabled).apply();
    }

    public static boolean isWatchlistEnabled() {
        return prefs().getBoolean("watchlist_enabled", true);
    }

    public static void setWatchlistEnabled(boolean enabled) {
        prefs().edit().putBoolean("watchlist_enabled", enabled).apply();
    }

    public static boolean isNicegramBottomBar() {
        return prefs().getBoolean("nicegram_bottom_bar", true);
    }

    public static void setNicegramBottomBar(boolean enabled) {
        prefs().edit().putBoolean("nicegram_bottom_bar", enabled).apply();
    }

    public static String getThemePreset() {
        String val = prefs().getString("nicegram_theme_preset", THEME_NICEGRAM_BLUE);
        return (val == null || val.trim().isEmpty()) ? THEME_NICEGRAM_BLUE : val.trim();
    }

    public static void setThemePreset(String preset) {
        if (preset == null || preset.trim().isEmpty()) {
            preset = THEME_NICEGRAM_BLUE;
        }
        prefs().edit().putString("nicegram_theme_preset", preset.trim()).apply();
    }

    public static boolean hasCloudAiKey() {
        return !getGeminiApiKey().isEmpty() || !getOpenRouterKey().isEmpty();
    }

    public static int getBgColor() {
        String preset = getThemePreset();
        if (THEME_TACTICAL_DARK.equals(preset)) {
            return Color.parseColor("#0A0D0A");
        } else if (THEME_STEALTH_GRAPHITE.equals(preset)) {
            return Color.parseColor("#0F1115");
        }
        return Color.parseColor("#0D131F");
    }

    public static int getCardColor() {
        String preset = getThemePreset();
        if (THEME_TACTICAL_DARK.equals(preset)) {
            return Color.parseColor("#141C14");
        } else if (THEME_STEALTH_GRAPHITE.equals(preset)) {
            return Color.parseColor("#1A1D24");
        }
        return Color.parseColor("#172133");
    }

    public static int getAccentColor() {
        String preset = getThemePreset();
        if (THEME_TACTICAL_DARK.equals(preset)) {
            return Color.parseColor("#2EE59D");
        } else if (THEME_STEALTH_GRAPHITE.equals(preset)) {
            return Color.parseColor("#8A99AD");
        }
        return Color.parseColor("#2F80ED");
    }

    public static int getTextColor() {
        return Color.parseColor("#F5F7FA");
    }

    public static int getSubTextColor() {
        String preset = getThemePreset();
        if (THEME_TACTICAL_DARK.equals(preset)) {
            return Color.parseColor("#8FA893");
        } else if (THEME_STEALTH_GRAPHITE.equals(preset)) {
            return Color.parseColor("#8E95A5");
        }
        return Color.parseColor("#94A3B8");
    }

    public static String exportJson(boolean includeKeys) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("version", "4.0");
            obj.put("ai_provider", getAiProvider());
            obj.put("ai_model", getAiModel());
            obj.put("ai_tone", getAiTone());
            obj.put("bridge_url", getBridgeUrl());
            obj.put("ghost_pro", isGhostPro());
            obj.put("strip_exif", isStripExif());
            obj.put("auto_save_ttl", isAutoSaveTtl());
            obj.put("watchlist_enabled", isWatchlistEnabled());
            obj.put("nicegram_bottom_bar", isNicegramBottomBar());
            obj.put("nicegram_theme_preset", getThemePreset());
            if (includeKeys) {
                obj.put("gemini_api_key", getGeminiApiKey());
                obj.put("openrouter_key", getOpenRouterKey());
            }
            return obj.toString(2);
        } catch (Exception e) {
            return "{}";
        }
    }

    public static boolean importJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            return false;
        }
        try {
            JSONObject obj = new JSONObject(json);
            SharedPreferences.Editor ed = prefs().edit();
            if (obj.has("ai_provider")) ed.putString("ai_provider", obj.optString("ai_provider", PROVIDER_GEMINI));
            if (obj.has("ai_model")) ed.putString("ai_model", obj.optString("ai_model", MODEL_GEMINI_FLASH));
            if (obj.has("ai_tone")) ed.putString("ai_tone", obj.optString("ai_tone", DEFAULT_TONE));
            if (obj.has("bridge_url")) ed.putString("bridge_url", obj.optString("bridge_url", ""));
            if (obj.has("ghost_pro")) ed.putBoolean("ghost_pro", obj.optBoolean("ghost_pro", true));
            if (obj.has("strip_exif")) ed.putBoolean("strip_exif", obj.optBoolean("strip_exif", true));
            if (obj.has("auto_save_ttl")) ed.putBoolean("auto_save_ttl", obj.optBoolean("auto_save_ttl", true));
            if (obj.has("watchlist_enabled")) ed.putBoolean("watchlist_enabled", obj.optBoolean("watchlist_enabled", true));
            if (obj.has("nicegram_bottom_bar")) ed.putBoolean("nicegram_bottom_bar", obj.optBoolean("nicegram_bottom_bar", true));
            if (obj.has("nicegram_theme_preset")) ed.putString("nicegram_theme_preset", obj.optString("nicegram_theme_preset", THEME_NICEGRAM_BLUE));
            if (obj.has("gemini_api_key")) ed.putString("gemini_api_key", obj.optString("gemini_api_key", ""));
            if (obj.has("openrouter_key")) ed.putString("openrouter_key", obj.optString("openrouter_key", ""));
            ed.apply();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
