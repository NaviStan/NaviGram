package navigram.security;

import java.net.URI;
import java.util.Locale;

/**
 * 1-tap connection profiles for NaviGram v6.0 bridge routing.
 */
public enum ConnectionProfile {
    LOCAL("local"),
    LAN("lan"),
    CLOUD("cloud");

    public static final String DEFAULT_LOCAL_URL = "http://127.0.0.1:8090";

    private final String id;

    ConnectionProfile(String id) {
        this.id = id;
    }

    public String getId() {
        return id;
    }

    public static ConnectionProfile fromId(String id) {
        if (id == null) {
            return LOCAL;
        }
        String norm = id.trim().toLowerCase(Locale.US);
        if ("lan".equals(norm)) {
            return LAN;
        }
        if ("cloud".equals(norm)) {
            return CLOUD;
        }
        return LOCAL;
    }

    public static boolean isLoopbackHost(String host) {
        if (host == null) {
            return false;
        }
        String h = host.trim().toLowerCase(Locale.US);
        return "127.0.0.1".equals(h) || "localhost".equals(h);
    }

    public static final class ValidationResult {
        public final boolean valid;
        public final String normalizedUrl;
        public final boolean lanCleartextWarning;
        public final String errorCode;

        public ValidationResult(boolean valid, String normalizedUrl, boolean lanCleartextWarning, String errorCode) {
            this.valid = valid;
            this.normalizedUrl = normalizedUrl;
            this.lanCleartextWarning = lanCleartextWarning;
            this.errorCode = errorCode;
        }
    }

    public static ValidationResult validateProfileUrl(ConnectionProfile profile, String rawUrl) {
        ConnectionProfile effective = profile == null ? LOCAL : profile;
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            if (effective == LOCAL) {
                return new ValidationResult(true, DEFAULT_LOCAL_URL, false, null);
            }
            return new ValidationResult(false, "", false, "empty_url");
        }
        String trimmed = rawUrl.trim();
        while (trimmed.endsWith("/") && trimmed.length() > 8) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }

        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            return new ValidationResult(false, "", false, "invalid_uri");
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        String host = uri.getHost() == null ? "" : uri.getHost().trim().toLowerCase(Locale.US);
        if (host.isEmpty()) {
            return new ValidationResult(false, "", false, "missing_host");
        }
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return new ValidationResult(false, "", false, "invalid_scheme");
        }
        if (uri.getRawUserInfo() != null) {
            return new ValidationResult(false, "", false, "userinfo_forbidden");
        }

        if (effective == LOCAL) {
            if (!isLoopbackHost(host)) {
                return new ValidationResult(false, "", false, "local_loopback_required");
            }
            return new ValidationResult(true, trimmed, false, null);
        }

        if (effective == CLOUD) {
            if (!"https".equals(scheme)) {
                return new ValidationResult(false, "", false, "cloud_https_required");
            }
            return new ValidationResult(true, trimmed, false, null);
        }

        // LAN profile: allow HTTPS anywhere or warn when HTTP targets non-loopback host
        boolean warn = "http".equals(scheme) && !isLoopbackHost(host);
        return new ValidationResult(true, trimmed, warn, null);
    }
}
