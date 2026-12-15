package cc.esdy.ark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** The sharing phone's tiny HTTP server: pairing limits, token checks, the allowlist and byte ranges. */
public class PackServerTest {
    private static final String CODE = "PAIR42";

    private Path root;
    private PackServer server;
    private byte[] smallBytes, bigBytes, spacedBytes, manifest, signature;

    @Before public void setUp() throws Exception {
        root = Files.createTempDirectory("ark-pack-server");
        smallBytes = "hello ark\n".getBytes(StandardCharsets.UTF_8);
        bigBytes = new byte[(1 << 20) + 3333]; // more than one 1 MiB streaming buffer
        for (int i = 0; i < bigBytes.length; i++) bigBytes[i] = (byte) (i * 31 + 7);
        spacedBytes = "a name with a space".getBytes(StandardCharsets.UTF_8);
        File small = write(root.resolve("small.txt"), smallBytes);
        File big = write(root.resolve("media/big.bin"), bigBytes);
        File spaced = write(root.resolve("media/name with space.txt"), spacedBytes);
        manifest = "small.txt\t9\t0123456789abcdef\nmedia/big.bin\t1048576\tfedcba9876543210\n"
                .getBytes(StandardCharsets.UTF_8);
        signature = "-----BEGIN SSH SIGNATURE-----\nfake\n-----END SSH SIGNATURE-----\n"
                .getBytes(StandardCharsets.US_ASCII);
        Map<String, File> files = new LinkedHashMap<>();
        files.put("small.txt", small);
        files.put("media/big.bin", big);
        files.put("media/name with space.txt", spaced);
        server = new PackServer(0, files, manifest, signature, CODE);
    }

    @After public void tearDown() throws Exception {
        if (server != null) server.close();
        deleteTree(root);
    }

    @Test public void rootAndWrongTokenAreForbidden() throws Exception {
        assertEquals(403, get("/").status);
        assertEquals(403, get("/s/wrong-token/MANIFEST.tsv").status);
        assertEquals(403, get("/s/wrong-token/list").status);
    }

    @Test public void pairingWithTheRightCodeReturnsTheToken() throws Exception {
        Response response = post("/pair", server.code());
        assertEquals(200, response.status);
        assertEquals(server.token(), new String(response.body, StandardCharsets.US_ASCII));
    }

    @Test public void pairingWithAWrongCodeIsForbiddenAndTheRightCodeStillWorks() throws Exception {
        assertEquals(403, post("/pair", "ZZZZZZ").status);
        Response response = post("/pair", CODE);
        assertEquals(200, response.status);
        assertEquals(server.token(), new String(response.body, StandardCharsets.US_ASCII));
    }

    @Test public void fiveWrongCodesStopTheServer() throws Exception {
        int port = server.port();
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertEquals("attempt " + attempt, 403, post("/pair", "ZZZZZZ").status);
        }
        // The fifth wrong code reaches MAX_PAIR_ATTEMPTS and the server closes itself: the next attempt
        // cannot even connect. (docs/PHONE-TO-PHONE.md: "after 5 wrong codes the sender stops sharing")
        assertTrue("server still accepts connections after five wrong codes", refusedEventually(port));
    }

    @Test public void manifestAndSignatureAreServedByteForByte() throws Exception {
        Response manifestResponse = get("/s/" + server.token() + "/MANIFEST.tsv");
        assertEquals(200, manifestResponse.status);
        assertArrayEquals(manifest, manifestResponse.body);
        Response signatureResponse = get("/s/" + server.token() + "/MANIFEST.tsv.sig");
        assertEquals(200, signatureResponse.status);
        assertArrayEquals(signature, signatureResponse.body);
    }

    @Test public void listShowsEachSharedPathAndSize() throws Exception {
        Response response = get("/s/" + server.token() + "/list");
        assertEquals(200, response.status);
        String expected = "small.txt\t" + smallBytes.length + "\n"
                + "media/big.bin\t" + bigBytes.length + "\n"
                + "media/name with space.txt\t" + spacedBytes.length + "\n";
        assertEquals(expected, new String(response.body, StandardCharsets.UTF_8));
    }

    @Test public void headGivesTheLengthAndNoBody() throws Exception {
        Response response = head("/s/" + server.token() + "/media/big.bin");
        assertEquals(200, response.status);
        assertEquals(String.valueOf(bigBytes.length), response.headers.get("content-length"));
        assertEquals("bytes", response.headers.get("accept-ranges"));
        assertEquals(0, response.body.length);
    }

    @Test public void getStreamsTheExactBytes() throws Exception {
        Response small = get("/s/" + server.token() + "/small.txt");
        assertEquals(200, small.status);
        assertArrayEquals(smallBytes, small.body);
        // More than 1 MiB: the server writes it in 64 KiB chunks.
        Response big = get("/s/" + server.token() + "/media/big.bin");
        assertEquals(200, big.status);
        assertArrayEquals(bigBytes, big.body);
    }

    @Test public void closeInterruptsAnIncompleteRequestWithoutWaitingForReadTimeout() throws Exception {
        try (Socket client = new Socket("127.0.0.1", server.port())) {
            client.setSoTimeout(2000);
            client.getOutputStream().write("GET / HTTP/1.1\r\n".getBytes(StandardCharsets.US_ASCII));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            // The open request prevents idle shutdown while the server waits for headers.
            while (!server.hasActiveRequest() && System.nanoTime() < deadline) Thread.sleep(5);
            assertTrue(server.hasActiveRequest());
            server.close();
            assertEquals(-1, client.getInputStream().read());
        }
    }

    @Test public void idleShutdownWaitsForStreamingRequestToEnd() throws Exception {
        // A sparse response larger than the socket buffers keeps the write in progress.
        try (RandomAccessFile large = new RandomAccessFile(root.resolve("media/big.bin").toFile(), "rw")) {
            large.setLength(64L * 1024 * 1024);
        }
        try (Socket socket = new Socket()) {
            socket.setReceiveBufferSize(4096);
            socket.connect(new InetSocketAddress("127.0.0.1", server.port()), 5_000);
            socket.setSoTimeout(5_000);
            socket.getOutputStream().write(("GET /s/" + server.token() + "/media/big.bin HTTP/1.1\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            InputStream in = new BufferedInputStream(socket.getInputStream());
            String statusLine = readLine(in);
            assertTrue("expected a successful response", statusLine != null && statusLine.startsWith("HTTP/1.1 200 "));
            while (readLine(in) != null) { }
            assertEquals(bigBytes[0] & 0xff, in.read());
            assertFalse("idle shutdown interrupted a file response", server.beginIdleShutdown(0));
            socket.setSoLinger(true, 0); // Abort the transfer so the blocked writer exits.
        }

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (server.beginIdleShutdown(0)) return;
            Thread.sleep(10);
        }
        throw new AssertionError("idle shutdown remained blocked after the client disconnected");
    }

    @Test public void rangeGivesPartialContent() throws Exception {
        int start = 1234, end = 5678;
        Response response = request("GET", "/s/" + server.token() + "/media/big.bin",
                Map.of("Range", "bytes=" + start + "-" + end), null);
        assertEquals(206, response.status);
        assertEquals("bytes " + start + "-" + end + "/" + bigBytes.length, response.headers.get("content-range"));
        assertEquals(String.valueOf(end - start + 1), response.headers.get("content-length"));
        assertArrayEquals(Arrays.copyOfRange(bigBytes, start, end + 1), response.body);
    }

    @Test public void suffixRangeGivesTheTail() throws Exception {
        int tail = 4;
        Response response = request("GET", "/s/" + server.token() + "/small.txt",
                Map.of("Range", "bytes=-" + tail), null);
        assertEquals(206, response.status);
        assertEquals("bytes " + (smallBytes.length - tail) + "-" + (smallBytes.length - 1) + "/" + smallBytes.length,
                response.headers.get("content-range"));
        assertArrayEquals(Arrays.copyOfRange(smallBytes, smallBytes.length - tail, smallBytes.length), response.body);
    }

    @Test public void metadataIsAlwaysWholeAndDoesNotAdvertiseSeeking() throws Exception {
        Response response = request("GET", "/s/" + server.token() + "/MANIFEST.tsv",
                Map.of("Range", "bytes=2-4"), null);
        assertEquals(200, response.status);
        assertEquals("none", response.headers.get("accept-ranges"));
        assertArrayEquals(manifest, response.body);
    }

    @Test public void badRangesReportTheActualResourceLength() throws Exception {
        for (String range : new String[]{"bytes=1", "bytes=-", "bytes=9-2", "bytes=1000-", "bytes=1-2,3-4"}) {
            Response response = request("GET", "/s/" + server.token() + "/small.txt",
                    Map.of("Range", range), null);
            assertEquals(416, response.status);
            assertEquals("bytes */" + smallBytes.length, response.headers.get("content-range"));
            assertEquals(0, response.body.length);
        }
    }

    @Test public void unsharedAndTraversalPathsAreNotFound() throws Exception {
        assertEquals(404, get("/s/" + server.token() + "/not-shared.txt").status);
        assertEquals(404, get("/s/" + server.token() + "/../../etc/passwd").status);
        assertEquals(404, get("/s/" + server.token() + "/%2e%2e%2f%2e%2e%2fetc%2fpasswd").status);
    }

    @Test public void headOfAnUnsharedPathHasNoBody() throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", server.port()), 5_000);
            socket.setSoTimeout(5_000);
            socket.getOutputStream().write(("HEAD /s/" + server.token() + "/not-shared.txt HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            String reply = new String(readAll(socket.getInputStream()), StandardCharsets.ISO_8859_1);
            assertTrue(reply, reply.startsWith("HTTP/1.1 404 "));
            assertTrue("HEAD reply carried a body: " + reply, reply.endsWith("\r\n\r\n"));
        }
    }

    @Test public void anotherTokenIsForbidden() throws Exception {
        assertEquals(403, get("/s/0123456789abcdef/small.txt").status);
    }

    @Test public void percentEncodedNamesResolve() throws Exception {
        Response response = get("/s/" + server.token() + "/media/name%20with%20space.txt");
        assertEquals(200, response.status);
        assertArrayEquals(spacedBytes, response.body);
    }

    @Test public void indexLinksTheSharedFiles() throws Exception {
        Response response = get("/s/" + server.token() + "/");
        assertEquals(200, response.status);
        String html = new String(response.body, StandardCharsets.UTF_8);
        assertTrue(html, html.contains("small.txt"));
        assertTrue(html, html.contains("/s/" + server.token() + "/media/big.bin"));
        assertTrue(html, html.contains("/s/" + server.token() + "/media/name%20with%20space.txt"));
    }

    // ---- raw HTTP client: exact paths (no URL normalisation) and a half-closed POST body ----

    private static final class Response {
        final int status;
        final Map<String, String> headers = new LinkedHashMap<>();
        byte[] body = new byte[0];

        Response(int status) {
            this.status = status;
        }
    }

    private Response get(String path) throws IOException {
        return request("GET", path, Map.of(), null);
    }

    private Response head(String path) throws IOException {
        return request("HEAD", path, Map.of(), null);
    }

    private Response post(String path, String body) throws IOException {
        return request("POST", path, Map.of(), body.getBytes(StandardCharsets.UTF_8));
    }

    private Response request(String method, String path, Map<String, String> headers, byte[] body) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", server.port()), 5_000);
            socket.setSoTimeout(20_000);
            StringBuilder head = new StringBuilder();
            head.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            head.append("Host: 127.0.0.1\r\n");
            for (Map.Entry<String, String> e : headers.entrySet()) {
                head.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
            if (body != null) head.append("Content-Length: ").append(body.length).append("\r\n");
            head.append("Connection: close\r\n\r\n");
            OutputStream out = socket.getOutputStream();
            out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (body != null) out.write(body);
            out.flush();
            if (body != null) socket.shutdownOutput(); // /pair reads until the body ends

            InputStream in = new BufferedInputStream(socket.getInputStream());
            String statusLine = readLine(in);
            assertTrue("no status line", statusLine != null && statusLine.startsWith("HTTP/1.1 "));
            Response response = new Response(Integer.parseInt(statusLine.split(" ")[1]));
            for (String line; (line = readLine(in)) != null && !line.isEmpty(); ) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    response.headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            line.substring(colon + 1).trim());
                }
            }
            if (!method.equals("HEAD")) {
                String length = response.headers.get("content-length");
                response.body = length != null ? readFully(in, Integer.parseInt(length)) : readAll(in);
            }
            return response;
        }
    }

    /** Reads one CRLF or LF terminated line; null at EOF or on the blank line. */
    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int b; (b = in.read()) >= 0; ) {
            if (b == '\n') break;
            if (b != '\r') out.write(b);
        }
        return out.size() == 0 ? null : out.toString("ISO-8859-1");
    }

    private static byte[] readFully(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int off = 0;
        while (off < length) {
            int n = in.read(data, off, length - off);
            if (n < 0) break;
            off += n;
        }
        return Arrays.copyOf(data, off);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return out.toByteArray();
    }

    /** Retries briefly: the worker that sent the last 403 closes the listening socket just after it. */
    private static boolean refusedEventually(int port) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 500);
            } catch (IOException e) {
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }

    private static File write(Path file, byte[] bytes) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
        return file.toFile();
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
