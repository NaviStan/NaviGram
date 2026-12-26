package navigram;

import org.junit.Test;

import java.util.List;

import navigram.bridge.NaviCardModels.NaviAction;
import navigram.bridge.NaviCardModels.NaviBridgeResponse;
import navigram.bridge.NaviCardParser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class NaviCardParserTest {

    @Test
    public void parsesValidSchema1CardAndFiltersUnsafeActionUrls() {
        String json = "{"
                + "\"ok\": true,"
                + "\"schema\": \"1\","
                + "\"card\": {"
                + "  \"title\": \"NaviScan\","
                + "  \"summary\": \"2 hits found\","
                + "  \"badges\": [\"SCAN\", \"OK\"],"
                + "  \"actions\": ["
                + "    {\"label\": \"Cmd\", \"type\": \"command\", \"payload\": \"/status\"},"
                + "    {\"label\": \"Copy\", \"type\": \"copy\", \"payload\": \"hello\"},"
                + "    {\"label\": \"Draft\", \"type\": \"draft\", \"payload\": \"ok\"},"
                + "    {\"label\": \"HTTPS\", \"type\": \"url\", \"payload\": \"https://example.org/r?utm_source=x&id=7\"},"
                + "    {\"label\": \"Local\", \"type\": \"url\", \"payload\": \"http://127.0.0.1:8090/health\"},"
                + "    {\"label\": \"JS\", \"type\": \"url\", \"payload\": \"javascript:alert(1)\"},"
                + "    {\"label\": \"FILE\", \"type\": \"url\", \"payload\": \"file:///etc/passwd\"},"
                + "    {\"label\": \"INTENT\", \"type\": \"url\", \"payload\": \"intent://evil/#Intent;end\"},"
                + "    {\"label\": \"EXT_HTTP\", \"type\": \"url\", \"payload\": \"http://example.org/insecure\"}"
                + "  ]"
                + "},"
                + "\"data\": {\"reply\": \"done\"}"
                + "}";

        NaviBridgeResponse res = NaviCardParser.parse(json, 200);
        assertTrue(res.ok);
        assertEquals("1", res.schema);
        assertNotNull(res.card);
        assertEquals("NaviScan", res.card.title);
        assertEquals(2, res.card.badges.size());
        List<NaviAction> actions = res.card.actions;
        assertEquals(5, actions.size());
        assertEquals("https://example.org/r?id=7", actions.get(3).payload);
        assertEquals("http://127.0.0.1:8090/health", actions.get(4).payload);
    }

    @Test
    public void rejectsMalformedJsonAndUnknownSchemaGracefully() {
        NaviBridgeResponse bad = NaviCardParser.parse("{broken json", 200);
        assertFalse(bad.ok);
        assertNull(bad.card);

        NaviBridgeResponse empty = NaviCardParser.parse("", 500);
        assertFalse(empty.ok);

        NaviBridgeResponse v2 = NaviCardParser.parse("{\"ok\":true,\"schema\":\"99\"}", 200);
        assertFalse(v2.ok);
        assertEquals("99", v2.schema);
        assertTrue(v2.errorMessage.contains("Unsupported"));
    }
}
