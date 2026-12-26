package navigram.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import navigram.bridge.NaviCardModels.NaviAction;
import navigram.bridge.NaviCardModels.NaviBridgeResponse;
import navigram.bridge.NaviCardModels.NaviCard;
import navigram.security.LinkSanitizer;
import navigram.security.LogRedactor;

/**
 * Fault-tolerant, versioned SDUI JSON parser using Gson.
 * Strictly validates {@code actions}: {@code type="url"} is allowed ONLY for {@code https://}
 * or {@code http://127.0.0.1|localhost}.
 */
public final class NaviCardParser {

    private static final Set<String> ALLOWED_ACTION_TYPES = new HashSet<>(Arrays.asList(
            "command", "url", "copy", "draft"
    ));

    private NaviCardParser() {
    }

    public static NaviBridgeResponse parse(String rawJson, int httpCode) {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            return NaviBridgeResponse.error("Empty bridge response", httpCode);
        }
        JsonElement rootEl;
        try {
            rootEl = JsonParser.parseString(rawJson);
        } catch (Exception e) {
            return NaviBridgeResponse.error("Malformed JSON response", httpCode);
        }
        if (rootEl == null || !rootEl.isJsonObject()) {
            return NaviBridgeResponse.error("Expected JSON object response", httpCode);
        }

        JsonObject root = rootEl.getAsJsonObject();
        boolean ok = getBool(root, "ok", httpCode >= 200 && httpCode < 300);
        String schema = getString(root, "schema", NaviCardModels.SUPPORTED_SCHEMA);
        if (!NaviCardModels.SUPPORTED_SCHEMA.equals(schema)) {
            return new NaviBridgeResponse(
                    false,
                    schema,
                    null,
                    "{}",
                    "",
                    "Unsupported SDUI schema version: " + LogRedactor.redact(schema),
                    httpCode
            );
        }

        String rawData = "{}";
        String textReply = "";
        if (root.has("data") && !root.get("data").isJsonNull()) {
            JsonElement dataEl = root.get("data");
            rawData = dataEl.toString();
            if (dataEl.isJsonObject()) {
                JsonObject d = dataEl.getAsJsonObject();
                textReply = firstNonEmpty(
                        getString(d, "reply", ""),
                        getString(d, "answer", ""),
                        getString(d, "text", ""),
                        getString(d, "result", "")
                );
            }
        }
        if (textReply.isEmpty()) {
            textReply = firstNonEmpty(
                    getString(root, "reply", ""),
                    getString(root, "text", ""),
                    getString(root, "message", "")
            );
        }

        NaviCard card = null;
        if (root.has("card") && root.get("card").isJsonObject()) {
            card = parseCard(root.getAsJsonObject("card"));
            if (textReply.isEmpty() && card != null && !card.summary.isEmpty()) {
                textReply = card.summary;
            }
        }

        String errorMsg = ok ? "" : firstNonEmpty(
                getString(root, "error", ""),
                getString(root, "detail", ""),
                getString(root, "message", ""),
                "Request failed"
        );

        return new NaviBridgeResponse(ok, schema, card, rawData, textReply, LogRedactor.redact(errorMsg), httpCode);
    }

    private static NaviCard parseCard(JsonObject obj) {
        String title = getString(obj, "title", "");
        String summary = getString(obj, "summary", "");

        List<String> badges = new ArrayList<>();
        if (obj.has("badges") && obj.get("badges").isJsonArray()) {
            JsonArray arr = obj.getAsJsonArray("badges");
            for (JsonElement el : arr) {
                if (el != null && el.isJsonPrimitive()) {
                    String val = el.getAsString().trim();
                    if (!val.isEmpty() && badges.size() < 12) {
                        badges.add(val);
                    }
                }
            }
        }

        List<NaviAction> actions = new ArrayList<>();
        if (obj.has("actions") && obj.get("actions").isJsonArray()) {
            JsonArray arr = obj.getAsJsonArray("actions");
            for (JsonElement el : arr) {
                if (el == null || !el.isJsonObject()) {
                    continue;
                }
                JsonObject a = el.getAsJsonObject();
                String label = getString(a, "label", "").trim();
                String type = getString(a, "type", "").trim().toLowerCase(Locale.US);
                String payload = getString(a, "payload", "").trim();
                if (label.isEmpty() || payload.isEmpty() || !ALLOWED_ACTION_TYPES.contains(type)) {
                    continue;
                }
                if ("url".equals(type)) {
                    if (!LinkSanitizer.isAllowedActionUrl(payload)) {
                        continue;
                    }
                    String clean = LinkSanitizer.sanitize(payload);
                    if (clean == null) {
                        continue;
                    }
                    payload = clean;
                }
                actions.add(new NaviAction(label, type, payload));
            }
        }

        return new NaviCard(title, summary, badges, actions);
    }

    private static boolean getBool(JsonObject obj, String key, boolean fallback) {
        try {
            if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
                return obj.get(key).getAsBoolean();
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private static String getString(JsonObject obj, String key, String fallback) {
        try {
            if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
                String v = obj.get(key).getAsString();
                return v == null ? fallback : v;
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }
}
