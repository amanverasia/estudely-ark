package cc.esdy.ark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** HttpPackSource against a real PackServer: sizes, streams, missing files and clean failures. */
public class HttpPackSourceTest {
    private Path root;
    private PackServer server;
    private byte[] smallBytes, bigBytes;

    @Before public void setUp() throws Exception {
        root = Files.createTempDirectory("ark-http-source");
        smallBytes = "hello over http\n".getBytes(StandardCharsets.UTF_8);
        bigBytes = new byte[(1 << 20) + 111]; // more than one 1 MiB streaming buffer
        for (int i = 0; i < bigBytes.length; i++) bigBytes[i] = (byte) (i * 17 + 3);
        File small = write(root.resolve("small.txt"), smallBytes);
        File big = write(root.resolve("media/big.bin"), bigBytes);
        byte[] manifest = "small.txt\t9\t0123456789abcdef\n".getBytes(StandardCharsets.UTF_8);
        byte[] signature = "-----BEGIN SSH SIGNATURE-----\nfake\n-----END SSH SIGNATURE-----\n"
                .getBytes(StandardCharsets.US_ASCII);
        Map<String, File> files = new LinkedHashMap<>();
        files.put("small.txt", small);
        files.put("media/big.bin", big);
        server = new PackServer(0, files, manifest, signature, "PAIR42");
    }

    @After public void tearDown() throws Exception {
        if (server != null) server.close();
        deleteTree(root);
    }

    private String base() {
        return "http://127.0.0.1:" + server.port() + "/s/" + server.token() + "/";
    }

    @Test public void readsSizesAndStreamsSharedFiles() throws Exception {
        HttpPackSource source = new HttpPackSource(base());

        assertTrue(source.exists("small.txt"));
        assertEquals(smallBytes.length, source.size("small.txt"));
        try (InputStream in = source.open("small.txt")) {
            assertArrayEquals(smallBytes, readAll(in));
        }

        // The bigger file arrives complete through the same stream, and closing it works.
        assertTrue(source.exists("media/big.bin"));
        assertEquals(bigBytes.length, source.size("media/big.bin"));
        try (InputStream in = source.open("media/big.bin")) {
            assertArrayEquals(bigBytes, readAll(in));
        }
    }

    @Test public void closedStreamCanBeClosedTwice() throws Exception {
        HttpPackSource source = new HttpPackSource(base());
        InputStream in = source.open("small.txt");
        assertEquals(smallBytes.length, readAll(in).length);
        in.close();
        in.close(); // the FilterInputStream's close is idempotent
    }

    @Test public void missingFileIsReportedNotServed() throws Exception {
        HttpPackSource source = new HttpPackSource(base());
        assertFalse(source.exists("missing.zim"));
        assertThrows(IOException.class, () -> source.size("missing.zim"));
        assertThrows(IOException.class, () -> source.open("missing.zim"));
    }

    @Test public void sizesComeFromOneListRequest() throws Exception {
        HttpPackSource source = new HttpPackSource(base());
        assertTrue(source.exists("small.txt"));
        server.close(); // later answers must come from the list already fetched, not a request per file
        server = null;
        assertTrue(source.exists("media/big.bin"));
        assertEquals(bigBytes.length, source.size("media/big.bin"));
        assertFalse(source.exists("missing.zim"));
        assertThrows(IOException.class, () -> source.size("missing.zim"));
    }

    @Test public void baseWithoutTrailingSlashStillWorks() throws Exception {
        String base = base();
        HttpPackSource source = new HttpPackSource(base.substring(0, base.length() - 1));
        assertTrue(source.exists("small.txt"));
        assertEquals(smallBytes.length, source.size("small.txt"));
        try (InputStream in = source.open("small.txt")) {
            assertArrayEquals(smallBytes, readAll(in));
        }
    }

    @Test public void wrongTokenFailsCleanly() throws Exception {
        HttpPackSource source = new HttpPackSource("http://127.0.0.1:" + server.port() + "/s/not-the-token/");
        assertFalse(source.exists("small.txt"));
        IOException size = assertThrows(IOException.class, () -> source.size("small.txt"));
        assertTrue(size.getMessage(), size.getMessage().contains("403"));
        assertThrows(IOException.class, () -> source.open("small.txt"));
    }

    @Test public void unreachableServerFailsCleanlyWithoutHanging() throws Exception {
        int deadPort;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            deadPort = probe.getLocalPort();
        }
        HttpPackSource source = new HttpPackSource("http://127.0.0.1:" + deadPort + "/s/whatever/");
        long start = System.nanoTime();
        assertFalse(source.exists("small.txt"));
        assertThrows(IOException.class, () -> source.size("small.txt"));
        assertThrows(IOException.class, () -> source.open("small.txt"));
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue("took " + elapsed + " ms", elapsed < 5_000);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return out.toByteArray();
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
