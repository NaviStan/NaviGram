package navigram;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import navigram.connectors.NotificationFilter;
import navigram.connectors.NotificationFilter.FilterDecision;
import navigram.connectors.NotificationFilter.RejectReason;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NotificationBridgeFilterTest {

    @Test
    public void enforcesDisabledByDefaultAllowlistFlagsAndSha256Dedup() {
        Set<String> allow = new HashSet<>(Arrays.asList("com.whatsapp", "org.thoughtcrime.securesms"));
        Set<String> recent = new HashSet<>();

        FilterDecision disabled = NotificationFilter.evaluateNotification(
                false, "com.navi.navigram", allow, "com.whatsapp", 0, "Alice", "Hi", 1000L, recent, h -> false);
        assertFalse(disabled.accepted);
        assertEquals(RejectReason.DISABLED, disabled.reason);

        FilterDecision notAllowed = NotificationFilter.evaluateNotification(
                true, "com.navi.navigram", allow, "com.random.app", 0, "Alice", "Hi", 1000L, recent, h -> false);
        assertFalse(notAllowed.accepted);
        assertEquals(RejectReason.NOT_ALLOWLISTED, notAllowed.reason);

        FilterDecision ongoing = NotificationFilter.evaluateNotification(
                true, "com.navi.navigram", allow, "com.whatsapp", NotificationFilter.FLAG_ONGOING_EVENT, "Call", "In call", 1000L, recent, h -> false);
        assertFalse(ongoing.accepted);
        assertEquals(RejectReason.ONGOING_EVENT, ongoing.reason);

        FilterDecision summary = NotificationFilter.evaluateNotification(
                true, "com.navi.navigram", allow, "com.whatsapp", NotificationFilter.FLAG_GROUP_SUMMARY, "WhatsApp", "5 messages", 1000L, recent, h -> false);
        assertFalse(summary.accepted);
        assertEquals(RejectReason.GROUP_SUMMARY, summary.reason);

        FilterDecision ok = NotificationFilter.evaluateNotification(
                true, "com.navi.navigram", allow, "com.whatsapp", 0, "Alice", "Ping https://youtu.be/abc?si=1", 1000L, recent, h -> false);
        assertTrue(ok.accepted);
        assertEquals("whatsapp", ok.envelope.source);
        assertEquals("https://youtu.be/abc", ok.envelope.url);

        FilterDecision dup = NotificationFilter.evaluateNotification(
                true, "com.navi.navigram", allow, "com.whatsapp", 0, "Alice", "Ping https://youtu.be/abc?si=1", 2000L, recent, h -> false);
        assertFalse(dup.accepted);
        assertEquals(RejectReason.DUPLICATE_HASH, dup.reason);
    }
}
