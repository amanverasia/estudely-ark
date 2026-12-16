package cc.esdy.ark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Copying, hashing, cancellation and failure cleanup (docs/IMPORT-FROM-STORAGE.md §4 steps 8-9, §5). */
public class PackImportCopyTest {
    private static final String GENERAL = "Core/01-General-Knowledge";
    private static final String FOOD = "Core/03-Food-and-Growing";

    private Path root, source, pack;
    private ModuleCatalog catalog;

    @Before public void setUp() throws Exception {
        root = Files.createTempDirectory("ark-import-copy");
        source = Files.createDirectories(root.resolve("source"));
        pack = Files.createDirectories(root.resolve("pack"));
        catalog = ModuleCatalog.build(
                List.of(GENERAL + "/one.zim", FOOD + "/two.zim"), List.of(1L, 1L));
    }

    @After public void tearDown() throws Exception {
        deleteTree(root);
    }

    @Test public void successCopiesExactBytesAndMarksEachSubject() throws Exception {
        byte[] one = "general knowledge".getBytes(StandardCharsets.UTF_8);
        byte[] two = "food and growing".getBytes(StandardCharsets.UTF_8);
        writeSource(GENERAL + "/one.zim", one);
        writeSource(FOOD + "/two.zim", two);
        PackImport.Manifest m = manifest(line(GENERAL + "/one.zim", one), line(FOOD + "/two.zim", two));
        RecordingProgress progress = new RecordingProgress();
        RecordingSink sink = new RecordingSink();

        PackImport.Summary summary = copy(m, new FileSource(source), progress, sink);

        assertEquals(2, summary.imported);
        assertEquals(0, summary.failed);
        assertFalse(summary.cancelled);
        assertEquals((long) (one.length + two.length), summary.bytes);
        assertEquals(List.of(Set.of(GENERAL), Set.of(FOOD)), sink.calls);
        assertEquals(List.of(GENERAL + ":NEW", FOOD + ":NEW"), progress.subjects);
        assertArrayEquals(one, Files.readAllBytes(pack.resolve(GENERAL + "/one.zim")));
        assertArrayEquals(two, Files.readAllBytes(pack.resolve(FOOD + "/two.zim")));
        assertArrayEquals(m.bytes, Files.readAllBytes(pack.resolve("MANIFEST.tsv")));
        assertArrayEquals(m.signature.getBytes(StandardCharsets.US_ASCII),
                Files.readAllBytes(pack.resolve("MANIFEST.tsv.sig")));
        assertNoPartFiles();
    }

    @Test public void unknownLengthStillChecksSignedLengthAndHash() throws Exception {
        String path = GENERAL + "/one.zim";
        byte[] data = "verified".getBytes(StandardCharsets.UTF_8);
        PackImport.Manifest m = manifest(line(path, data));
        PackImport.Source unknown = new FileSource(source) {
            @Override public long size(String rel) { return -1; }
        };
        for (String value : List.of("short", "longer than expected", "mismatch")) {
            writeSource(path, value.getBytes(StandardCharsets.UTF_8));
            assertEquals(1, copy(m, unknown, new RecordingProgress(), new RecordingSink()).failed);
            assertFalse(Files.exists(pack.resolve(path)));
            assertNoPartFiles();
        }
        writeSource(path, data);
        assertEquals(1, copy(m, unknown, new RecordingProgress(), new RecordingSink()).imported);
        assertArrayEquals(data, Files.readAllBytes(pack.resolve(path)));
    }

    @Test public void truncatedSourceLeavesNoPartOrTargetAndKeepsTheSource() throws Exception {
        byte[] full = "0123456789".getBytes(StandardCharsets.UTF_8);
        byte[] shortCopy = "01234".getBytes(StandardCharsets.UTF_8);
        writeSource(GENERAL + "/one.zim", shortCopy);
        PackImport.Manifest m = manifest(line(GENERAL + "/one.zim", full));
        PackImport.Source real = new FileSource(source);
        // Reports the signed size but hands out the shorter file, so the read loop itself notices.
        PackImport.Source lying = new PackImport.Source() {
            @Override public InputStream open(String rel) throws IOException { return real.open(rel); }
            @Override public long size(String rel) throws IOException { return full.length; }
            @Override public boolean exists(String rel) throws IOException { return real.exists(rel); }
        };

        PackImport.Summary summary = copy(m, lying, new RecordingProgress(), new RecordingSink());

        assertEquals(1, summary.failed);
        assertEquals(0, summary.imported);
        assertNoPartFiles();
        assertFalse(Files.exists(pack.resolve(GENERAL + "/one.zim")));
        assertArrayEquals(shortCopy, Files.readAllBytes(source.resolve(GENERAL + "/one.zim")));
    }

    @Test public void wrongHashLeavesNoPartOrTargetAndKeepsTheSource() throws Exception {
        byte[] actual = "hello".getBytes(StandardCharsets.UTF_8);
        byte[] expected = "HELLO".getBytes(StandardCharsets.UTF_8);
        writeSource(GENERAL + "/one.zim", actual);
        PackImport.Manifest m = manifest(line(GENERAL + "/one.zim", expected));

        PackImport.Summary summary = copy(m, new FileSource(source), new RecordingProgress(), new RecordingSink());

        assertEquals(1, summary.failed);
        assertEquals(0, summary.imported);
        assertNoPartFiles();
        assertFalse(Files.exists(pack.resolve(GENERAL + "/one.zim")));
        assertArrayEquals(actual, Files.readAllBytes(source.resolve(GENERAL + "/one.zim")));
    }

    @Test public void twoHashMismatchesStopTheImportWithoutLosingEarlierCheckpoints() throws Exception {
        byte[] actual = "hello".getBytes(StandardCharsets.UTF_8);
        byte[] expected = "HELLO".getBytes(StandardCharsets.UTF_8);
        String saved = GENERAL + "/saved.pdf", bad = GENERAL + "/one.zim", other = FOOD + "/two.zim";
        String later = "Core/06-Education-and-Books/later.zim";
        List<String> paths = List.of(saved, bad, other, later);
        catalog = ModuleCatalog.build(paths, List.of(5L, 5L, 5L, 5L));
        for (String path : paths) writeSource(path, actual);
        PackImport.Manifest m = manifest(line(saved, actual), line(bad, expected),
                line(other, expected), line(later, actual));
        RecordingSink sink = new RecordingSink();

        PackImport.Summary result = copy(m, new FileSource(source), new RecordingProgress(), sink);

        assertTrue(result.repeatedMismatch);
        assertEquals(1, result.imported);
        assertEquals(3, result.failed);
        assertEquals(List.of(Set.of(saved)), sink.calls);
        assertArrayEquals(actual, Files.readAllBytes(pack.resolve(saved)));
        assertNoPartFiles();
        for (String path : List.of(bad, other, later)) assertFalse(Files.exists(pack.resolve(path)));
    }

    @Test public void cancellationMidFileLeavesNoPartOrTargetAndKeepsTheSource() throws Exception {
        byte[] large = new byte[(1 << 20) + 100]; // more than one 1 MiB copy chunk
        for (int i = 0; i < large.length; i++) large[i] = (byte) (i * 31);
        writeSource(GENERAL + "/one.zim", large);
        PackImport.Manifest m = manifest(line(GENERAL + "/one.zim", large));
        RecordingProgress progress = new RecordingProgress();
        progress.cancelAfterFileCalls = 1;

        PackImport.Summary summary = copy(m, new FileSource(source), progress, new RecordingSink());

        assertTrue(summary.cancelled);
        assertEquals(0, summary.imported);
        assertFalse(progress.files.isEmpty());
        assertNoPartFiles();
        assertFalse(Files.exists(pack.resolve(GENERAL + "/one.zim")));
        assertArrayEquals(large, Files.readAllBytes(source.resolve(GENERAL + "/one.zim")));
    }

    @Test public void restartingCancellingAndFinishingDriveCopiesNeverTouchWebProgress() throws Exception {
        String path = GENERAL + "/one.zim";
        byte[] web = {9, 8}, good = {1, 2, 3}, bad = {4, 5, 6};
        writeTarget(path + ".part", web);
        writeTarget(path + ".import.part", bad); // Interrupted drive copy, not resumable.
        writeSource(path, good);
        PackImport.Manifest m = manifest(line(path, good));
        RecordingProgress stop = new RecordingProgress();
        stop.cancelAfterFileCalls = 1;
        RecordingSink sink = new RecordingSink();
        assertTrue(copy(m, new FileSource(source), stop, sink).cancelled);
        assertArrayEquals(web, Files.readAllBytes(pack.resolve(path + ".part")));
        assertFalse(Files.exists(pack.resolve(path + ".import.part")));

        writeSource(path, bad);
        assertEquals(1, copy(m, new FileSource(source), new RecordingProgress(), sink).failed);
        assertTrue(sink.calls.isEmpty());
        assertArrayEquals(web, Files.readAllBytes(pack.resolve(path + ".part")));
        assertFalse(Files.exists(pack.resolve(path + ".import.part")));

        writeSource(path, good);
        assertEquals(1, copy(m, new FileSource(source), new RecordingProgress(), sink).imported);
        assertArrayEquals(good, Files.readAllBytes(pack.resolve(path)));
        assertArrayEquals(web, Files.readAllBytes(pack.resolve(path + ".part")));
        assertFalse(Files.exists(pack.resolve(path + ".import.part")));
    }

    @Test public void equalLengthRepairNeedsRoomForAFullStageAboveTheReserve() throws Exception {
        String path = GENERAL + "/one.zim";
        byte[] good = new byte[1024], damaged = good.clone();
        damaged[0] = 1;
        writeTarget(path, damaged);
        writeSource(path, good);
        PackImport.Manifest m = manifest(line(path, good));
        FileSource drive = new FileSource(source);
        long[] free = {LibraryMover.MARGIN_BYTES + good.length - 1};
        File limited = new File(pack.toString()) {
            @Override public long getUsableSpace() { return free[0]; }
        };
        List<PackImport.SubjectPlan> plans = PackImport.plan(m, catalog, limited, drive, Set.of());
        assertEquals(0, plans.get(0).missingBytes);
        RecordingSink sink = new RecordingSink();
        RecordingProgress progress = new RecordingProgress();
        PackImport.Summary failed = PackImport.copy(m, plans, drive, limited, progress, sink);
        assertTrue(failed.lowStorage);
        assertEquals(1, failed.failed);
        assertTrue(progress.files.isEmpty());
        assertTrue(sink.calls.isEmpty());
        assertArrayEquals(damaged, Files.readAllBytes(pack.resolve(path)));
        assertNoPartFiles();

        free[0]++;
        assertEquals(1, PackImport.copy(m, plans, drive, limited, progress, sink).imported);
        assertArrayEquals(good, Files.readAllBytes(pack.resolve(path)));
    }

    @Test public void spaceLostDuringRepairStopsBeforeReplacingTheOldFileOrStartingAnother() throws Exception {
        String path = GENERAL + "/one.zim", later = FOOD + "/two.zim";
        byte[] good = new byte[(1 << 20) + 100], damaged = good.clone();
        damaged[0] = 1;
        writeTarget(path, damaged);
        writeSource(path, good);
        writeSource(later, new byte[1]);
        PackImport.Manifest m = manifest(line(path, good), line(later, new byte[1]));
        RecordingProgress progress = new RecordingProgress();
        File shrinking = new File(pack.toString()) {
            @Override public long getUsableSpace() {
                return LibraryMover.MARGIN_BYTES + (progress.files.isEmpty() ? good.length : 0);
            }
        };
        FileSource drive = new FileSource(source);
        RecordingSink sink = new RecordingSink();
        PackImport.Summary result = PackImport.copy(m, PackImport.plan(m, catalog, shrinking, drive, Set.of()),
                drive, shrinking, progress, sink);
        assertTrue(result.lowStorage);
        assertEquals(2, result.failed);
        assertEquals(1, progress.subjects.size());
        assertFalse(progress.files.isEmpty());
        assertTrue(sink.calls.isEmpty());
        assertArrayEquals(damaged, Files.readAllBytes(pack.resolve(path)));
        assertFalse(Files.exists(pack.resolve(later)));
        assertNoPartFiles();
    }

    @Test public void stoppedSubjectKeepsOnlyFinishedBooksAndRetryCompletesTheSubject() throws Exception {
        String first = GENERAL + "/one.zim", second = GENERAL + "/two.pdf";
        byte[] book = {1, 2, 3}, chapter = {4, 5};
        catalog = ModuleCatalog.build(List.of(first, second), List.of(3L, 2L));
        writeSource(first, book);
        writeSource(second, chapter);
        PackImport.Manifest m = manifest(line(first, book), line(second, chapter));
        RecordingSink sink = new RecordingSink();
        FileSource drive = new FileSource(source) {
            @Override public InputStream open(String rel) throws IOException {
                if (rel.equals(second)) {
                    // Even a process death in the next read must leave the first book available.
                    assertEquals(List.of(Set.of(first)), sink.calls);
                    assertArrayEquals(book, Files.readAllBytes(pack.resolve(first)));
                    assertArrayEquals(m.bytes, Files.readAllBytes(pack.resolve("MANIFEST.tsv")));
                    assertArrayEquals(m.signature.getBytes(StandardCharsets.US_ASCII),
                            Files.readAllBytes(pack.resolve("MANIFEST.tsv.sig")));
                }
                return super.open(rel);
            }
        };
        RecordingProgress stop = new RecordingProgress();
        stop.cancelAfterFileCalls = 2;
        PackImport.Summary stopped = copy(m, drive, stop, sink);
        assertTrue(stopped.cancelled);
        assertEquals(1, stopped.imported);
        assertEquals(book.length, stopped.bytes);
        assertEquals(List.of(Set.of(first)), sink.calls);
        assertFalse(Files.exists(pack.resolve(second)));
        assertNoPartFiles();

        List<PackImport.SubjectPlan> retry = PackImport.plan(m, catalog, pack.toFile(), drive, Set.of(first));
        assertEquals(chapter.length, retry.get(0).missingBytes);
        assertEquals(1, PackImport.copy(m, retry, drive, pack.toFile(), new RecordingProgress(), sink).imported);
        assertEquals(List.of(Set.of(first), Set.of(GENERAL)), sink.calls);
    }

    @Test public void aBadMapFileNeverPublishesItsOtherAssetsIndividually() throws Exception {
        String map = "Core/05-Maps/Desktop-Map";
        String guide = map + "/guide.pdf", tiles = map + "/india.pmtiles";
        catalog = ModuleCatalog.build(List.of(guide, tiles), List.of(2L, 1L));
        writeSource(guide, new byte[2]);
        writeSource(tiles, new byte[]{1});
        PackImport.Manifest m = manifest(line(guide, new byte[2]), line(tiles, new byte[1]));
        RecordingSink sink = new RecordingSink();
        PackImport.Summary failed = copy(m, new FileSource(source), new RecordingProgress(), sink);
        assertEquals(1, failed.failed);
        assertEquals(0, failed.imported);
        assertTrue(sink.calls.isEmpty());
        assertFalse(Files.exists(pack.resolve("MANIFEST.tsv")));
        assertFalse(Files.exists(pack.resolve(tiles)));
        writeSource(tiles, new byte[1]);
        assertEquals(1, copy(m, new FileSource(source), new RecordingProgress(), sink).imported);
        assertEquals(List.of(Set.of(map)), sink.calls);
    }

    @Test public void missingMetadataCommitBlocksBookCheckpointsAndFurtherCopies() throws Exception {
        String first = GENERAL + "/one.zim", next = GENERAL + "/two.pdf", later = FOOD + "/two.zim";
        catalog = ModuleCatalog.build(List.of(first, next, later), List.of(1L, 1L, 1L));
        byte[] data = {7};
        for (String path : List.of(first, next, later)) writeSource(path, data);
        PackImport.Manifest m = manifest(line(first, data), line(next, data), line(later, data));
        Files.createDirectory(pack.resolve("MANIFEST.tsv.sig")); // Cannot install the signature.
        RecordingSink sink = new RecordingSink();
        PackImport.Summary failed = copy(m, new FileSource(source), new RecordingProgress(), sink);
        assertEquals(2, failed.failed);
        assertEquals(0, failed.imported);
        assertTrue(sink.calls.isEmpty());
        assertArrayEquals(data, Files.readAllBytes(pack.resolve(first)));
        assertFalse(Files.exists(pack.resolve(next)));
        assertFalse(Files.exists(pack.resolve(later)));
    }

    @Test public void destinationErrorLeavesNoPartOrTargetAndKeepsTheSource() throws Exception {
        byte[] data = "book".getBytes(StandardCharsets.UTF_8);
        writeSource(GENERAL + "/one.zim", data);
        // A regular file where the target's parent directory should be makes mkdirs() fail.
        Files.write(pack.resolve("Core"), "not a folder".getBytes(StandardCharsets.UTF_8));
        PackImport.Manifest m = manifest(line(GENERAL + "/one.zim", data));

        PackImport.Summary summary = copy(m, new FileSource(source), new RecordingProgress(), new RecordingSink());

        assertEquals(1, summary.failed);
        assertEquals(0, summary.imported);
        assertNoPartFiles();
        assertFalse(Files.exists(pack.resolve(GENERAL + "/one.zim")));
        assertArrayEquals(data, Files.readAllBytes(source.resolve(GENERAL + "/one.zim")));
        assertEquals("not a folder", new String(Files.readAllBytes(pack.resolve("Core")), StandardCharsets.UTF_8));
    }

    @Test public void damagedTargetIsReplacedOnlyAfterTheNewCopyVerifies() throws Exception {
        byte[] good = "good contents".getBytes(StandardCharsets.UTF_8);
        byte[] damaged = "bad! contents".getBytes(StandardCharsets.UTF_8);
        byte[] wrong = "XXXX contents".getBytes(StandardCharsets.UTF_8);
        assertEquals(good.length, damaged.length);
        assertEquals(good.length, wrong.length);
        writeSource(GENERAL + "/one.zim", good);
        writeTarget(GENERAL + "/one.zim", damaged);

        // A copy that does not verify leaves the damaged target untouched.
        PackImport.Manifest bad = manifest(line(GENERAL + "/one.zim", wrong));
        PackImport.Summary failed = copy(bad, new FileSource(source), new RecordingProgress(), new RecordingSink());
        assertEquals(1, failed.failed);
        assertArrayEquals(damaged, Files.readAllBytes(pack.resolve(GENERAL + "/one.zim")));
        assertNoPartFiles();

        // Once the new copy verifies, the damaged target is replaced.
        PackImport.Manifest m = manifest(line(GENERAL + "/one.zim", good));
        PackImport.Summary ok = copy(m, new FileSource(source), new RecordingProgress(), new RecordingSink());
        assertEquals(1, ok.imported);
        assertArrayEquals(good, Files.readAllBytes(pack.resolve(GENERAL + "/one.zim")));
        assertNoPartFiles();
    }

    @Test public void failedOrCancelledImportDoesNotWriteManifestFiles() throws Exception {
        byte[] actual = "hello".getBytes(StandardCharsets.UTF_8);
        byte[] expected = "HELLO".getBytes(StandardCharsets.UTF_8);
        writeSource(GENERAL + "/one.zim", actual);
        PackImport.Summary failed = copy(manifest(line(GENERAL + "/one.zim", expected)),
                new FileSource(source), new RecordingProgress(), new RecordingSink());
        assertEquals(1, failed.failed);
        assertEquals(0, failed.imported);
        assertFalse(Files.exists(pack.resolve("MANIFEST.tsv")));
        assertFalse(Files.exists(pack.resolve("MANIFEST.tsv.sig")));
        assertNoPartFiles();

        byte[] large = new byte[(1 << 20) + 100];
        for (int i = 0; i < large.length; i++) large[i] = (byte) (i * 19);
        writeSource(GENERAL + "/one.zim", large);
        RecordingProgress progress = new RecordingProgress();
        progress.cancelAfterFileCalls = 1;
        PackImport.Summary cancelled = copy(manifest(line(GENERAL + "/one.zim", large)),
                new FileSource(source), progress, new RecordingSink());
        assertTrue(cancelled.cancelled);
        assertFalse(Files.exists(pack.resolve("MANIFEST.tsv")));
        assertFalse(Files.exists(pack.resolve("MANIFEST.tsv.sig")));
        assertNoPartFiles();
    }

    @Test public void importedPackCanBeServedImmediatelyByPackServer() throws Exception {
        byte[] one = "general knowledge via usb then wifi".getBytes(StandardCharsets.UTF_8);
        writeSource(GENERAL + "/one.zim", one);
        PackImport.Manifest m = manifest(line(GENERAL + "/one.zim", one));
        PackImport.Summary first = copy(m, new FileSource(source), new RecordingProgress(), new RecordingSink());
        assertEquals(1, first.imported);

        Map<String, File> sharedFiles = new LinkedHashMap<>();
        sharedFiles.put(GENERAL + "/one.zim", pack.resolve(GENERAL + "/one.zim").toFile());
        PackServer server = new PackServer(0, sharedFiles,
                Files.readAllBytes(pack.resolve("MANIFEST.tsv")),
                Files.readAllBytes(pack.resolve("MANIFEST.tsv.sig")), "PAIR42");
        try {
            HttpPackSource http = new HttpPackSource("http://127.0.0.1:" + server.port() + "/s/" + server.token() + "/");
            byte[] remoteManifest;
            try (InputStream in = http.open("MANIFEST.tsv")) {
                remoteManifest = in.readAllBytes();
            }
            String remoteSig;
            try (InputStream in = http.open("MANIFEST.tsv.sig")) {
                remoteSig = new String(in.readAllBytes(), StandardCharsets.US_ASCII);
            }
            Path phoneC = Files.createDirectories(root.resolve("phone-c"));
            PackImport.Manifest mC = PackImport.parse(remoteManifest, remoteSig);
            List<PackImport.SubjectPlan> plansC = PackImport.plan(mC, catalog, phoneC.toFile(), http, Set.of());
            PackImport.Summary second = PackImport.copy(mC, plansC, http, phoneC.toFile(),
                    new RecordingProgress(), new RecordingSink());

            assertEquals(1, second.imported);
            assertEquals(0, second.failed);
            assertArrayEquals(one, Files.readAllBytes(phoneC.resolve(GENERAL + "/one.zim")));
            assertArrayEquals(m.bytes, Files.readAllBytes(phoneC.resolve("MANIFEST.tsv")));
            assertArrayEquals(m.signature.getBytes(StandardCharsets.US_ASCII),
                    Files.readAllBytes(phoneC.resolve("MANIFEST.tsv.sig")));
        } finally {
            server.close();
        }
    }

    private PackImport.Summary copy(PackImport.Manifest m, PackImport.Source src,
            PackImport.Progress progress, PackImport.Sink sink) throws Exception {
        List<PackImport.SubjectPlan> plans = PackImport.plan(m, catalog, pack.toFile(), src, Set.of());
        return PackImport.copy(m, plans, src, pack.toFile(), progress, sink);
    }

    private static PackImport.Manifest manifest(String... lines) throws IOException {
        StringBuilder text = new StringBuilder();
        for (String line : lines) text.append(line).append('\n');
        return PackImport.parse(text.toString().getBytes(StandardCharsets.UTF_8), "sig");
    }

    private static String line(String rel, byte[] content) throws Exception {
        return rel + "\t" + content.length + "\t" + sha256(content);
    }

    private static String sha256(byte[] content) throws Exception {
        return PackImport.hex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private void writeSource(String rel, byte[] bytes) throws IOException {
        write(source.resolve(rel), bytes);
    }

    private void writeTarget(String rel, byte[] bytes) throws IOException {
        write(pack.resolve(rel), bytes);
    }

    private static void write(Path file, byte[] bytes) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
    }

    private void assertNoPartFiles() throws IOException {
        try (Stream<Path> walk = Files.walk(pack)) {
            assertEquals(List.of(), walk.map(p -> p.getFileName().toString())
                    .filter(name -> name.endsWith(".part")).collect(Collectors.toList()));
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) Files.deleteIfExists(p);
        }
    }

    /** Records progress and can flip the cancel flag after the Nth file callback. */
    private static final class RecordingProgress implements PackImport.Progress {
        final List<String> subjects = new ArrayList<>();
        final List<String> files = new ArrayList<>();
        int cancelAfterFileCalls = -1;
        boolean cancelled;

        @Override public void subject(String id, PackImport.Status status) {
            subjects.add(id + ":" + status);
        }

        @Override public void file(String id, String rel, long done, long total) {
            files.add(rel + "@" + done + "/" + total);
            if (cancelAfterFileCalls >= 0 && files.size() >= cancelAfterFileCalls) cancelled = true;
        }

        @Override public boolean cancelled() {
            return cancelled;
        }
    }

    /** Records every markImported call. */
    private static final class RecordingSink implements PackImport.Sink {
        final List<Set<String>> calls = new ArrayList<>();

        @Override public void markImported(Set<String> ids) {
            calls.add(new HashSet<>(ids));
        }
    }

    /** A plain-folder Source: what the SAF wrapper implements on Android. */
    static class FileSource implements PackImport.Source {
        private final Path root;

        FileSource(Path root) { this.root = root; }

        @Override public InputStream open(String rel) throws IOException { return Files.newInputStream(resolve(rel)); }

        @Override public long size(String rel) throws IOException { return Files.size(resolve(rel)); }

        @Override public boolean exists(String rel) throws IOException { return Files.isRegularFile(resolve(rel)); }

        private Path resolve(String rel) throws IOException {
            Path p = root.resolve(rel).normalize();
            if (!p.startsWith(root)) throw new IOException("path escapes the source: " + rel);
            return p;
        }
    }
}
