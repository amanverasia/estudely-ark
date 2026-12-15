package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Planning an import against a real ModuleCatalog and a plain-folder Source (docs/IMPORT-FROM-STORAGE.md §4). */
public class PackImportPlanTest {
    private static final String HASH = "ab".repeat(32);
    private static final String GENERAL = "Core/01-General-Knowledge";
    private static final String FOOD = "Core/03-Food-and-Growing";

    private Path root, source, pack;
    private ModuleCatalog catalog;
    private PackImport.Source src;

    @Before public void setUp() throws Exception {
        root = Files.createTempDirectory("ark-import-plan");
        source = Files.createDirectories(root.resolve("source"));
        pack = Files.createDirectories(root.resolve("pack"));
        catalog = ModuleCatalog.build(
                List.of(GENERAL + "/a.zim", GENERAL + "/b.zim", FOOD + "/c.zim"),
                List.of(10L, 20L, 30L));
        src = new FileSource(source);
    }

    @After public void tearDown() throws Exception {
        deleteTree(root);
    }

    @Test public void groupsEntriesBySubjectAndReportsNew() throws Exception {
        writeSource(GENERAL + "/a.zim", 10);
        writeSource(GENERAL + "/b.zim", 20);
        writeSource(FOOD + "/c.zim", 30);

        List<PackImport.SubjectPlan> plans = plan(manifest(10, 20, 30), Set.of());

        assertEquals(List.of(GENERAL, FOOD), ids(plans));
        PackImport.SubjectPlan general = find(plans, GENERAL);
        assertEquals(PackImport.Status.NEW, general.status);
        assertEquals(2, general.files.size());
        assertEquals(30L, general.sourceBytes);
        assertEquals(30L, general.missingBytes);
        assertEquals(0, general.presentFiles);
        assertEquals(PackImport.Status.NEW, find(plans, FOOD).status);
    }

    @Test public void signedPackGroupsEveryReadableFileWithoutAndroidMapOrDesktopTools() throws Exception {
        PackImport.Manifest signed = PackImport.readAndVerify(
                name -> getClass().getResourceAsStream("/" + name), SshSig.releaseKey());
        List<String> paths = List.copyOf(signed.entries.keySet());
        ModuleCatalog actual = ModuleCatalog.build(paths,
                paths.stream().map(path -> signed.entries.get(path).bytes).collect(Collectors.toList()));
        assertEquals(9, actual.modules.size());
        for (ModuleCatalog.Module m : actual.modules) {
            List<String> expected = paths.stream().filter(m::contains).collect(Collectors.toList());
            assertEquals(expected, signed.filesFor(m).stream().map(e -> e.path).collect(Collectors.toList()));
            assertEquals(m.bytes, signed.filesFor(m).stream().mapToLong(e -> e.bytes).sum());
        }
        ModuleCatalog.Module map = actual.find("Core/05-Maps/Desktop-Map");
        assertEquals(2_642_565_472L, map.bytes);
        assertEquals(432, signed.filesFor(actual.find("Core/02-Health-and-Sanitation")).stream()
                .filter(e -> e.path.contains("/Hesperian/")).count());
    }

    @Test public void someFilesOnThePhoneIsPartial() throws Exception {
        writeSource(GENERAL + "/a.zim", 10);
        writeSource(GENERAL + "/b.zim", 20);
        writeSource(FOOD + "/c.zim", 30);
        writeTarget(GENERAL + "/a.zim", 10);

        PackImport.SubjectPlan general = find(plan(manifest(10, 20, 30), Set.of()), GENERAL);

        assertEquals(PackImport.Status.PARTIAL, general.status);
        assertEquals(1, general.presentFiles);
        assertEquals(20L, general.missingBytes);
    }

    @Test public void everyFileOnThePhoneIsPresentOrAlreadySaved() throws Exception {
        writeSource(GENERAL + "/a.zim", 10);
        writeSource(GENERAL + "/b.zim", 20);
        writeSource(FOOD + "/c.zim", 30);
        writeTarget(GENERAL + "/a.zim", 10);
        writeTarget(GENERAL + "/b.zim", 20);

        PackImport.Manifest m = manifest(10, 20, 30);

        assertEquals(PackImport.Status.PRESENT, find(plan(m, Set.of()), GENERAL).status);
        assertEquals(PackImport.Status.ALREADY_SAVED, find(plan(m, Set.of(GENERAL)), GENERAL).status);
    }

    @Test public void aShortOrMissingSourceFileMakesTheSubjectMissingOnSource() throws Exception {
        writeSource(GENERAL + "/a.zim", 10);
        writeSource(GENERAL + "/b.zim", 19); // short
        writeSource(FOOD + "/c.zim", 30);
        writeTarget(GENERAL + "/a.zim", 10);
        writeTarget(GENERAL + "/b.zim", 20);

        assertEquals(PackImport.Status.MISSING_ON_SOURCE,
                find(plan(manifest(10, 20, 30), Set.of(GENERAL)), GENERAL).status);
    }

    @Test public void compatibleTorrentMapIsAccepted() throws Exception {
        PackImport.checkCompatible(manifest(10, 20, 30), torrentFiles()); // no throw
    }

    @Test public void missingTorrentPathIsRejected() throws Exception {
        Map<String, Long> torrent = torrentFiles();
        torrent.remove(GENERAL + "/b.zim");
        assertThrows(IOException.class, () -> PackImport.checkCompatible(manifest(10, 20, 30), torrent));
    }

    @Test public void extraTorrentPathIsRejected() throws Exception {
        Map<String, Long> torrent = torrentFiles();
        torrent.put("Extras/iFixit/d.pdf", 5L);
        assertThrows(IOException.class, () -> PackImport.checkCompatible(manifest(10, 20, 30), torrent));
    }

    @Test public void changedTorrentSizeIsRejected() throws Exception {
        Map<String, Long> torrent = torrentFiles();
        torrent.put(GENERAL + "/b.zim", 21L);
        assertThrows(IOException.class, () -> PackImport.checkCompatible(manifest(10, 20, 30), torrent));
    }

    private Map<String, Long> torrentFiles() {
        Map<String, Long> torrent = new HashMap<>();
        torrent.put(GENERAL + "/a.zim", 10L);
        torrent.put(GENERAL + "/b.zim", 20L);
        torrent.put(FOOD + "/c.zim", 30L);
        torrent.put("MANIFEST.tsv", 100L); // exempt from the reverse check
        torrent.put("MANIFEST.tsv.sig", 50L);
        torrent.put("KEYS/allowed_signers", 40L);
        return torrent;
    }

    private List<PackImport.SubjectPlan> plan(PackImport.Manifest m, Set<String> verified) throws IOException {
        return PackImport.plan(m, catalog, pack.toFile(), src, verified);
    }

    private static PackImport.Manifest manifest(long a, long b, long c) throws IOException {
        String text = GENERAL + "/a.zim\t" + a + "\t" + HASH + "\n"
                + GENERAL + "/b.zim\t" + b + "\t" + HASH + "\n"
                + FOOD + "/c.zim\t" + c + "\t" + HASH + "\n";
        return PackImport.parse(text.getBytes(StandardCharsets.UTF_8), "sig");
    }

    private void writeSource(String rel, int bytes) throws IOException {
        write(source.resolve(rel), bytes);
    }

    private void writeTarget(String rel, int bytes) throws IOException {
        write(pack.resolve(rel), bytes);
    }

    private static void write(Path file, int bytes) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, new byte[bytes]);
    }

    private static List<String> ids(List<PackImport.SubjectPlan> plans) {
        return plans.stream().map(p -> p.module.id).collect(Collectors.toList());
    }

    private static PackImport.SubjectPlan find(List<PackImport.SubjectPlan> plans, String id) {
        return plans.stream().filter(p -> p.module.id.equals(id)).findFirst().orElseThrow();
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) Files.deleteIfExists(p);
        }
    }

    /** A plain-folder Source: what the SAF wrapper implements on Android. */
    static final class FileSource implements PackImport.Source {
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
