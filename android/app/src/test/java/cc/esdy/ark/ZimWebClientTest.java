package cc.esdy.ark;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.Test;

public class ZimWebClientTest {
    @Test public void injectsPhoneLayoutAndDevDocsOverloadRuleAfterHead() {
        String html = "<!doctype html><html><head><title>C</title></head><body></body></html>";
        String out = new String(ZimWebClient.withPhoneLayout(html.getBytes(StandardCharsets.UTF_8), ""), StandardCharsets.UTF_8);

        int headEnd = out.indexOf("<head>") + 6;
        int titleAt = out.indexOf("<title>C</title>");
        assertTrue(out.indexOf(ZimWebClient.PHONE_LAYOUT) == headEnd);
        assertTrue(titleAt > headEnd);
        assertTrue(out.contains("html.ark-devdocs .t-lines>span{display:block!important}"));
        assertFalse(out.contains(ZimWebClient.ALLOW_DARKENING));
    }

    @Test public void includesAllowDarkeningWhenRequestedAndHandlesMissingHead() {
        String html = "<body>plain page</body>";
        String out = new String(
                ZimWebClient.withPhoneLayout(html.getBytes(StandardCharsets.UTF_8), ZimWebClient.ALLOW_DARKENING),
                StandardCharsets.UTF_8);

        assertTrue(out.startsWith(ZimWebClient.PHONE_LAYOUT + ZimWebClient.ALLOW_DARKENING));
        assertTrue(out.endsWith(html));
    }
}
