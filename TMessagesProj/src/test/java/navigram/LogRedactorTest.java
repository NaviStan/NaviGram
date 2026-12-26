package navigram;

import org.junit.Test;

import navigram.security.LogRedactor;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LogRedactorTest {

    @Test
    public void masksTokensApiKeysEmailsPhonesAndPrivateIps() {
        String raw = "Headers: X-NAVI-Token: mySuperSecretToken99\n"
                + "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.abcdef\n"
                + "Gemini: AIzaSyTestKey1234567890abcdefghijk\n"
                + "OpenRouter: sk-or-v1-abcdef0123456789abcdef\n"
                + "Bot: 123456789:ABCDEFGHIJKLMNOPQRSTUVWXYZ12345678\n"
                + "Contact: operator@example.org, +380501234567\n"
                + "LAN: 192.168.0.42, 10.20.30.40, 172.16.5.9, Local: 127.0.0.1";

        String red = LogRedactor.redact(raw);
        assertFalse(red.contains("mySuperSecretToken99"));
        assertFalse(red.contains("eyJhbGciOiJIUzI1NiJ9"));
        assertFalse(red.contains("AIzaSyTestKey1234567890abcdefghijk"));
        assertFalse(red.contains("sk-or-v1-abcdef0123456789abcdef"));
        assertFalse(red.contains("ABCDEFGHIJKLMNOPQRSTUVWXYZ12345678"));
        assertFalse(red.contains("operator@example.org"));
        assertFalse(red.contains("+380501234567"));
        assertFalse(red.contains("192.168.0.42"));
        assertFalse(red.contains("10.20.30.40"));
        assertFalse(red.contains("172.16.5.9"));
        assertTrue(red.contains("127.0.0.1"));
        assertTrue(red.contains("[REDACTED_NAVI_TOKEN]"));
        assertTrue(red.contains("[REDACTED_KEY]"));
        assertTrue(red.contains("[REDACTED_TG_TOKEN]"));
        assertTrue(red.contains("[REDACTED_EMAIL]"));
        assertTrue(red.contains("[REDACTED_PHONE]"));
        assertTrue(red.contains("[REDACTED_PRIVATE_IP]"));
    }
}
