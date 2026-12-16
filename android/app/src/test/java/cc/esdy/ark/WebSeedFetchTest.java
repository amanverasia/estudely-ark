package cc.esdy.ark;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Scripted HTTP framing and free space, real staging files, hash checks and atomic moves. */
public class WebSeedFetchTest {
    private static final String PATH = "Core/Sample/book.zim", DATA = "0123456789", OLD = "abcdefghij";
    private static final long MARGIN = LibraryMover.MARGIN_BYTES;
    private final PackImport.Entry entry = new PackImport.Entry(PATH, DATA.length(), EditionPlan.hash(DATA.getBytes(UTF_8)));
    @Rule public final TemporaryFolder temp = new TemporaryFolder();
    private Path target, part;
    private long free = MARGIN + DATA.length(), waited, transferred;
    private boolean cancel, paused;
    private Runnable duringWait = () -> {};
    private final List<Long> positions = new ArrayList<>();
    private final List<String> requests = new ArrayList<>();
    private HttpURLConnection active;
    private WebSeedFetch job;

    private static void writeText(Path path, String text) throws IOException {
        Files.write(path, text.getBytes(UTF_8));
    }

    private static String readText(Path path) throws IOException {
        return new String(Files.readAllBytes(path), UTF_8);
    }

    @Before public void setUp() throws IOException {
        File pack = new File(temp.getRoot().getPath()) {
            @Override public long getUsableSpace() { return free; }
        };
        target = pack.toPath().resolve(PATH);
        part = pack.toPath().resolve(PATH + ".part");
        Files.createDirectories(target.getParent());
        writeText(target, OLD);
        job = new WebSeedFetch(pack, () -> cancel, c -> active = c, ignored -> {}, millis -> {
            assertNull(active);
            waited += millis;
            duringWait.run();
        });
    }

    private final class Reply extends HttpURLConnection {
        final Map<String, String> headers = new HashMap<>();
        InputStream body;
        boolean opened, disconnected;

        Reply(int status, String data) throws IOException {
            super(new URL("https://example.invalid/book"));
            responseCode = status;
            body = new ByteArrayInputStream(data.getBytes(UTF_8));
        }

        Reply header(String name, String value) { headers.put(name, value); return this; }
        Reply range(String value) { return header("Content-Range", "bytes " + value); }
        Reply length(long value) { return header("Content-Length", Long.toString(value)); }
        @Override public int getResponseCode() {
            WebSeedFetchTest.this.requests.add(getRequestProperty("Range"));
            return responseCode;
        }
        @Override public String getHeaderField(String name) { return headers.get(name); }
        @Override public InputStream getInputStream() {
            assertEquals(this, active);
            assertEquals("identity", getRequestProperty("Accept-Encoding"));
            opened = true;
            return body;
        }
        @Override public void connect() {}
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }
    }

    private class Progress implements WebSeedFetch.Progress {
        @Override public void checkActive() throws IOException {
            if (paused) throw new IOException("paused");
        }
        @Override public void update(long position, int received) throws IOException {
            positions.add(position);
            transferred += received;
        }
    }

    private void fetch(Reply... replies) throws Exception {
        Iterator<Reply> next = Arrays.asList(replies).iterator();
        try {
            job.fetch(entry, next::next, new Progress());
        } finally {
            assertNull(active);
        }
    }

    @Test public void signedRowsAndBothPinnedMetadataFilesMustMatchTorrentSizes() throws Exception {
        PackImport.Opener assets = name -> getClass().getResourceAsStream("/" + name);
        PackImport.Manifest signed = PackImport.readAndVerify(assets, SshSig.releaseKey());
        PackImport.Entry book = signed.entries.values().stream().filter(e -> e.path.endsWith(".zim")).findFirst().orElseThrow();
        assertEquals(book.sha256, WebSeedFetch.expected(signed, book.path, book.bytes).sha256);
        for (String name : ModuleCatalog.ALWAYS) {
            try (InputStream in = assets.open(name)) {
                byte[] data = in.readAllBytes();
                assertEquals(EditionPlan.hash(data), WebSeedFetch.expected(signed, name, data.length).sha256);
                assertThrows(IOException.class, () -> WebSeedFetch.expected(signed, name, data.length + 1));
            }
        }
        assertThrows(IOException.class, () -> WebSeedFetch.expected(signed, book.path, book.bytes - 1));
        assertThrows(IOException.class, () -> WebSeedFetch.expected(signed, PATH, DATA.length()));
    }

    @Test public void peakCountsOnlyTheStagePrefixEvenWithAFullSizeTorrentFile() throws Exception {
        free = MARGIN + 9;
        assertThrows(IOException.class, () -> fetch());
        assertFalse(Files.exists(part));
        writeText(part, "0123");
        free = MARGIN + 5;
        assertThrows(IOException.class, () -> fetch());
        assertEquals("0123", readText(part));
        assertEquals(OLD, readText(target));
        assertTrue(requests.isEmpty());
        free++;
        Reply tail = new Reply(206, "456789").range("4-9/10").length(6);
        fetch(tail);
        assertTrue(tail.disconnected);
        assertEquals(List.of("bytes=4-"), requests);
        assertEquals(List.of(4L, 10L), positions.subList(positions.size() - 2, positions.size()));
        assertEquals(6, transferred);
        assertEquals(DATA, readText(target));
        assertFalse(Files.exists(part));
    }

    @Test public void ignoredRangeRechecksTheEntireSizeBeforeDiscardingThePrefix() throws Exception {
        writeText(part, "0123");
        free = MARGIN + 9;
        Reply ignored = new Reply(200, DATA).length(10);
        assertThrows(IOException.class, () -> fetch(ignored));
        assertFalse(ignored.opened);
        assertEquals("0123", readText(part));
        assertEquals(OLD, readText(target));
        assertEquals(0, waited);
        free++;
        positions.clear();
        fetch(new Reply(200, DATA));
        assertEquals(List.of("bytes=4-", "bytes=4-"), requests);
        assertEquals(List.of(4L, 0L, 10L), positions);
        assertEquals(10, transferred);
        assertEquals(DATA, readText(target));
    }

    @Test public void invalidFramingNeverOpensTheBodyOrMutatesThePrefix() throws Exception {
        writeText(part, "0123");
        for (Reply reply : List.of(new Reply(206, ""), new Reply(206, "").range("3-9/10"),
                new Reply(206, "").range("4-8/10"), new Reply(206, "").range("4-9/11"),
                new Reply(206, "").range("4-9/*"), new Reply(206, "").range("4-9/10").length(5),
                new Reply(206, "").range("4-9/10").header("Content-Encoding", "gzip"),
                new Reply(200, "").range("0-9/10"), new Reply(200, "").length(11),
                new Reply(200, "").length(10).header("Transfer-Encoding", "chunked"), new Reply(416, ""))) {
            assertThrows(IOException.class, () -> fetch(reply));
            assertTrue(reply.disconnected);
            assertFalse(reply.opened);
            assertEquals("0123", readText(part));
        }
        Files.delete(part);
        assertThrows(IOException.class, () -> fetch(new Reply(206, DATA).range("0-9/10")));
        assertEquals(OLD, readText(target));
        assertEquals(0, waited);
    }

    @Test public void probeAndMultiGigabyteRangesUseTheExactRequestedBounds() throws Exception {
        long size = 3_570_695_757L;
        Reply probe = new Reply(206, "").range("0-0/" + size).length(1);
        assertEquals(0, WebSeedFetch.responseOffset(probe, 0, size, true));
        assertEquals(0, WebSeedFetch.responseOffset(new Reply(200, "").length(size), 0, size, true));
        assertThrows(IOException.class, () ->
                WebSeedFetch.responseOffset(new Reply(206, "").range("0-1/" + size), 0, size, true));
        Reply tail = new Reply(206, "").range("3570695753-3570695756/" + size).length(4);
        assertEquals(size - 4, WebSeedFetch.responseOffset(tail, size - 4, size, false));
    }

    @Test public void shortAndEmptySuccessesShareOneFiniteBudgetEvenWhenAdvancing() throws Exception {
        assertThrows(IOException.class, () -> fetch(new Reply(200, "012").length(10),
                new Reply(206, "34").range("3-9/10"), new Reply(206, "").range("5-9/10"),
                new Reply(206, "5").range("5-9/10"), new Reply(206, "").range("6-9/10")));
        assertEquals(Arrays.asList(null, "bytes=3-", "bytes=5-", "bytes=5-", "bytes=6-"), requests);
        assertEquals(30_000, waited);
        assertEquals("012345", readText(part));
        assertEquals(OLD, readText(target));
        fetch(new Reply(206, "6789").range("6-9/10"));
        assertEquals(DATA, readText(target));
        assertEquals(10, transferred);
    }

    @Test public void cancellationDuringBackoffReleasesConnectionAndKeepsCheckpoint() throws Exception {
        Reply first = new Reply(200, "012");
        duringWait = () -> {
            assertTrue(first.disconnected);
            cancel = true;
        };
        assertThrows(InterruptedException.class, () -> fetch(first));
        assertTrue(waited > 0 && waited <= 250);
        assertEquals(1, requests.size());
        assertEquals("012", readText(part));
        assertEquals(OLD, readText(target));
    }

    @Test public void overlongBodyReadsOnlyOneExcessByteAndCannotLeaveACompleteStage() throws Exception {
        writeText(part, "0123");
        Reply extra = new Reply(206, "456789EXTRA").range("4-9/10");
        assertThrows(IOException.class, () -> fetch(extra));
        assertEquals(4, extra.body.available());
        assertEquals("0123", readText(part));
        assertEquals(OLD, readText(target));
        assertEquals(0, waited);
    }

    @Test public void failedEofReadCannotTurnIntoLocalCompletionOnRetry() throws Exception {
        writeText(part, "0123");
        Reply dropped = new Reply(206, "456789").range("4-9/10");
        dropped.body = new FilterInputStream(dropped.body) {
            @Override public int read() throws IOException { throw new IOException("lost final chunk"); }
        };
        fetch(dropped, new Reply(206, "456789").range("4-9/10"));
        assertEquals(List.of("bytes=4-", "bytes=4-"), requests);
        assertEquals(DATA, readText(target));
    }

    @Test public void cancellationRacingTheLastReadPreservesTheOldFileAndPrefix() throws Exception {
        writeText(part, "0123");
        Reply tail = new Reply(206, "456789").range("4-9/10");
        tail.body = new FilterInputStream(tail.body) {
            @Override public int read() throws IOException {
                cancel = true;
                throw new IOException("disconnected");
            }
        };
        assertThrows(InterruptedException.class, () -> fetch(tail));
        assertTrue(tail.disconnected);
        assertEquals(0, waited);
        assertEquals("0123", readText(part));
        assertEquals(OLD, readText(target));
    }

    @Test public void spaceLostWhileStreamingStopsBeforeTheLastWrite() throws Exception {
        Reply response = new Reply(200, DATA);
        response.body = new FilterInputStream(response.body) {
            @Override public int read(byte[] b, int off, int len) throws IOException {
                return super.read(b, off, Math.min(5, len));
            }
        };
        assertThrows(IOException.class, () -> job.fetch(entry, () -> response, new Progress() {
            @Override public void update(long position, int received) {
                if (received > 0) free = MARGIN;
            }
        }));
        assertEquals("01234", readText(part));
        assertEquals(OLD, readText(target));
        assertEquals(0, waited);
    }

    @Test public void damagedPrefixesAndOldCompleteStagesMustPassTheSameHashCheck() throws Exception {
        writeText(part, "xxxx");
        fetch(new Reply(206, "456789").range("4-9/10"), new Reply(200, DATA));
        assertEquals(Arrays.asList("bytes=4-", null), requests);
        assertEquals(DATA, readText(target));
        for (String stale : List.of(OLD, DATA + "oversize")) {
            writeText(part, stale);
            requests.clear();
            assertThrows(IOException.class, () -> fetch(new Reply(200, OLD)));
            assertEquals(1, requests.size());
            assertNull(requests.get(0));
            assertEquals(DATA, readText(target));
            assertFalse(Files.exists(part));
        }
    }

    @Test public void verifiesStoredBytesAndRechecksPauseBeforePublication() throws Exception {
        assertThrows(IOException.class, () -> job.fetch(entry, () -> new Reply(200, DATA), new Progress() {
            @Override public void update(long position, int received) throws IOException {
                if (position == DATA.length()) writeText(part, OLD);
            }
        }));
        assertEquals(OLD, readText(target));
        assertFalse(Files.exists(part));
        assertThrows(IOException.class, () -> job.fetch(entry, () -> new Reply(200, DATA), new Progress() {
            @Override public void update(long position, int received) { paused = position == DATA.length(); }
        }));
        assertEquals(OLD, readText(target));
        assertEquals(DATA, readText(part));
        paused = false;
        fetch(); // A valid interrupted stage finishes without another request.
        assertEquals(DATA, readText(target));
    }

    @Test public void failedAtomicMoveDoesNotDeleteTheExistingDestination() throws Exception {
        Files.delete(target);
        Files.createDirectory(target); // A delete-then-rename would silently remove this empty directory.
        writeText(part, DATA);
        assertThrows(IOException.class, () -> fetch());
        assertTrue(Files.isDirectory(target));
        assertEquals(DATA, readText(part));
    }

    @Test public void aliasOfTorrentFileCannotBecomeAWritableStage() throws Exception {
        writeText(target, "old");
        try {
            Files.createLink(part, target);
        } catch (IOException | UnsupportedOperationException unavailable) {
            Assume.assumeNoException("Hard links unavailable", unavailable);
        }
        assertThrows(IOException.class, () -> fetch(new Reply(200, DATA)));
        assertTrue(requests.isEmpty());
        assertEquals("old", readText(target));
    }
}
