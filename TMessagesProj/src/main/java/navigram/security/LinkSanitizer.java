package navigram.security;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java URL sanitizer and source classifier.
 * Removes tracking parameters and blocks dangerous URI schemes.
 */
public final class LinkSanitizer {

    private static final Set<String> TRACKING_PARAMS = new HashSet<>(Arrays.asList(
            "fbclid", "gclid", "yclid", "si", "igsh", "igshid"
    ));

    private static final Set<String> BLOCKED_SCHEMES = new HashSet<>(Arrays.asList(
            "javascript", "file", "intent", "data", "vbscript", "content", "about", "blob"
    ));

    private static final Pattern URL_EXTRACTOR = Pattern.compile(
            "(?i)(?:https?|javascript|file|intent|data|vbscript)://[^\\s<>\"')\\]]+|(?:javascript|file|intent|data|vbscript):[^\\s<>\"')\\]]+"
    );

    private LinkSanitizer() {
    }

    /**
     * Returns cleaned URL or {@code null} if the URL is invalid or uses a blocked/unsupported scheme.
     */
    public static String sanitize(String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) {
            return null;
        }

        // Fast-path block for dangerous schemes before URI parsing (handles malformed payloads like javascript:alert(1))
        int colon = trimmed.indexOf(':');
        if (colon > 0) {
            String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.US);
            if (BLOCKED_SCHEMES.contains(prefix)) {
                return null;
            }
            if (!"http".equals(prefix) && !"https".equals(prefix)) {
                return null;
            }
        } else {
            return null;
        }

        // Reject control characters and embedded whitespace
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                return null;
            }
        }

        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            return null;
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return null;
        }
        String host = uri.getRawAuthority();
        if (host == null || host.isEmpty() || uri.getHost() == null || uri.getHost().isEmpty()) {
            return null;
        }

        String rawQuery = uri.getRawQuery();
        String cleanedQuery = null;
        if (rawQuery != null && !rawQuery.isEmpty()) {
            String[] pairs = rawQuery.split("&");
            StringBuilder qb = new StringBuilder();
            for (String pair : pairs) {
                if (pair.isEmpty()) {
                    continue;
                }
                int eq = pair.indexOf('=');
                String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
                String decodedKey;
                try {
                    decodedKey = URLDecoder.decode(rawKey, StandardCharsets.UTF_8.name());
                } catch (Exception e) {
                    decodedKey = rawKey;
                }
                if (isTrackingParam(decodedKey)) {
                    continue;
                }
                if (qb.length() > 0) {
                    qb.append('&');
                }
                qb.append(pair);
            }
            if (qb.length() > 0) {
                cleanedQuery = qb.toString();
            }
        }

        StringBuilder out = new StringBuilder();
        out.append(scheme).append("://").append(host);
        String rawPath = uri.getRawPath();
        if (rawPath != null && !rawPath.isEmpty()) {
            out.append(rawPath);
        }
        if (cleanedQuery != null) {
            out.append('?').append(cleanedQuery);
        }
        String rawFragment = uri.getRawFragment();
        if (rawFragment != null && !rawFragment.isEmpty()) {
            out.append('#').append(rawFragment);
        }
        return out.toString();
    }

    public static boolean isTrackingParam(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        String lower = key.trim().toLowerCase(Locale.US);
        return lower.startsWith("utm_")
                || lower.startsWith("ref")
                || TRACKING_PARAMS.contains(lower);
    }

    /**
     * SDUI action URL guard: strictly allows https:// or http:// on loopback (127.0.0.1 / localhost).
     */
    public static boolean isAllowedActionUrl(String rawUrl) {
        String clean = sanitize(rawUrl);
        if (clean == null) {
            return false;
        }
        try {
            URI uri = URI.create(clean);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.US);
            if ("https".equals(scheme)) {
                return !host.isEmpty();
            }
            if ("http".equals(scheme)) {
                return ConnectionProfile.isLoopbackHost(host);
            }
            return false;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static String classifySource(String sanitizedUrl) {
        if (sanitizedUrl == null || sanitizedUrl.isEmpty()) {
            return "other";
        }
        try {
            URI uri = URI.create(sanitizedUrl);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.US);
            String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.US);
            if (host.equals("tiktok.com") || host.endsWith(".tiktok.com") || host.equals("vm.tiktok.com") || host.equals("vt.tiktok.com")) {
                return "tiktok";
            }
            if (host.equals("youtube.com") || host.endsWith(".youtube.com") || host.equals("youtu.be")) {
                return "youtube";
            }
            if (host.equals("t.me") || host.equals("telegram.me") || host.equals("telegram.dog") || host.endsWith(".telegram.org")) {
                return "telegram";
            }
            if (host.equals("wa.me") || host.equals("whatsapp.com") || host.endsWith(".whatsapp.com")) {
                return "whatsapp";
            }
            if (path.endsWith(".rss") || path.endsWith(".atom") || path.endsWith("/feed") || path.contains("/rss") || path.endsWith(".xml")) {
                return "rss";
            }
            return "web";
        } catch (IllegalArgumentException e) {
            return "other";
        }
    }

    public static List<String> extractRawUrls(String text) {
        List<String> urls = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return urls;
        }
        Matcher m = URL_EXTRACTOR.matcher(text);
        while (m.find()) {
            String candidate = m.group();
            while (candidate.endsWith(".") || candidate.endsWith(",") || candidate.endsWith(";") || candidate.endsWith("!")) {
                candidate = candidate.substring(0, candidate.length() - 1);
            }
            urls.add(candidate);
        }
        return urls;
    }
}
