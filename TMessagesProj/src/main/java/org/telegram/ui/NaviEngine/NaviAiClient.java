package org.telegram.ui.NaviEngine;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class NaviAiClient {

    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 25000;
    private static final int MAX_INPUT_CHARS = 20000;

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);

    public interface Callback {
        void onSuccess(String text);
        void onError(String message);
    }

    private NaviAiClient() {
    }

    public static void checkHealth(Callback cb) {
        if (cb == null) return;
        EXECUTOR.execute(() -> {
            long start = System.currentTimeMillis();
            try {
                String provider = resolveActiveProvider();
                if (NaviConfig.PROVIDER_BRIDGE.equals(provider)) {
                    String bridge = NaviConfig.getBridgeUrl();
                    if (bridge.isEmpty()) {
                        postError(cb, "Локальный мост не настроен и облачные ключи (Gemini / OpenRouter) пусты.");
                        return;
                    }
                    String res = executeHttp("GET", bridge + "/health", null, null);
                    long ms = System.currentTimeMillis() - start;
                    postSuccess(cb, "Bridge OK (" + ms + " мс): " + truncateOutput(res, 160));
                } else {
                    String reply = dispatchPrompt(provider, "Ответь одним словом: OK", "/ai/chat", null);
                    long ms = System.currentTimeMillis() - start;
                    postSuccess(cb, "Провайдер " + provider.toUpperCase() + " активен (" + ms + " мс)\nОтвет: " + truncateOutput(reply, 120));
                }
            } catch (Exception e) {
                postError(cb, e.getMessage() != null ? e.getMessage() : "Ошибка проверки соединения с ИИ.");
            }
        });
    }

    public static void draftReply(String contextText, String tone, Callback cb) {
        if (cb == null) return;
        String safeTone = (tone == null || tone.trim().isEmpty()) ? NaviConfig.getAiTone() : tone.trim();
        String trimmedCtx = clampInput(contextText);
        String prompt = "Ты встроенный ассистент Telegram-клиента NaviGram. "
                + "На основе контекста последних сообщений напиши готовый вариант ответа от лица пользователя. "
                + "Тон ответа: " + safeTone + ". "
                + "Верни ТОЛЬКО сам текст сообщения для отправки, без кавычек и вводных слов.\n\n"
                + "Контекст переписки:\n" + trimmedCtx;
        runGuarded(prompt, "/ai/draft", safeTone, cb);
    }

    public static void analyzeChat(String dumpText, Callback cb) {
        if (cb == null) return;
        String trimmed = clampInput(dumpText);
        String prompt = "Проанализируй выгрузку чата Telegram на русском языке. "
                + "Структурируй ответ по пунктам:\n"
                + "1. Главная суть и контекст\n"
                + "2. Ключевые факты, даты, контакты, договорённости\n"
                + "3. Открытые вопросы или риски\n\n"
                + "Сообщения чата:\n" + trimmed;
        runGuarded(prompt, "/ai/analyze", null, cb);
    }

    public static void chat(String prompt, Callback cb) {
        if (cb == null) return;
        runGuarded(clampInput(prompt), "/ai/chat", null, cb);
    }

    private static void runGuarded(String prompt, String bridgeEndpoint, String toneExtra, Callback cb) {
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            postError(cb, "Предыдущий запрос к ИИ ещё выполняется. Подождите пару секунд.");
            return;
        }
        EXECUTOR.execute(() -> {
            try {
                String provider = resolveActiveProvider();
                String result = dispatchPrompt(provider, prompt, bridgeEndpoint, toneExtra);
                postSuccess(cb, result);
            } catch (Exception primaryErr) {
                // Cloud fallback: if primary was gemini and openrouter_key exists, fallback automatically
                try {
                    String preferred = NaviConfig.getAiProvider();
                    if (NaviConfig.PROVIDER_GEMINI.equals(preferred) && !NaviConfig.getOpenRouterKey().isEmpty()) {
                        String fallbackRes = callOpenRouter(prompt);
                        postSuccess(cb, fallbackRes);
                        return;
                    }
                } catch (Exception ignored) {
                }
                postError(cb, primaryErr.getMessage() != null ? primaryErr.getMessage() : "Не удалось выполнить запрос к ИИ.");
            } finally {
                IN_FLIGHT.set(false);
            }
        });
    }

    private static String resolveActiveProvider() {
        String pref = NaviConfig.getAiProvider();
        String geminiKey = NaviConfig.getGeminiApiKey();
        String openRouterKey = NaviConfig.getOpenRouterKey();
        String bridgeUrl = NaviConfig.getBridgeUrl();

        if (NaviConfig.PROVIDER_BRIDGE.equals(pref)) {
            if (!bridgeUrl.isEmpty()) return NaviConfig.PROVIDER_BRIDGE;
            if (!geminiKey.isEmpty()) return NaviConfig.PROVIDER_GEMINI;
            if (!openRouterKey.isEmpty()) return NaviConfig.PROVIDER_OPENROUTER;
            return NaviConfig.PROVIDER_BRIDGE;
        }
        if (NaviConfig.PROVIDER_OPENROUTER.equals(pref)) {
            if (!openRouterKey.isEmpty()) return NaviConfig.PROVIDER_OPENROUTER;
            if (!geminiKey.isEmpty()) return NaviConfig.PROVIDER_GEMINI;
            if (!bridgeUrl.isEmpty()) return NaviConfig.PROVIDER_BRIDGE;
            return NaviConfig.PROVIDER_OPENROUTER;
        }
        // Default: Gemini Cloud-First
        if (!geminiKey.isEmpty()) return NaviConfig.PROVIDER_GEMINI;
        if (!openRouterKey.isEmpty()) return NaviConfig.PROVIDER_OPENROUTER;
        if (!bridgeUrl.isEmpty()) return NaviConfig.PROVIDER_BRIDGE;
        return NaviConfig.PROVIDER_GEMINI;
    }

    private static String dispatchPrompt(String provider, String prompt, String bridgePath, String tone) throws Exception {
        if (NaviConfig.PROVIDER_OPENROUTER.equals(provider)) {
            return callOpenRouter(prompt);
        } else if (NaviConfig.PROVIDER_BRIDGE.equals(provider)) {
            return callBridge(bridgePath, prompt, tone);
        }
        return callGemini(prompt);
    }

    private static String callGemini(String prompt) throws Exception {
        String apiKey = NaviConfig.getGeminiApiKey();
        if (apiKey.isEmpty()) {
            throw new IllegalStateException("Ключ Google Gemini API не задан. Откройте NaviGram Control Center → AI Hub.");
        }
        String model = NaviConfig.getAiModel();
        if (model.contains("/") || model.trim().isEmpty()) {
            model = NaviConfig.MODEL_GEMINI_FLASH;
        }
        String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent";

        JSONObject part = new JSONObject();
        part.put("text", prompt);
        JSONArray parts = new JSONArray();
        parts.put(part);
        JSONObject content = new JSONObject();
        content.put("parts", parts);
        JSONArray contents = new JSONArray();
        contents.put(content);
        JSONObject body = new JSONObject();
        body.put("contents", contents);

        JSONObject headers = new JSONObject();
        headers.put("x-goog-api-key", apiKey);
        headers.put("Content-Type", "application/json; charset=UTF-8");

        String raw = executeHttp("POST", url, body.toString(), headers);
        JSONObject resp = new JSONObject(raw);
        JSONArray candidates = resp.optJSONArray("candidates");
        if (candidates != null && candidates.length() > 0) {
            JSONObject first = candidates.optJSONObject(0);
            if (first != null) {
                JSONObject cObj = first.optJSONObject("content");
                if (cObj != null) {
                    JSONArray pArr = cObj.optJSONArray("parts");
                    if (pArr != null && pArr.length() > 0) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < pArr.length(); i++) {
                            JSONObject p = pArr.optJSONObject(i);
                            if (p != null && p.has("text")) {
                                sb.append(p.optString("text", ""));
                            }
                        }
                        if (sb.length() > 0) {
                            return sb.toString().trim();
                        }
                    }
                }
            }
        }
        throw new IllegalStateException("Gemini вернул пустой ответ (возможно сработал фильтр безопасности).");
    }

    private static String callOpenRouter(String prompt) throws Exception {
        String key = NaviConfig.getOpenRouterKey();
        if (key.isEmpty()) {
            throw new IllegalStateException("Ключ OpenRouter API не задан. Откройте NaviGram Control Center → AI Hub.");
        }
        String model = NaviConfig.getAiModel();
        if (model.startsWith("gemini-")) {
            model = NaviConfig.MODEL_OPENROUTER_AUTO;
        }

        JSONObject msg = new JSONObject();
        msg.put("role", "user");
        msg.put("content", prompt);
        JSONArray messages = new JSONArray();
        messages.put(msg);

        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("max_tokens", 2048);
        body.put("messages", messages);

        JSONObject headers = new JSONObject();
        headers.put("Authorization", "Bearer " + key);
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("X-Title", "NaviGram");

        String raw = executeHttp("POST", "https://openrouter.ai/api/v1/chat/completions", body.toString(), headers);
        JSONObject resp = new JSONObject(raw);
        JSONArray choices = resp.optJSONArray("choices");
        if (choices != null && choices.length() > 0) {
            JSONObject first = choices.optJSONObject(0);
            if (first != null) {
                JSONObject m = first.optJSONObject("message");
                if (m != null) {
                    String text = m.optString("content", "").trim();
                    if (!text.isEmpty()) {
                        return text;
                    }
                }
            }
        }
        throw new IllegalStateException("OpenRouter вернул пустой ответ.");
    }

    private static String callBridge(String path, String prompt, String tone) throws Exception {
        String base = NaviConfig.getBridgeUrl();
        if (base.isEmpty()) {
            throw new IllegalStateException("Адрес локального моста пуст и облачные API-ключи не заданы.");
        }
        JSONObject body = new JSONObject();
        body.put("prompt", prompt);
        body.put("text", prompt);
        if (tone != null && !tone.isEmpty()) {
            body.put("tone", tone);
        }
        JSONObject headers = new JSONObject();
        headers.put("Content-Type", "application/json; charset=UTF-8");

        String raw = executeHttp("POST", base + path, body.toString(), headers);
        try {
            JSONObject json = new JSONObject(raw);
            if (json.has("reply")) return json.optString("reply");
            if (json.has("result")) return json.optString("result");
            if (json.has("response")) return json.optString("response");
            if (json.has("text")) return json.optString("text");
        } catch (Exception ignored) {
        }
        return raw.trim();
    }

    private static String executeHttp(String method, String urlStr, String jsonBody, JSONObject headers) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setUseCaches(false);
            if (headers != null) {
                JSONArray names = headers.names();
                if (names != null) {
                    for (int i = 0; i < names.length(); i++) {
                        String k = names.optString(i);
                        conn.setRequestProperty(k, headers.optString(k));
                    }
                }
            }
            if (jsonBody != null && "POST".equalsIgnoreCase(method)) {
                conn.setDoOutput(true);
                byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payload);
                    os.flush();
                }
            }
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String responseText = readStream(is);
            if (code < 200 || code >= 300) {
                throw new IllegalStateException(formatHttpError(code, responseText));
            }
            return responseText;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readStream(InputStream is) {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Exception ignored) {
        }
        return sb.toString().trim();
    }

    private static String formatHttpError(int code, String body) {
        String apiMessage = "";
        if (body != null && !body.isEmpty()) {
            try {
                JSONObject json = new JSONObject(body);
                JSONObject err = json.optJSONObject("error");
                if (err != null) {
                    apiMessage = err.optString("message", "");
                } else if (json.has("message")) {
                    apiMessage = json.optString("message", "");
                }
            } catch (Exception ignored) {
            }
        }
        String human;
        switch (code) {
            case 400:
                human = "Некорректный запрос к ИИ (HTTP 400 — проверьте имя модели)";
                break;
            case 401:
                human = "Неверный или просроченный API-ключ (HTTP 401)";
                break;
            case 402:
                human = "Недостаточно кредитов, уменьшите max_tokens";
                break;
            case 403:
                human = "Доступ запрещён или регион/ключ ограничен (HTTP 403)";
                break;
            case 429:
                human = "Превышен лимит запросов / квота API (HTTP 429)";
                break;
            case 500:
                human = "Внутренняя ошибка сервера ИИ (HTTP 500)";
                break;
            case 503:
                human = "Модель временно перегружена (HTTP 503)";
                break;
            default:
                human = "Ошибка сервера ИИ (HTTP " + code + ")";
                break;
        }
        if (!apiMessage.isEmpty()) {
            return human + ": " + truncateOutput(apiMessage, 240);
        }
        return human;
    }

    private static String clampInput(String input) {
        if (input == null) return "";
        String clean = input.trim();
        if (clean.length() <= MAX_INPUT_CHARS) {
            return clean;
        }
        int head = 4000;
        int tail = MAX_INPUT_CHARS - head - 64;
        return clean.substring(0, head)
                + "\n\n... [пропущено " + (clean.length() - MAX_INPUT_CHARS) + " симв.] ...\n\n"
                + clean.substring(clean.length() - tail);
    }

    private static String truncateOutput(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    private static void postSuccess(Callback cb, String res) {
        MAIN_HANDLER.post(() -> cb.onSuccess(res));
    }

    private static void postError(Callback cb, String err) {
        MAIN_HANDLER.post(() -> cb.onError(err));
    }
}
