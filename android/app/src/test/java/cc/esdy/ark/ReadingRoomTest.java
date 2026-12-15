package cc.esdy.ark;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Real loopback requests; only the native Kiwix boundary is substituted in the archive tests. */
public class ReadingRoomTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();
    private static final String MAP = "Core/05-Maps/Desktop-Map/";
    private static final String BOOK = "Core/02-Health-and-Sanitation/zimgit-water_en_2024-08.zim";
    private static final String PDF = "Core/06-Education-and-Books/Waves & Light.pdf";
    private static final String CODE = "AB3456";
    private static final byte[] MANIFEST = "Core/Health/Not shared.pdf\t234\n".getBytes(StandardCharsets.UTF_8);
    private final Map<String, File> files = new LinkedHashMap<>();
    private PackServer server;
    private String base;

    @After public void stop() {
        if (server != null) server.close();
    }

    private File data(String contents) throws IOException {
        return Files.write(temp.newFile().toPath(), contents.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toFile();
    }

    private void start(File apk, RoomArchive.Opener archives) throws IOException {
        server = archives == null ? new PackServer(0, files, MANIFEST, new byte[]{5}, CODE, apk)
                : new PackServer(0, files, MANIFEST, new byte[]{5}, CODE, apk, null, archives);
        base = "/s/" + server.token() + "/";
    }

    @Test public void onlySelectedBooksAreSearchableAndDownloadsRemainSeparate() throws Exception {
        files.put(BOOK, data("archive bytes"));
        files.put(PDF, data("%PDF-12345"));
        start(null, null);
        files.put("Core/Health/Not shared.pdf", data("private"));

        assertEquals(403, get(base.substring(0, base.length() - 1) + "list").status);
        assertEquals(403, get("/app").status);
        assertEquals(403, get("/app/Estudely-Ark.apk").status);
        assertEquals(403, get("/view/" + PackServer.encodePath(PDF)).status);
        assertEquals(0, server.visitorCount());
        Reply shelf = get(base);
        assertEquals(200, shelf.status);
        assertEquals("text/html; charset=utf-8", shelf.type);
        assertNull(shelf.disposition);
        assertEquals("no-store", shelf.cache);
        assertEquals("no-referrer", shelf.referrer);
        Document page = shelf.page();
        assertEquals(2, page.select("article").size());
        assertTrue(page.text().contains("Water Treatment Library"));
        assertTrue(page.text().contains("Waves & Light"));
        assertFalse(page.text().contains("Not shared"));
        assertNull(page.selectFirst("[href='/app']"));
        assertEquals(1, get(base + "?q=water+treatment").page().select("article.zim").size());
        assertFalse(get(base + "?q=waves").text.contains("zimgit-water"));
        assertTrue(get(base + "?q=unknown").page().select("article").isEmpty());
        assertTrue(get(base + "?q=%22%3E%3Cscript%3E").page().select("script").isEmpty());
        assertEquals(404, get(base + "view/Core/Health/Not%20shared.pdf").status);
        String url = page.expectFirst("article.pdf h2 a").attr("href");
        Reply pdf = request(url, "GET", "bytes=2-5");
        assertEquals("application/pdf", pdf.type);
        assertEquals("inline", pdf.disposition);
        assertEquals(206, pdf.status);
        assertEquals("bytes 2-5/10", pdf.range);
        assertEquals("DF-1", pdf.text);
        assertEquals(416, request(url, "GET", "bytes=15-").status);
        assertEquals(0, request(url, "HEAD", null).text.length());
        assertTrue(get(base + PackServer.encodePath(PDF)).disposition.startsWith("attachment"));
        assertEquals(1, server.visitorCount());
        server.close();
        assertEquals(0, server.visitorCount());
    }

    @Test public void apkOnlyModeDoesNotIssueATokenOrServeMetadata() throws Exception {
        start(data("APK bytes"), null);
        Reply landing = get("/app");
        assertEquals(200, landing.status);
        assertFalse(landing.text.contains(server.token()));
        assertFalse(landing.text.contains(CODE));
        String download = landing.page().expectFirst("a[download]").attr("href");
        assertEquals("/app/Estudely-Ark.apk", download);
        Reply file = request(download, "GET", "bytes=-5");
        assertEquals(206, file.status);
        assertEquals("bytes", file.text);
        assertEquals("application/vnd.android.package-archive", file.type);
        assertEquals("attachment; filename=\"Estudely-Ark.apk\"", file.disposition);
        assertEquals(403, request("/pair", "POST", null).status);
        for (String url : List.of(base, base + "list", base + "MANIFEST.tsv", "/app/MANIFEST.tsv", "/app/base.apk"))
            assertEquals(403, get(url).status);
    }

    @Test public void apkIsNeverAddedToTheImportListOrLinkedWithAPairingSecret() throws Exception {
        files.put(BOOK, data("selected"));
        start(data("apk"), null);
        assertNotNull(get(base).page().selectFirst("a[href='/app']"));
        assertFalse(get("/app/").text.contains("/s/"));
        assertEquals(server.token(), request("/pair", "POST", null).text);
        assertEquals(BOOK + "\t8\n", get(base + "list").text);
        assertEquals(404, get(base + "app/Estudely-Ark.apk").status);
    }

    @Test public void aReplacedSelectionCannotExposeAnotherFile() throws Exception {
        File pdf = data("selected"), privateFile = data("not a library file");
        files.put(PDF, pdf);
        start(null, null);
        String path = PackServer.encodePath(PDF);
        assertEquals("selected", get(base + "view/" + path).text);
        Files.delete(pdf.toPath());
        Files.createSymbolicLink(pdf.toPath(), privateFile.toPath());
        assertEquals(404, get(base + "view/" + path).status);
        assertEquals(404, get(base + path).status);
    }

    @Test public void mapRelativeAssetsBackLinkAndLargeTileOffsetsStayInTheRoom() throws Exception {
        files.put(MAP + "index.html", data("<a href='../../../START-HERE.html'>Back</a><script src='lib/map.js'></script>"));
        files.put(MAP + "lib/map.js", data("map()"));
        files.put(MAP + "maps.json", data("[]"));
        files.put(MAP + "fonts/glyphs.bin", data("abcdef"));
        File tiles = data("");
        long offset = (1L << 31) + 50;
        try (RandomAccessFile f = new RandomAccessFile(tiles, "rw")) {
            f.seek(offset);
            f.writeBytes("tile");
        }
        files.put(MAP + "india.pmtiles", tiles);
        start(null, null);
        URI viewer = URI.create(get(base).page().expectFirst("article.map h2 a").attr("href"));
        assertEquals(base + "view/" + MAP + "index.html", viewer.toString());
        Reply map = get(viewer.toString());
        assertEquals("text/html", map.type);
        assertTrue(map.policy.contains("worker-src 'self' blob:"));
        assertEquals("application/javascript", get(viewer.resolve(map.page().expectFirst("script").attr("src")).toString()).type);
        assertEquals("application/json", get(viewer.resolve("maps.json").toString()).type);
        assertEquals("bcd", request(viewer.resolve("fonts/glyphs.bin").toString(), "GET", "bytes=1-3").text);
        Reply tile = request(viewer.resolve("india.pmtiles").toString(), "GET", "bytes=" + offset + "-");
        assertEquals(206, tile.status);
        assertEquals("tile", tile.text);
        assertNotNull(get(viewer.resolve(map.page().expectFirst("a").attr("href")).toString()).page().selectFirst("article.map"));
        assertEquals(404, get(viewer.resolve("not-listed.js").toString()).status);
        assertEquals(403, get("/view/" + MAP + "index.html").status);
        assertTrue(get(base + MAP + "index.html").disposition.startsWith("attachment"));
    }

    @Test public void articlesResolveFromRedirectTargetAndStayInsideTheBook() throws Exception {
        files.put(BOOK, data("zim"));
        start(null, f -> new Fixture());
        String root = get(base).page().expectFirst("article.zim h2 a").attr("href");
        Reply reply = get(root);
        assertEquals(200, reply.status);
        assertTrue(reply.policy.contains("script-src 'none'"));
        assertFalse(reply.text.contains("outside.invalid"));
        Document page = reply.page();
        assertTrue(page.select("script,meta[http-equiv],base,iframe,[onclick],[onload],[ping],a[target]").isEmpty());
        assertEquals(1, page.select("form").size());
        assertEquals(root + "A/chapter/next%20page#note", page.expectFirst("#next").attr("href"));
        assertEquals(root + "I/pic.png?version=1", page.expectFirst("img").attr("src"));
        assertEquals("PNG", get(page.expectFirst("img").attr("src")).text);
        Document second = get(root + "A/chapter/next%20page").page();
        assertEquals("Second article", second.expectFirst("h1").text());
        assertEquals(root + "docs/topic", second.expectFirst("details ._sidebar a").attr("href"));
        Reply css = get(page.expectFirst("link[rel=stylesheet]").attr("href"));
        assertTrue(css.type.startsWith("text/css"));
        assertTrue(css.text.contains(root + "I/b.png"));
        assertFalse(css.text.contains("outside.invalid"));
        String find = page.expectFirst("form").attr("action");
        Document results = get(find + "?q=C%2B%2B+guide").page();
        assertEquals("C++ guide", results.expectFirst("input[name=q]").val());
        assertEquals("<C++> · PDF", results.expectFirst("li a").text());
        Reply pdf = request(results.expectFirst("li a").attr("href"), "GET", "bytes=1-3");
        assertEquals("application/pdf", pdf.type);
        assertEquals("PDF", pdf.text);
        assertEquals(404, get(root + "missing").status);
        assertEquals(404, get(base + "book/99/").status);
        assertEquals(413, get(root + "enormous").status);
        assertEquals(403, get("/book/0/").status);
    }

    @Test public void stopsWithoutWaitingForOrDisposingAnActiveNativeCall() throws Exception {
        CountDownLatch reading = new CountDownLatch(1), release = new CountDownLatch(1), disposed = new CountDownLatch(1);
        AtomicBoolean interruptedEarly = new AtomicBoolean();
        files.put(BOOK, data("zim"));
        start(null, file -> new Fixture() {
            @Override public Resource read(String path, String query, boolean head) {
                reading.countDown();
                try {
                    // A JNI call may not return to Java immediately on interruption.
                    while (release.getCount() != 0) {
                        try { if (!release.await(3, TimeUnit.SECONDS)) break; }
                        catch (InterruptedException ignored) { }
                    }
                } finally { interruptedEarly.set(release.getCount() != 0); }
                return null;
            }
            @Override public void close() { disposed.countDown(); }
        });
        ExecutorService reader = Executors.newSingleThreadExecutor();
        try {
            Future<?> request = reader.submit(() -> {
                try { get(base + "book/0/"); }
                catch (IOException expected) { return; }
                fail("Shutdown should disconnect the reader");
            });
            assertTrue(reading.await(3, TimeUnit.SECONDS));
            assertFalse(server.beginIdleShutdown(0));
            server.close();
            assertFalse(server.isRunning());
            assertEquals(1, disposed.getCount());
            request.get(2, TimeUnit.SECONDS);
            release.countDown();
            assertTrue(disposed.await(3, TimeUnit.SECONDS));
            assertFalse(interruptedEarly.get());
        } finally {
            release.countDown();
            reader.shutdownNow();
        }
    }

    @Test public void switchingBooksReusesWarmArchivesAndEvictsTheOldest() throws Exception {
        for (String name : List.of("a", "b", "c")) files.put("Core/Guides/" + name + ".zim", data(name));
        AtomicInteger live = new AtomicInteger(), opens = new AtomicInteger();
        CountDownLatch closed = new CountDownLatch(3);
        start(null, f -> new Fixture() {
            { opens.incrementAndGet(); assertTrue(live.incrementAndGet() <= 2); }
            @Override public void close() { live.decrementAndGet(); closed.countDown(); }
        });
        for (int n : new int[]{0, 1, 0, 2, 0}) assertEquals(200, get(base + "book/" + n + "/").status);
        assertEquals(3, opens.get());
        assertEquals(2, live.get());
        server.close();
        assertTrue(closed.await(3, TimeUnit.SECONDS));
        assertEquals(0, live.get());
    }

    @Test public void languagePreferenceAndPeerScope() throws Exception {
        assertTrue(RoomText.prefersHindi("hi-IN, en;q=0.6"));
        assertFalse(RoomText.prefersHindi("hi;q=0.3, en-IN;q=0.9"));
        assertFalse(RoomText.prefersHindi("hi;q=0"));
        assertFalse(RoomText.prefersHindi(null));
        for (String address : List.of("127.0.0.1", "10.0.2.3", "172.19.1.2", "169.254.3.2"))
            assertTrue(PackServer.localPeer(InetAddress.getByName(address)));
        for (String address : List.of("0.0.0.0", "198.51.100.2", "224.0.0.1", "2001:db8::1"))
            assertFalse(PackServer.localPeer(InetAddress.getByName(address)));
    }

    private static class Fixture implements RoomArchive {
        @Override public Resource read(String path, String query, boolean head) throws IOException {
            switch (path) {
                case "": return resource("A/chapter/start", "text/html; charset=UTF-8", """
                        <!doctype html><head><base href="https://outside.invalid/">
                        <meta http-equiv=refresh content="1;url=https://outside.invalid">
                        <link rel=stylesheet href="../../style/main.css"></head><body onload="unwanted()">
                        <a id=next href="next page#note">Next</a><img src="/I/pic.png?version=1">
                        <script src="https://outside.invalid/a.js"></script>
                        <iframe src="//outside.invalid"></iframe><a href="//outside.invalid">external</a>
                        <a target="_blank" onclick="go()" ping="https://outside.invalid" href="javascript:go()">action</a>
                        <form action="//outside.invalid"><input></form></body>
                        """);
                case "A/chapter/next page": return resource(path, "application/xhtml+xml", """
                        <base href="/docs/"><h1>Second article</h1>
                        <div class="_app"><div class="_sidebar"><a href="topic">Topic</a></div></div>
                        """);
                case "I/pic.png": return "version=1".equals(query) ? resource(path, "image/png", "PNG") : null;
                case "A/C++.pdf": return resource(path, "application/pdf", "%PDF-");
                case "style/main.css": return resource(path, "text/css",
                        "@import 'https://outside.invalid/z';body{background:url(../I/b.png)}");
                case "enormous": throw new ZimEntryData.TooLargeException(ZimEntryData.MAX_BUFFER_BYTES);
                default: return null;
            }
        }
        private Resource resource(String target, String mime, String text) {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            return new Resource(target, mime, bytes.length, new ByteArrayInputStream(bytes));
        }
        @Override public List<ZimSearch.Result> search(String text, BooleanSupplier cancelled) {
            return text.equals("C++ guide") ? List.of(new ZimSearch.Result("<C++>", "A/C++.pdf", true)) : List.of();
        }
        @Override public void close() { }
    }

    private static final class Reply {
        final int status;
        final String type, disposition, cache, referrer, range, policy, text;

        Reply(HttpURLConnection c) throws IOException {
            status = c.getResponseCode();
            type = c.getContentType();
            disposition = c.getHeaderField("Content-Disposition");
            cache = c.getHeaderField("Cache-Control");
            referrer = c.getHeaderField("Referrer-Policy");
            range = c.getHeaderField("Content-Range");
            policy = c.getHeaderField("Content-Security-Policy");
            try (InputStream body = status >= 400 ? c.getErrorStream() : c.getInputStream()) {
                text = body == null ? "" : new String(BoundedInput.read(body, "test", 1 << 20), StandardCharsets.UTF_8);
            }
        }
        Document page() { return Jsoup.parse(text); }
    }

    private Reply get(String path) throws IOException { return request(path, "GET", null); }

    private Reply request(String path, String method, String range) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + server.port() + path).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(2000);
            c.setReadTimeout(5000);
            c.setRequestMethod(method);
            if (range != null) c.setRequestProperty("Range", range);
            if ("POST".equals(method)) {
                c.setDoOutput(true);
                try (java.io.OutputStream out = c.getOutputStream()) {
                    out.write(CODE.getBytes(StandardCharsets.US_ASCII));
                }
            }
            return new Reply(c);
        } finally { c.disconnect(); }
    }
}
