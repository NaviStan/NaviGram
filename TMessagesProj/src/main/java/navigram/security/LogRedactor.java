package navigram.security;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks tokens, API keys, Telegram bot tokens, emails, phones, and private IPv4 addresses
 * before logs or diagnostics leave memory.
 */
public final class LogRedactor {

    private static final Pattern NAVI_TOKEN_KV = Pattern.compile(
            "(?i)(\"?(?:x-navi-token|navi_token)\"?\\s*[:=]\\s*\"?)([^\"\\s,;}\\r\\n]+)(\"?)"
    );
    private static final Pattern GOOG_KEY_KV = Pattern.compile(
            "(?i)(\"?x-goog-api-key\"?\\s*[:=]\\s*\"?)([^\"\\s,;}\\r\\n]+)(\"?)"
    );
    private static final Pattern BEARER_PATTERN = Pattern.compile(
            "(?i)(Bearer\\s+)([A-Za-z0-9._~+/=-]{8,})"
    );
    private static final Pattern GEMINI_KEY = Pattern.compile(
            "\\bAIza[0-9A-Za-z_-]{20,}\\b"
    );
    private static final Pattern SK_KEY = Pattern.compile(
            "\\bsk-(?:or-v1-)?[A-Za-z0-9_-]{16,}\\b"
    );
    private static final Pattern TELEGRAM_BOT_TOKEN = Pattern.compile(
            "\\b\\d{6,12}:[A-Za-z0-9_-]{30,}\\b"
    );
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b"
    );
    private static final Pattern PHONE_PATTERN = Pattern.compile(
            "(?<!\\d)(\\+?\\d[\\d\\s().-]{8,16}\\d)(?!\\d)"
    );
    private static final Pattern PRIVATE_IPV4 = Pattern.compile(
            "(?<!\\d)(10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|192\\.168\\.\\d{1,3}\\.\\d{1,3}|172\\.(?:1[6-9]|2\\d|3[0-1])\\.\\d{1,3}\\.\\d{1,3}|100\\.(?:6[4-9]|[7-9]\\d|1[0-1]\\d|12[0-7])\\.\\d{1,3}\\.\\d{1,3})(?!\\d)"
    );

    private LogRedactor() {
    }

    public static String redact(String input) {
        if (input == null || input.isEmpty()) {
            return input == null ? "" : input;
        }
        String out = input;
        out = NAVI_TOKEN_KV.matcher(out).replaceAll("$1[REDACTED_NAVI_TOKEN]$3");
        out = GOOG_KEY_KV.matcher(out).replaceAll("$1[REDACTED_KEY]$3");
        out = BEARER_PATTERN.matcher(out).replaceAll("$1[REDACTED_KEY]");
        out = GEMINI_KEY.matcher(out).replaceAll("[REDACTED_KEY]");
        out = SK_KEY.matcher(out).replaceAll("[REDACTED_KEY]");
        out = TELEGRAM_BOT_TOKEN.matcher(out).replaceAll("[REDACTED_TG_TOKEN]");
        out = EMAIL_PATTERN.matcher(out).replaceAll("[REDACTED_EMAIL]");
        out = PRIVATE_IPV4.matcher(out).replaceAll("[REDACTED_PRIVATE_IP]");
        out = redactPhones(out);
        return out;
    }

    private static String redactPhones(String input) {
        Matcher matcher = PHONE_PATTERN.matcher(input);
        StringBuffer sb = new StringBuffer(input.length());
        while (matcher.find()) {
            String candidate = matcher.group(1);
            int digits = 0;
            for (int i = 0; i < candidate.length(); i++) {
                char c = candidate.charAt(i);
                if (c >= '0' && c <= '9') {
                    digits++;
                }
            }
            // Avoid redacting bare Unix timestamps (10 or 13 digits with no separators/plus) unless clearly phone-shaped
            boolean hasPhoneCue = candidate.startsWith("+")
                    || candidate.indexOf('-') >= 0
                    || candidate.indexOf(' ') >= 0
                    || candidate.indexOf('(') >= 0;
            if ((digits >= 10 && digits <= 15) && (hasPhoneCue || digits == 11 || digits == 12)) {
                matcher.appendReplacement(sb, "[REDACTED_PHONE]");
            } else {
                matcher.appendReplacement(sb, Matcher.quoteReplacement(candidate));
            }
        }
        matcher.appendTail(sb);
        return sb.toString();
    }
}
