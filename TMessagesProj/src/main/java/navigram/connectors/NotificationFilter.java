package navigram.connectors;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import navigram.security.LinkSanitizer;

/**
 * Pure JVM-testable filter for {@link NotificationBridgeService}.
 * Zero Android framework or API 24+ functional dependencies so Lint (minSdk 21) and JUnit 4 run cleanly.
 */
public final class NotificationFilter {

    public static final int FLAG_ONGOING_EVENT = 0x00000002;
    public static final int FLAG_GROUP_SUMMARY = 0x00000200;

    public interface HashLookup {
        boolean exists(String contentHash);
    }

    public enum RejectReason {
        NONE,
        DISABLED,
        OWN_PACKAGE,
        NOT_ALLOWLISTED,
        ONGOING_EVENT,
        GROUP_SUMMARY,
        EMPTY_CONTENT,
        DUPLICATE_HASH
    }

    public static final class FilterDecision {
        public final boolean accepted;
        public final RejectReason reason;
        public final EventEnvelope envelope;

        public FilterDecision(boolean accepted, RejectReason reason, EventEnvelope envelope) {
            this.accepted = accepted;
            this.reason = reason;
            this.envelope = envelope;
        }
    }

    private NotificationFilter() {
    }

    public static FilterDecision evaluateNotification(
            boolean serviceEnabled,
            String ownPackage,
            Set<String> allowlist,
            String pkg,
            int flags,
            String title,
            String text,
            long postTimeMs,
            Set<String> recentHashes,
            HashLookup dbHashExists
    ) {
        if (!serviceEnabled) {
            return new FilterDecision(false, RejectReason.DISABLED, null);
        }
        if (pkg == null || pkg.trim().isEmpty()) {
            return new FilterDecision(false, RejectReason.NOT_ALLOWLISTED, null);
        }
        String cleanPkg = pkg.trim();
        if (ownPackage != null && cleanPkg.equals(ownPackage)) {
            return new FilterDecision(false, RejectReason.OWN_PACKAGE, null);
        }
        if (allowlist == null || !allowlist.contains(cleanPkg)) {
            return new FilterDecision(false, RejectReason.NOT_ALLOWLISTED, null);
        }
        if ((flags & FLAG_ONGOING_EVENT) != 0) {
            return new FilterDecision(false, RejectReason.ONGOING_EVENT, null);
        }
        if ((flags & FLAG_GROUP_SUMMARY) != 0) {
            return new FilterDecision(false, RejectReason.GROUP_SUMMARY, null);
        }

        String safeTitle = title == null ? "" : title.trim();
        String safeText = text == null ? "" : text.trim();
        if (safeTitle.isEmpty() && safeText.isEmpty()) {
            return new FilterDecision(false, RejectReason.EMPTY_CONTENT, null);
        }

        String cleanUrl = "";
        List<String> urls = LinkSanitizer.extractRawUrls(safeText);
        if (!urls.isEmpty()) {
            String sanitized = LinkSanitizer.sanitize(urls.get(0));
            if (sanitized != null) {
                cleanUrl = sanitized;
            }
        }

        String source = mapPackageToSource(cleanPkg);
        String contentHash = EventEnvelope.computeContentHash(source, cleanPkg, safeTitle, cleanPkg, safeText, cleanUrl);
        if ((recentHashes != null && recentHashes.contains(contentHash))
                || (dbHashExists != null && dbHashExists.exists(contentHash))) {
            return new FilterDecision(false, RejectReason.DUPLICATE_HASH, null);
        }

        EventEnvelope envelope = new EventEnvelope(
                source,
                cleanPkg,
                safeTitle,
                cleanPkg,
                safeText,
                cleanUrl,
                postTimeMs > 0 ? postTimeMs : System.currentTimeMillis(),
                contentHash
        );
        if (recentHashes != null) {
            recentHashes.add(contentHash);
        }
        return new FilterDecision(true, RejectReason.NONE, envelope);
    }

    public static String mapPackageToSource(String pkg) {
        if (pkg == null) {
            return "other";
        }
        String lower = pkg.toLowerCase(Locale.US);
        if (lower.contains("whatsapp")) {
            return "whatsapp";
        }
        if (lower.contains("telegram") || lower.contains("navigram")) {
            return "telegram";
        }
        return "other";
    }
}
