package navigram.connectors;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

import navigram.security.LinkSanitizer;

/**
 * Accepts shared TikTok / YouTube / Web / RSS links, sanitizes tracking parameters,
 * blocks dangerous schemes, auto-classifies source, and publishes to {@link ConnectorBus}.
 */
public final class ExternalLinkAdapter implements EventSourceAdapter {

    private final Context appContext;

    public ExternalLinkAdapter(Context context) {
        this.appContext = context.getApplicationContext();
    }

    @Override
    public String getSourceId() {
        return "web";
    }

    @Override
    public void emit(EventEnvelope envelope) {
        ConnectorBus.publishAsync(appContext, envelope);
    }

    public List<EventEnvelope> parseSharedText(String rawText, String subject, long timestampMs) {
        List<EventEnvelope> envelopes = new ArrayList<>();
        if (rawText == null || rawText.trim().isEmpty()) {
            return envelopes;
        }
        String text = rawText.trim();
        String title = subject == null ? "" : subject.trim();
        List<String> rawUrls = LinkSanitizer.extractRawUrls(text);
        long ts = timestampMs > 0 ? timestampMs : System.currentTimeMillis();

        for (String candidate : rawUrls) {
            String clean = LinkSanitizer.sanitize(candidate);
            if (clean == null) {
                continue;
            }
            String source = LinkSanitizer.classifySource(clean);
            envelopes.add(new EventEnvelope(
                    source,
                    clean,
                    "share",
                    title.isEmpty() ? source.toUpperCase(java.util.Locale.US) : title,
                    text,
                    clean,
                    ts,
                    null
            ));
        }
        return envelopes;
    }

    public List<EventEnvelope> processAndPublish(String rawText, String subject) {
        List<EventEnvelope> list = parseSharedText(rawText, subject, System.currentTimeMillis());
        for (EventEnvelope env : list) {
            emit(env);
        }
        return list;
    }
}
