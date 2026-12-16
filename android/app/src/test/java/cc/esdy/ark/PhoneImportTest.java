package cc.esdy.ark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Real HTTP requests with controlled disconnects, range responses and disk failures. */
public class PhoneImportTest {
    private static final String SUBJECT = "Core/01-General-Knowledge";
    private static final String ZIM = SUBJECT + "/a book.zim", PDF = SUBJECT + "/sub/book.pdf";
    private static final int CUT = 81_123;
    private final byte[] zim = new byte[(1 << 20) + 19], pdf = new byte[100_013];
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> opened = new ArrayList<>();
    private final List<Set<String>> imported = new ArrayList<>();
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private File pack;
    private ServerSocket server;
    private Thread worker;
    private volatile Throwable serverFailure;
    private PackImport.Manifest manifest;
    private ModuleCatalog catalog;
    private volatile String listing;
    private volatile Reply reply = this::normal;

    private interface Reply {
        void send(OutputStream out, String path, String range) throws IOException;
    }

    @Before public void setUp() throws Exception {
        pack = temp.newFolder("receiver");
        for (int i = 0; i < zim.length; i++) zim[i] = (byte) (i * 31);
        for (int i = 0; i < pdf.length; i++) pdf[i] = (byte) (i * 13);
        manifest = PackImport.parse((row(ZIM, zim) + row(PDF, pdf)).getBytes(StandardCharsets.UTF_8), "sig");
        catalog = catalog(manifest);
        listing = ZIM + "\t" + zim.length + "\n" + PDF + "\t" + pdf.length + "\n";
        server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        worker = new Thread(this::serve, "phone-import-test");
        worker.start();
    }

    private void serve() {
        while (!server.isClosed()) {
            try (Socket client = server.accept()) {
                client.setSoTimeout(3000);
                BufferedReader input = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                String first = input.readLine();
                if (first == null) continue;
                String path = URLDecoder.decode(first.split(" ")[1].split("/", 4)[3], "UTF-8");
                String range = null;
                for (String line; (line = input.readLine()) != null && !line.isEmpty(); ) {
                    if (line.regionMatches(true, 0, "Range:", 0, 6)) range = line.substring(6).trim();
                }
                OutputStream out = new BufferedOutputStream(client.getOutputStream());
                if (path.equals("list")) send(out, 200, listing.getBytes(StandardCharsets.UTF_8));
                else if (path.equals("MANIFEST.tsv") || path.equals("MANIFEST.tsv.sig")) {
                    try (InputStream in = getClass().getResourceAsStream("/" + path)) {
                        send(out, 200, in.readAllBytes());
                    }
                } else {
                    requests.add(path + ":" + (range == null ? "full" : range));
                    reply.send(out, path, range);
                }
                out.flush();
            } catch (SocketException closed) {
                // Cancellation and rejected responses can close the client mid-write.
            } catch (Throwable failure) {
                serverFailure = failure;
                return;
            }
        }
    }

    @After public void shutdown() throws Exception {
        if (server != null) server.close();
        if (worker != null) {
            worker.join(5000);
            assertFalse(worker.isAlive());
        }
        if (serverFailure != null) throw new AssertionError(serverFailure);
    }

    private HttpPackSource source(String token) {
        String base = "http://127.0.0.1:" + server.getLocalPort() + "/s/" + token;
        return new HttpPackSource(base, url -> {
            opened.add(url.getPath());
            return url.openConnection(Proxy.NO_PROXY);
        });
    }

    private static String row(String path, byte[] data) throws Exception {
        return path + "\t" + data.length + "\t"
                + PackImport.hex(MessageDigest.getInstance("SHA-256").digest(data)) + "\n";
    }

    private static ModuleCatalog catalog(PackImport.Manifest m) {
        return ModuleCatalog.build(List.copyOf(m.entries.keySet()),
                m.entries.values().stream().map(e -> e.bytes).toList());
    }

    private static void headers(OutputStream out, int status, int length, String extra) throws IOException {
        String size = length < 0 ? "" : "Content-Length: " + length + "\r\n";
        out.write(("HTTP/1.1 " + status + " Test\r\nConnection: close\r\n" + size
                + (extra.isEmpty() ? "" : extra + "\r\n") + "\r\n").getBytes(StandardCharsets.US_ASCII));
    }

    private static void send(OutputStream out, int status, byte[] data) throws IOException {
        headers(out, status, data.length, "");
        out.write(data);
    }

    private void normal(OutputStream out, String path, String range) throws IOException {
        byte[] data = ZIM.equals(path) ? zim : pdf;
        if (range == null) {
            send(out, 200, data);
            return;
        }
        int start = Integer.parseInt(range.substring("bytes=".length(), range.length() - 1));
        headers(out, 206, data.length - start, "Content-Range: bytes " + start + "-" + (data.length - 1) + "/" + data.length);
        out.write(data, start, data.length - start);
    }

    private static class Progress implements PackImport.Progress {
        final List<Long> positions = new ArrayList<>();
        boolean cancelled, interrupted;
        @Override public void subject(String id, PackImport.Status status) {}
        @Override public void file(String id, String rel, long done, long total) { positions.add(done); }
        @Override public boolean cancelled() { return cancelled; }
        @Override public boolean interrupted() { return interrupted; }
    }

    private List<PackImport.SubjectPlan> plan(HttpPackSource source, Set<String> verified) throws IOException {
        return PackImport.plan(manifest, catalog, pack, source, verified);
    }

    private PackImport.Summary copy(String id, Progress progress) throws Exception {
        HttpPackSource source = source("again");
        List<PackImport.SubjectPlan> chosen = PackImport.select(plan(source, Set.of()), Set.of(id));
        assertEquals(1, chosen.size());
        return PackImport.copy(manifest, chosen, source, pack, progress, imported::add);
    }

    /** Leave the signed length in the headers but close the connection mid-body. */
    private void drop(String id) throws Exception {
        reply = (x, path, range) -> {
            byte[] data = path.equals(ZIM) ? zim : pdf;
            headers(x, 200, data.length, "");
            x.write(data, 0, CUT);
        };
        assertEquals(1, copy(id, new Progress()).failed);
        assertFalse(new File(pack, id).exists());
        assertTrue(imported.isEmpty());
        reply = this::normal;
        requests.clear();
    }

    private Path stage() throws IOException {
        try (Stream<Path> paths = Files.walk(pack.toPath())) {
            return paths.filter(p -> p.toString().endsWith(".part")).findFirst().orElseThrow();
        }
    }

    @Test public void signedListCanNarrowButNeverExpandTheCatalogueOrSplitTheMap() throws Exception {
        String first = SUBJECT + "/theworldfactbook_en_all_2026-02.zim";
        String second = SUBJECT + "/wikipedia_en-simple_all_maxi_2026-09.zim";
        String chapter = "Core/02-Health-and-Sanitation/OpenStax/Clinical-Nursing-Skills.pdf";
        String tiles = "Core/05-Maps/Desktop-Map/india.pmtiles";
        HttpPackSource src = source("paired");
        manifest = PackImport.readAndVerify(src, SshSig.releaseKey());
        catalog = catalog(manifest);
        listing = first + "\t407350139\n" + second + "\t3121060947\n" + chapter + "\t95717314\n"
                + tiles + "\t2596830363\n" + "Core/02-Health-and-Sanitation/OpenStax/Fundamentals-of-Nursing.pdf\t-1\n"
                + "Core/03-Food-and-Growing/zimgit-food-preparation_en_2025-04.zim\t1\n"
                + SUBJECT + "/unlisted.pdf\t1234\n";
        List<PackImport.SubjectPlan> rows = plan(src, Set.of());
        assertEquals(List.of(SUBJECT, first, second, chapter), rows.stream().map(p -> p.module.id).toList());
        assertEquals(Set.of(SUBJECT, chapter), PackImport.defaultSelection(rows));
        assertEquals(3_624_128_400L, PackImport.select(rows, Set.of(first, SUBJECT, second, chapter))
                .stream().mapToLong(p -> p.missingBytes).sum());
        assertEquals(List.of("/s/paired/MANIFEST.tsv", "/s/paired/MANIFEST.tsv.sig", "/s/paired/list"), opened);
        assertTrue(requests.isEmpty());
    }

    @Test public void aBookCopiesIndependentlyAndTheSubjectUpgradeOnlyFetchesMissingFiles() throws Exception {
        assertEquals(1, copy(PDF, new Progress()).imported);
        assertEquals(List.of(Set.of(PDF)), imported);
        assertFalse(new File(pack, ZIM).exists());
        HttpPackSource src = source("all");
        List<PackImport.SubjectPlan> rows = plan(src, Set.of(PDF));
        assertEquals(PackImport.Status.PARTIAL, rows.get(0).status);
        assertEquals(zim.length, rows.get(0).missingBytes);
        assertEquals(PackImport.Status.ALREADY_SAVED, rows.get(2).status);
        assertEquals(Set.of(SUBJECT), PackImport.defaultSelection(rows));
        // Even a caller passing both parent and child plans can never queue a file twice.
        assertEquals(1, PackImport.copy(manifest, rows, src, pack, new Progress(), imported::add).imported);
        // The new ZIM is checkpointed before checking the old PDF; the final edit folds both into the subject.
        assertEquals(List.of(Set.of(PDF), Set.of(ZIM), Set.of(SUBJECT)), imported);
        assertEquals(List.of(PDF + ":full", ZIM + ":full"), requests);
        assertTrue(plan(src, Set.of(SUBJECT)).stream().allMatch(p -> p.status == PackImport.Status.ALREADY_SAVED));
        listing = PDF + "\t" + pdf.length + "\n";
        List<PackImport.SubjectPlan> single = plan(source("one"), Set.of(SUBJECT));
        assertEquals(1, single.size());
        assertEquals(PDF, single.get(0).module.id);
        assertEquals(PackImport.Status.ALREADY_SAVED, single.get(0).status);
    }

    @Test public void individuallySelectedBooksShareOneDestinationManifestCheck() throws Exception {
        HttpPackSource src = source("books");
        List<PackImport.SubjectPlan> chosen = PackImport.select(plan(src, Set.of()), Set.of(ZIM, PDF));
        Path list = pack.toPath().resolve("MANIFEST.tsv"), sig = pack.toPath().resolve("MANIFEST.tsv.sig");
        Files.write(list, manifest.bytes);
        Files.write(sig, manifest.signature.getBytes(StandardCharsets.US_ASCII));
        FileTime marker = FileTime.fromMillis(1_000_000_000_000L);
        PackImport.Summary result = PackImport.copy(manifest, chosen, src, pack, new Progress(), ids -> {
            imported.add(ids);
            if (imported.size() == 1) {
                // Backdate access after the first commit: a second read updates it even with relatime.
                Files.setAttribute(list, "lastAccessTime", marker);
                Files.setAttribute(sig, "lastAccessTime", marker);
            }
        });
        assertEquals(2, result.imported);
        assertEquals(List.of(Set.of(ZIM), Set.of(PDF)), imported);
        assertEquals(marker, Files.getAttribute(list, "lastAccessTime"));
        assertEquals(marker, Files.getAttribute(sig, "lastAccessTime"));
    }

    @Test public void interruptedSubjectPublishesTheCheckedBookAndResumesOnlyTheNextBook() throws Exception {
        Progress timeout = new Progress() {
            @Override public void file(String id, String rel, long done, long total) {
                if (rel.equals(PDF)) interrupted = true;
            }
        };
        PackImport.Summary stopped = copy(SUBJECT, timeout);
        assertTrue(stopped.cancelled);
        assertEquals(1, stopped.imported);
        assertEquals(List.of(Set.of(ZIM)), imported);
        assertArrayEquals(zim, Files.readAllBytes(new File(pack, ZIM).toPath()));
        assertFalse(new File(pack, PDF).exists());
        long prefix = PackImport.partialBytes(pack);
        assertTrue(prefix > 0 && prefix <= pdf.length);

        requests.clear();
        HttpPackSource src = source("retry");
        List<PackImport.SubjectPlan> chosen = PackImport.select(plan(src, Set.of(ZIM)), Set.of(SUBJECT));
        assertEquals(pdf.length - prefix, chosen.get(0).missingBytes);
        assertEquals(1, PackImport.copy(manifest, chosen, src, pack, new Progress(), imported::add).imported);
        assertEquals(List.of(Set.of(ZIM), Set.of(SUBJECT)), imported);
        assertEquals(prefix == pdf.length ? List.of() : List.of(PDF + ":bytes=" + prefix + "-"), requests);
        assertArrayEquals(pdf, Files.readAllBytes(new File(pack, PDF).toPath()));
        assertEquals(0, PackImport.partialBytes(pack));
    }

    @Test public void aFreshSessionResumesTheExactOffsetAndReportsOnlyOutstandingBytes() throws Exception {
        drop(ZIM);
        assertEquals(CUT, PackImport.partialBytes(pack));
        assertFalse(new File(pack, "MANIFEST.tsv").exists());
        HttpPackSource src = source("new-peer");
        List<PackImport.SubjectPlan> rows = plan(src, Set.of());
        PackImport.SubjectPlan book = rows.get(1);
        assertEquals(PackImport.Status.PARTIAL, book.status);
        assertEquals(CUT, book.partialBytes);
        assertEquals(zim.length - CUT, book.missingBytes);
        assertEquals(zim.length - CUT + pdf.length, rows.get(0).missingBytes);
        Progress progress = new Progress();
        assertEquals(1, PackImport.copy(manifest, List.of(book), src, pack, progress, imported::add).imported);
        assertEquals(List.of(ZIM + ":bytes=" + CUT + "-"), requests);
        assertEquals("/s/new-peer/" + SUBJECT + "/a%20book.zim", opened.get(opened.size() - 1));
        assertEquals(CUT, progress.positions.get(0).longValue());
        assertEquals(zim.length, progress.positions.get(progress.positions.size() - 1).longValue());
        assertArrayEquals(zim, Files.readAllBytes(new File(pack, ZIM).toPath()));
        assertArrayEquals(manifest.bytes, Files.readAllBytes(new File(pack, "MANIFEST.tsv").toPath()));
        assertEquals(List.of(Set.of(ZIM)), imported);
        assertEquals(0, PackImport.partialBytes(pack));
    }

    @Test public void interruptedAfterTheLastWriteFinishesLocallyOnRetry() throws Exception {
        Progress timeLimit = new Progress() {
            @Override public void file(String id, String rel, long done, long total) { interrupted = done == total; }
        };
        assertTrue(copy(ZIM, timeLimit).cancelled);
        assertEquals(zim.length, PackImport.partialBytes(pack));
        assertFalse(new File(pack, ZIM).exists());
        assertTrue(imported.isEmpty());
        requests.clear();
        assertEquals(1, copy(ZIM, new Progress()).imported);
        assertTrue(requests.isEmpty());
        assertArrayEquals(zim, Files.readAllBytes(new File(pack, ZIM).toPath()));
    }

    @Test public void aSecondDisconnectAdvancesTheCheckpointRatherThanReplayingTheTail() throws Exception {
        drop(ZIM);
        reply = (x, path, range) -> {
            headers(x, 206, zim.length - CUT, "Content-Range: bytes " + CUT + "-" + (zim.length - 1) + "/" + zim.length);
            x.write(zim, CUT, 9001);
        };
        assertEquals(1, copy(ZIM, new Progress()).failed);
        assertEquals(CUT + 9001, PackImport.partialBytes(pack));
        reply = this::normal;
        assertEquals(1, copy(ZIM, new Progress()).imported);
        assertEquals(List.of(ZIM + ":bytes=" + CUT + "-", ZIM + ":bytes=" + (CUT + 9001) + "-"), requests);
        assertArrayEquals(zim, Files.readAllBytes(new File(pack, ZIM).toPath()));
    }

    @Test public void offsetsBeyondTwoGiBAreNotNarrowedToInts() throws Exception {
        long start = 3_121_060_943L;
        PackImport.Entry big = new PackImport.Entry(ZIM, start + 4, "unused");
        byte[] last = {1, 2, 3, 4};
        reply = (x, path, range) -> {
            headers(x, 206, last.length, "Content-Range: bytes 3121060943-3121060946/3121060947");
            x.write(last);
        };
        try (HttpPackSource.Response in = source("large").openFile(big, start)) {
            assertEquals(start, in.offset);
            assertArrayEquals(last, in.readAllBytes());
        }
        assertEquals(List.of(ZIM + ":bytes=3121060943-"), requests);
    }

    @Test public void cancellationDiscardsOnlySelectedStagesAndClearNeverTouchesOtherSubsystems() throws Exception {
        drop(PDF);
        drop(ZIM);
        assertEquals(2L * CUT, PackImport.partialBytes(pack));
        Progress cancel = new Progress() {
            @Override public void file(String id, String rel, long done, long total) { cancelled = done > CUT; }
        };
        assertTrue(copy(ZIM, cancel).cancelled);
        assertFalse(new File(pack, ZIM).exists());
        assertEquals(CUT, PackImport.partialBytes(pack));
        assertArrayEquals(Arrays.copyOf(pdf, CUT), Files.readAllBytes(stage()));
        byte[] otherData = "not a phone stage".getBytes(StandardCharsets.UTF_8);
        byte[] webSeedData = "web seed".getBytes(StandardCharsets.UTF_8);
        Path other = Files.write(stage().resolveSibling("other.part"), otherData);
        Path webSeed = Files.write(new File(pack, ZIM + ".part").toPath(), webSeedData);
        PackImport.clearPartials(pack);
        PackImport.clearPartials(pack);
        assertEquals(0, PackImport.partialBytes(pack));
        assertArrayEquals(otherData, Files.readAllBytes(other));
        assertArrayEquals(webSeedData, Files.readAllBytes(webSeed));
        assertTrue(imported.isEmpty());
    }

    @Test public void incompatibleOrMissingRangesRestartOnceWithoutAppendingTheirBodies() throws Exception {
        byte[] small = new byte[12];
        PackImport.Entry file = new PackImport.Entry(ZIM, small.length, "unused");
        for (String value : List.of("bytes 2-11/12", "bytes 3-10/12", "bytes 3-11/13",
                "bytes 3-11/*", "absent", "wrong-length", "encoded", "416")) {
            requests.clear();
            reply = (x, path, range) -> {
                if (range == null) { send(x, 200, small); return; }
                if (value.equals("416")) { headers(x, 416, 0, ""); return; }
                String extra = value.equals("absent") ? "" : "Content-Range: "
                        + (value.equals("wrong-length") || value.equals("encoded") ? "bytes 3-11/12" : value);
                if (value.equals("encoded")) extra += "\r\nContent-Encoding: gzip";
                int size = value.equals("wrong-length") ? 8 : 9;
                headers(x, 206, size, extra);
                x.write(new byte[size]);
            };
            try (HttpPackSource.Response in = source("range").openFile(file, 3)) {
                assertEquals(value, 0, in.offset);
                assertArrayEquals(small, in.readAllBytes());
            }
            assertEquals(value, List.of(ZIM + ":bytes=3-", ZIM + ":full"), requests);
        }
    }

    @Test public void aCancelRacingTheNetworkFailureStillCleansTheSelectedPrefix() throws Exception {
        drop(ZIM);
        Progress progress = new Progress();
        HttpPackSource src = source("cancel");
        List<PackImport.SubjectPlan> chosen = PackImport.select(plan(src, Set.of()), Set.of(ZIM));
        Progress stop = new Progress() {
            @Override public void subject(String id, PackImport.Status status) { src.disconnect(); }
            @Override public boolean cancelled() { return progress.cancelled; }
        };
        // An involuntary disconnect, unlike a subsequent user cancellation, must keep the prefix.
        assertEquals(1, PackImport.copy(manifest, chosen, src, pack, stop, imported::add).failed);
        assertEquals(CUT, PackImport.partialBytes(pack));
        HttpPackSource cancelling = new HttpPackSource("http://127.0.0.1:" + server.getLocalPort()
                + "/s/stop", url -> {
            if (url.getPath().endsWith("/list")) return url.openConnection(Proxy.NO_PROXY);
            progress.cancelled = true;
            throw new IOException("disconnected");
        });
        assertTrue(PackImport.copy(manifest, chosen, cancelling, pack, progress, imported::add).cancelled);
        assertEquals(0, PackImport.partialBytes(pack));
        assertTrue(imported.isEmpty());
        assertTrue(requests.isEmpty());
    }

    @Test public void redirectOrExpiredSessionKeepsPrefixAndIgnoredRangeRestartsInPlace() throws Exception {
        drop(ZIM);
        reply = (x, path, range) -> headers(x, 302, 0, "Location: /s/other/" + PDF);
        assertEquals(1, copy(ZIM, new Progress()).failed);
        assertEquals(CUT, PackImport.partialBytes(pack));
        reply = (x, path, range) -> send(x, 200, zim);
        assertEquals(1, copy(ZIM, new Progress()).imported);
        assertEquals(List.of(ZIM + ":bytes=" + CUT + "-", ZIM + ":bytes=" + CUT + "-"), requests);
        assertArrayEquals(zim, Files.readAllBytes(new File(pack, ZIM).toPath()));
    }

    @Test public void aDifferentSignedHashAtTheSamePathAndSizeMustStartAtZero() throws Exception {
        drop(ZIM);
        zim[0]++;
        manifest = PackImport.parse((row(ZIM, zim) + row(PDF, pdf)).getBytes(StandardCharsets.UTF_8), "new");
        assertEquals(zim.length, plan(source("changed"), Set.of()).get(1).missingBytes);
        assertEquals(1, copy(ZIM, new Progress()).imported);
        assertEquals(List.of(ZIM + ":full"), requests);
        assertEquals(0, PackImport.partialBytes(pack));
        assertArrayEquals(zim, Files.readAllBytes(new File(pack, ZIM).toPath()));
    }

    @Test public void aDamagedPrefixIsRetriedFromZeroAndNeverPromotedUnchecked() throws Exception {
        drop(ZIM);
        Files.write(stage(), new byte[CUT]);
        assertEquals(1, copy(ZIM, new Progress()).imported);
        assertEquals(List.of(ZIM + ":bytes=" + CUT + "-", ZIM + ":full"), requests);
        assertEquals(List.of(Set.of(ZIM)), imported);
        assertArrayEquals(zim, Files.readAllBytes(new File(pack, ZIM).toPath()));
    }

    @Test public void oversizedStagesAndAnOverlongChunkedResponseAreDiscarded() throws Exception {
        drop(PDF);
        Files.write(stage(), new byte[pdf.length + 1]);
        assertEquals(pdf.length, plan(source("size"), Set.of()).get(2).missingBytes);
        reply = (x, path, range) -> {
            headers(x, 200, -1, "Transfer-Encoding: chunked");
            x.write((Integer.toHexString(pdf.length + 1) + "\r\n").getBytes(StandardCharsets.US_ASCII));
            x.write(pdf);
            x.write(1);
            x.write("\r\n0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        };
        assertEquals(1, copy(PDF, new Progress()).failed);
        assertEquals(List.of(PDF + ":full"), requests);
        assertEquals(0, PackImport.partialBytes(pack));
        assertFalse(new File(pack, PDF).exists());
        assertTrue(imported.isEmpty());
    }

    @Test public void badSourceAndSilentDiskCorruptionBothLeaveTheOldTargetIntact() throws Exception {
        Path target = new File(pack, ZIM).toPath();
        Files.createDirectories(target.getParent());
        byte[] old = "previous".getBytes(StandardCharsets.UTF_8);
        Files.write(target, old);
        reply = (x, path, range) -> send(x, 200, new byte[zim.length]);
        assertEquals(1, copy(ZIM, new Progress()).failed);
        assertArrayEquals(old, Files.readAllBytes(target));
        assertEquals(0, PackImport.partialBytes(pack));
        reply = this::normal;
        Progress damagedDisk = new Progress() {
            @Override public void file(String id, String rel, long done, long total) {
                if (done != total) return;
                try { Files.write(stage(), new byte[zim.length]); }
                catch (IOException e) { throw new AssertionError(e); }
            }
        };
        assertEquals(1, copy(ZIM, damagedDisk).failed);
        assertArrayEquals(old, Files.readAllBytes(target));
        assertTrue(imported.isEmpty());
        assertEquals(0, PackImport.partialBytes(pack));
    }

    @Test public void freeSpaceCheckAccountsForThePrefixAndPreservesItOnFailure() throws Exception {
        drop(ZIM);
        long needed = LibraryMover.MARGIN_BYTES + zim.length - CUT;
        pack = new File(pack.getPath()) {
            @Override public long getUsableSpace() { return needed - 1; }
        };
        PackImport.Summary failed = copy(ZIM, new Progress());
        assertEquals(1, failed.failed);
        assertTrue(failed.lowStorage);
        assertEquals(CUT, PackImport.partialBytes(pack));
        assertTrue(requests.isEmpty());
        pack = new File(pack.getPath()) {
            @Override public long getUsableSpace() { return needed; }
        };
        assertEquals(1, copy(ZIM, new Progress()).imported);
        assertEquals(List.of(ZIM + ":bytes=" + CUT + "-"), requests);
    }

    @Test public void neitherResumeNorCleanupFollowsAStagingDirectoryLink() throws Exception {
        drop(ZIM);
        Path original = stage();
        Path away = Files.move(original.getParent(), temp.getRoot().toPath().resolve("elsewhere"));
        try {
            Files.createSymbolicLink(original.getParent(), away);
        } catch (IOException | UnsupportedOperationException e) {
            Assume.assumeNoException("symbolic links are unavailable", e);
        }
        assertEquals(0, PackImport.partialBytes(pack));
        assertThrows(IOException.class, () -> PackImport.clearPartials(pack));
        assertThrows(IOException.class, () -> copy(ZIM, new Progress()));
        assertArrayEquals(Arrays.copyOf(zim, CUT), Files.readAllBytes(away.resolve(original.getFileName())));
        assertTrue(requests.isEmpty());
    }
}
