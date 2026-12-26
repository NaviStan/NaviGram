package navigram.connectors;

import com.google.gson.JsonObject;

import java.util.Locale;

import navigram.storage.NaviDatabase;

/**
 * Normalized event record shared across all NaviGram v6.0 connector adapters.
 */
public final class EventEnvelope {
    public final String source;
    public final String externalId;
    public final String author;
    public final String title;
    public final String text;
    public final String url;
    public final long timestamp;
    public final String contentHash;

    public EventEnvelope(String source, String externalId, String author, String title,
                         String text, String url, long timestamp, String contentHash) {
        this.source = normalizeSource(source);
        this.externalId = nonNull(externalId);
        this.author = nonNull(author);
        this.title = nonNull(title);
        this.text = nonNull(text);
        this.url = nonNull(url);
        this.timestamp = timestamp;
        this.contentHash = (contentHash == null || contentHash.isEmpty())
                ? computeContentHash(this.source, this.externalId, this.author, this.title, this.text, this.url)
                : contentHash;
    }

    public static String computeContentHash(String source, String externalId, String author,
                                            String title, String text, String url) {
        String key = normalizeSource(source) + "|"
                + nonNull(externalId).trim() + "|"
                + nonNull(author).trim() + "|"
                + nonNull(title).trim() + "|"
                + nonNull(text).trim() + "|"
                + nonNull(url).trim();
        return NaviDatabase.sha256Hex(key);
    }

    public JsonObject toJsonObject() {
        JsonObject o = new JsonObject();
        o.addProperty("source", source);
        o.addProperty("external_id", externalId);
        o.addProperty("author", author);
        o.addProperty("title", title);
        o.addProperty("text", text);
        o.addProperty("url", url);
        o.addProperty("timestamp", timestamp);
        o.addProperty("content_hash", contentHash);
        return o;
    }

    private static String normalizeSource(String s) {
        if (s == null || s.trim().isEmpty()) {
            return "other";
        }
        return s.trim().toLowerCase(Locale.US);
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
