package navigram;

import org.junit.Test;

import navigram.security.LinkSanitizer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class LinkSanitizerTest {

    @Test
    public void cleansTrackingParamsForTikTokYouTubeAndWeb() {
        String tiktok = LinkSanitizer.sanitize("https://vm.tiktok.com/ZM123/?utm_source=tg&utm_medium=share&igsh=1&ref=foo&item=9");
        assertEquals("https://vm.tiktok.com/ZM123/?item=9", tiktok);
        assertEquals("tiktok", LinkSanitizer.classifySource(tiktok));

        String yt = LinkSanitizer.sanitize("https://www.youtube.com/watch?v=abc123&si=xyz&fbclid=1&gclid=2&yclid=3&igshid=4&t=55");
        assertEquals("https://www.youtube.com/watch?v=abc123&t=55", yt);
        assertEquals("youtube", LinkSanitizer.classifySource(yt));

        String web = LinkSanitizer.sanitize("https://example.org/news?ref_src=tw&utm_campaign=c&page=2");
        assertEquals("https://example.org/news?page=2", web);
        assertEquals("web", LinkSanitizer.classifySource(web));
    }

    @Test
    public void blocksDangerousSchemesAndNonLoopbackHttpActions() {
        assertNull(LinkSanitizer.sanitize("javascript:alert(1)"));
        assertNull(LinkSanitizer.sanitize("file:///data/data/org.telegram/files/secret"));
        assertNull(LinkSanitizer.sanitize("intent://scan/#Intent;scheme=zxing;end"));
        assertNull(LinkSanitizer.sanitize("data:text/html,<script>alert(1)</script>"));
        assertNull(LinkSanitizer.sanitize("vbscript:msgbox(1)"));

        assertTrue(LinkSanitizer.isAllowedActionUrl("https://example.org/ok"));
        assertTrue(LinkSanitizer.isAllowedActionUrl("http://127.0.0.1:8090/docs"));
        assertTrue(LinkSanitizer.isAllowedActionUrl("http://localhost:8090/health"));
        assertFalse(LinkSanitizer.isAllowedActionUrl("http://example.org/insecure"));
        assertFalse(LinkSanitizer.isAllowedActionUrl("http://192.168.1.50:8090"));
        assertFalse(LinkSanitizer.isAllowedActionUrl("javascript:void(0)"));
    }
}
