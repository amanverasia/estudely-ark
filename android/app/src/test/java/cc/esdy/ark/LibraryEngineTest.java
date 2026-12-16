package cc.esdy.ark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

/** Pure helpers in LibraryEngine that do not need an Android Context or a live torrent session. */
public class LibraryEngineTest {
    @Test public void selectionKeySortsIdsAndHandlesEmptySelection() {
        assertEquals("a,b,c", LibraryEngine.selectionKey(new HashSet<>(Set.of("c", "a", "b"))));
        assertEquals("", LibraryEngine.selectionKey(new HashSet<>()));
        assertEquals("core/01,extras/ifixit", LibraryEngine.selectionKey(
                new HashSet<>(Set.of("extras/ifixit", "core/01"))));
    }

    @Test public void sha256MatchesKnownVectors() throws Exception {
        File empty = File.createTempFile("ark-empty", ".bin");
        File abc = File.createTempFile("ark-abc", ".bin");
        try {
            try (FileOutputStream out = new FileOutputStream(abc)) {
                out.write("abc".getBytes(StandardCharsets.US_ASCII));
            }
            assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", LibraryEngine.sha256(empty));
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", LibraryEngine.sha256(abc));
        } finally {
            empty.delete();
            abc.delete();
        }
    }

    @Test public void readAllReadsEveryByte() throws Exception {
        byte[] data = new byte[]{0, 1, 2, (byte) 0xff, 4};
        assertArrayEquals(data, LibraryEngine.readAll(new java.io.ByteArrayInputStream(data)));
    }

    @Test public void mergeFileProgressIsMonotonicAndClamped() {
        assertEquals(600L, LibraryEngine.mergeFileProgress(600L, 200L, 1000L));
        assertEquals(750L, LibraryEngine.mergeFileProgress(600L, 750L, 1000L));
        assertEquals(1000L, LibraryEngine.mergeFileProgress(600L, 1500L, 1000L));
        assertEquals(0L, LibraryEngine.mergeFileProgress(-50L, -10L, 1000L));
    }

    @Test public void sumModuleAndWantedProgressIgnoresNullsAndInactiveModules() {
        List<String> catPaths = Arrays.asList(
                "Core/01-General-Knowledge/a.zim",
                "Core/02-Health-and-Sanitation/b.pdf",
                "Core/02-Health-and-Sanitation/c.pdf"
        );
        List<Long> catSizes = Arrays.asList(1000L, 400L, 600L);
        ModuleCatalog catalog = ModuleCatalog.build(catPaths, catSizes);

        List<String> rels = Arrays.asList(
                "MANIFEST.tsv",
                null,
                "Core/01-General-Knowledge/a.zim",
                "Core/02-Health-and-Sanitation/b.pdf",
                "Core/02-Health-and-Sanitation/c.pdf"
        );
        long[] sizes = {200L, 512L, 1000L, 400L, 600L};
        long[] prog = {200L, 512L, 9999L, 300L, -5L};

        long[] modDone = LibraryEngine.sumModuleProgress(catalog.modules, rels, sizes, prog);
        assertArrayEquals(new long[]{1000L, 300L}, modDone);

        long[] wanted = LibraryEngine.sumWantedProgress(
                catalog, new HashSet<>(Set.of("Core/02-Health-and-Sanitation")), rels, sizes, prog);
        assertArrayEquals(new long[]{300L, 1000L}, wanted); // excludes shared metadata and saved subjects
    }

    @Test public void individualSelectionMatchesSignedEntryAndProgressWithoutItsSiblings() throws Exception {
        String folder = "Core/02-Health-and-Sanitation";
        String a = folder + "/Guide/A.pdf", b = folder + "/Other/A.pdf", c = folder + "/library.zim";
        String tile = "Core/05-Maps/Desktop-Map/india.pmtiles";
        ModuleCatalog catalog = ModuleCatalog.build(List.of(a, b, c, tile), List.of(80L, 60L, 40L, 1000L));
        assertNull(catalog.find(tile));
        assertFalse(LibraryEngine.wanted(catalog, tile, Set.of(tile)));
        assertFalse(LibraryEngine.wanted(catalog, folder + "/invented.pdf", Set.of(folder + "/invented.pdf")));
        assertTrue(catalog.coversBook(Set.of(folder), b));
        assertFalse(catalog.coversBook(Set.of(a), b));
        List<String> paths = Arrays.asList(null, "MANIFEST.tsv", "MANIFEST.tsv.sig", a, b, c, tile);
        long[] sizes = {20, 10, 3, 80, 60, 40, 1000}, done = {20, 10, 3, 80, 15, 5, 10};
        assertArrayEquals(new long[]{85, 120},
                LibraryEngine.sumWantedProgress(catalog, Set.of(a, c), paths, sizes, done));
        assertArrayEquals(new long[]{100, 180},
                LibraryEngine.sumWantedProgress(catalog, Set.of(a, folder), paths, sizes, done));
        assertArrayEquals(new long[]{100, 80, 5}, LibraryEngine.sumModuleProgress(
                List.of(catalog.find(folder), catalog.find(a), catalog.find(c)), paths, sizes, done));
        String hash = "f".repeat(64);
        PackImport.Manifest manifest = PackImport.parse((a + "\t80\t" + hash + "\n" + b + "\t60\t" + hash
                + "\n" + c + "\t40\t" + hash).getBytes(StandardCharsets.UTF_8), "sig");
        assertEquals(List.of(manifest.entries.get(a)), manifest.filesFor(catalog.find(a)));
        assertEquals(3, manifest.filesFor(catalog.find(folder)).size());
    }
}
