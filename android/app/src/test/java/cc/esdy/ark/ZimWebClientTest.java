package cc.esdy.ark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

public class ZimWebClientTest {

    @Test public void prefersCapturedQueriesButFallsBackForCacheBusters() {
        java.util.Set<String> paths = java.util.Set.of("page", "page?q=a%20b", "page?q=a b", "file?q=a b");
        assertEquals("page?q=a%20b", ZimWebClient.resolveEntry("page", "q=a%20b", "q=a b", paths::contains));
        assertEquals("file?q=a b", ZimWebClient.resolveEntry("file", "q=a%20b", "q=a b", paths::contains));
        assertEquals("page", ZimWebClient.resolveEntry("page", "v=3", "v=3", paths::contains));
        assertNull(ZimWebClient.resolveEntry("file", null, null, paths::contains));
    }
    @Test public void usesDeclaredCharsetForHtmlAndOtherEntries() {
        assertEquals("windows-1252", ZimWebClient.responseCharset(
                "text/html; note=\"a; charset=utf-8\"; CHARSET = \"windows-1252\"", "text/html"));
        assertEquals("ISO-8859-1", ZimWebClient.responseCharset(
                "text/css;charset=ISO-8859-1; version=1", "text/css"));
        assertEquals("Shift_JIS", ZimWebClient.responseCharset(
                "application/javascript; charset=Shift_JIS", "application/javascript"));
    }

    @Test public void defaultsToUtf8ForTextEntriesWithoutCharset() {
        assertEquals("utf-8", ZimWebClient.responseCharset("text/html; version=1", "text/html"));
        assertEquals("utf-8", ZimWebClient.responseCharset("application/javascript", "application/javascript"));
        assertEquals("utf-8", ZimWebClient.responseCharset("application/json", "application/json"));
        assertNull(ZimWebClient.responseCharset("image/png", "image/png"));
    }

    @Test public void matchesHeadBeyondInitialProbeAndReportsEntireRemainingStream() throws Exception {
        String prefix = "<!doctype html><!--" + "x".repeat(4000) + "--><html><head data-title='a>b'>";
        String body = "<title>हिन्दी</title></head><body>" + "y".repeat(10000) + "</body>";
        byte[] expected = (prefix + ZimWebClient.PHONE_LAYOUT + body).getBytes(StandardCharsets.UTF_8);
        try (java.io.InputStream stream = ZimWebClient.withPhoneLayout(
                (prefix + body).getBytes(StandardCharsets.UTF_8), "utf-8", false)) {
            assertEquals(expected.length, stream.available());
            int count = prefix.length() + 1;
            assertArrayEquals(java.util.Arrays.copyOf(expected, count), stream.readNBytes(count));
            assertEquals(expected.length - count, stream.available());
            assertArrayEquals(java.util.Arrays.copyOfRange(expected, count, expected.length), stream.readAllBytes());
            assertEquals(0, stream.available());
        }
    }

    @Test public void injectsPhoneLayoutAndDevDocsOverloadRuleAfterHead() throws Exception {
        String html = "<!doctype html><html><head><title>C</title></head><body></body></html>";
        String out = new String(ZimWebClient.withPhoneLayout(html.getBytes(StandardCharsets.UTF_8), "utf-8", false).readAllBytes(),
                StandardCharsets.UTF_8);

        int headEnd = out.indexOf("<head>") + 6;
        int titleAt = out.indexOf("<title>C</title>");
        assertTrue(out.indexOf(ZimWebClient.PHONE_LAYOUT) == headEnd);
        assertTrue(titleAt > headEnd);
        assertTrue(out.contains("html.ark-devdocs .t-lines>span{display:block!important}"));
        assertFalse(out.contains(ZimWebClient.ALLOW_DARKENING));
    }

    @Test public void includesAllowDarkeningWhenRequestedAndHandlesMissingHead() throws Exception {
        String html = "<body>plain page</body>";
        String out = new String(
                ZimWebClient.withPhoneLayout(html.getBytes(StandardCharsets.UTF_8), "utf-8", true).readAllBytes(),
                StandardCharsets.UTF_8);

        assertTrue(out.startsWith(ZimWebClient.PHONE_LAYOUT + ZimWebClient.ALLOW_DARKENING));
        assertTrue(out.endsWith(html));
    }

    @Test public void injectsIntoWindows1252WithoutChangingThePageEncoding() throws Exception {
        String prefix = "<!DOCTYPE html><html><!-- <head> --><HEAD data-note='>'>";
        String suffix = "<meta charset=windows-1252><title>Café €</title></HEAD><body>naïve</body></html>";
        Charset windows1252 = Charset.forName("windows-1252");
        byte[] original = (prefix + suffix).getBytes(windows1252);

        assertArrayEquals((prefix + ZimWebClient.PHONE_LAYOUT + suffix).getBytes(windows1252),
                ZimWebClient.withPhoneLayout(original, "windows-1252", false).readAllBytes());
    }

    @Test public void keepsDoctypeBeforeTheInjectionWhenHeadIsMissing() throws Exception {
        String preamble = "\uFEFF<!-- preface -->\n<!DOCTYPE html>";
        String body = "<html><body>plain page</body></html>";

        assertArrayEquals((preamble + ZimWebClient.PHONE_LAYOUT + body).getBytes(StandardCharsets.UTF_8),
                ZimWebClient.withPhoneLayout((preamble + body).getBytes(StandardCharsets.UTF_8), "utf-8", false).readAllBytes());
    }

    @Test public void preservesOriginalBytesWhenTheEncodingIsUnsupported() throws Exception {
        byte[] original = { '<', 'p', '>', (byte) 0xe9 };

        assertArrayEquals(original, ZimWebClient.withPhoneLayout(original, "unknown-charset", false).readAllBytes());
    }

    @Test public void stillInjectsIntoMalformedUtf8WithoutTouchingItsBytes() throws Exception {
        byte[] page = { '<', 'h', 'e', 'a', 'd', '>', '<', 'p', '>', (byte) 0xe9, '<', '/', 'p', '>' };
        byte[] layout = ZimWebClient.PHONE_LAYOUT.getBytes(StandardCharsets.US_ASCII);
        byte[] expected = new byte[page.length + layout.length];
        System.arraycopy(page, 0, expected, 0, 6);
        System.arraycopy(layout, 0, expected, 6, layout.length);
        System.arraycopy(page, 6, expected, 6 + layout.length, page.length - 6);

        assertArrayEquals(expected, ZimWebClient.withPhoneLayout(page, "utf-8", false).readAllBytes());
    }

    @Test public void injectsAfterUtf8ByteOrderMark() throws Exception {
        String body = "<html><head><title>T</title></head></html>";
        byte[] page = ("\uFEFF" + body).getBytes(StandardCharsets.UTF_8);
        String out = new String(ZimWebClient.withPhoneLayout(page, "UTF-8", false).readAllBytes(), StandardCharsets.UTF_8);

        assertEquals("\uFEFF<html><head>" + ZimWebClient.PHONE_LAYOUT + "<title>T</title></head></html>", out);
    }

    @Test public void reencodesUtf16Pages() throws Exception {
        String html = "<html><head><title>\u0939\u093f</title></head></html>";
        Charset utf16 = StandardCharsets.UTF_16LE;
        String out = new String(ZimWebClient.withPhoneLayout(html.getBytes(utf16), "UTF-16LE", false).readAllBytes(), utf16);

        assertEquals("<html><head>" + ZimWebClient.PHONE_LAYOUT + "<title>\u0939\u093f</title></head></html>", out);
        assertFalse(ZimWebClient.asciiCompatible(utf16));
        assertTrue(ZimWebClient.asciiCompatible(StandardCharsets.UTF_8));
    }
}
