package cc.esdy.ark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class AttachmentCacheTest {
    private static final String BOOK = "Core/Guide.zim", ENTRY = "Files/first aid.pdf";
    private static final byte[] PDF = "%PDF-1.7\nfirst".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OTHER = "%PDF-1.7\nother".getBytes(StandardCharsets.UTF_8);
    private static final long ONE = PDF.length + 32; // includes validation record
    private static final AttachmentCache.Source NO_READ = () -> { throw new AssertionError("Reopened ZIM data"); };
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private AttachmentCache cache;
    private File archive, file;

    @Before public void setup() throws IOException {
        archive = temp.newFile("guide.zim");
        cache = new AttachmentCache(temp.getRoot(), 2 * ONE);
        file = cache.file(BOOK, ENTRY);
    }

    private byte[] copy(File target, byte[] bytes) throws IOException {
        return cache.prepare(target, archive, bytes.length, () -> new ByteArrayInputStream(bytes));
    }

    @Test public void repeatedOpensReuseTheExactEntryAndRunHousekeepingEvenOnHits() throws IOException {
        assertEquals(Bookmark.cacheName(BOOK, ENTRY), file.getName());
        assertNotEquals(file, cache.file("Core/Other.zim", ENTRY));
        assertNotEquals(file, cache.file(BOOK, "Files/first_aid.pdf"));
        byte[] digest = copy(file, PDF);
        File dir = file.getParentFile();
        File stale = new File(dir, "legacy.pdf"), unrelated = new File(dir, "notes.txt");
        File partial = File.createTempFile("zim-pdf-", ".tmp", dir);
        File orphan = new File(dir, "missing.pdf.sha256");
        assertTrue(orphan.createNewFile());
        assertTrue(unrelated.createNewFile());
        assertTrue(stale.createNewFile());
        assertTrue(stale.setLastModified(1));
        assertArrayEquals(digest, cache.prepare(file, archive, PDF.length, NO_READ));
        assertFalse(stale.exists());
        assertFalse(partial.exists());
        assertFalse(orphan.exists());
        assertTrue(unrelated.isFile());
    }

    @Test public void sameLengthDamageAndChangedSourceCannotBeReusedOrPassedToAnOldIntent() throws IOException {
        byte[] first = copy(file, PDF);
        FileTime modified = Files.getLastModifiedTime(file.toPath());
        Files.write(file.toPath(), OTHER);
        Files.setLastModifiedTime(file.toPath(), modified);
        copy(file, PDF);
        assertArrayEquals(PDF, Files.readAllBytes(file.toPath()));
        Files.write(archive.toPath(), new byte[]{1});
        assertFalse(AttachmentCache.acquire(file, archive, first));
        byte[] next = copy(file, OTHER);
        assertArrayEquals(OTHER, Files.readAllBytes(file.toPath()));
        assertFalse(AttachmentCache.acquire(file, archive, first));
        assertTrue(AttachmentCache.acquire(file, archive, next));
        AttachmentCache.release(file);
    }

    @Test public void archiveReplacementDuringExtractionLeavesNoPublishedFile() {
        assertThrows(IOException.class, () -> cache.prepare(file, archive, PDF.length, () -> {
            Files.write(archive.toPath(), new byte[]{1});
            return new ByteArrayInputStream(PDF);
        }));
        assertEquals(0, file.getParentFile().list().length);
    }

    @Test public void pressureEvictsLeastRecentlyUsedAndAgeCleanupWaitsForTheLastReader() throws IOException {
        File second = cache.file(BOOK, "two.pdf"), third = cache.file(BOOK, "three.pdf");
        byte[] digest = copy(file, PDF);
        copy(second, PDF);
        assertTrue(new File(second.getPath() + ".sha256").setLastModified(System.currentTimeMillis() - 60_000));
        copy(third, PDF);
        assertFalse(second.exists());
        assertTrue(file.isFile());
        assertTrue(AttachmentCache.acquire(file, archive, digest));
        assertTrue(AttachmentCache.acquire(file, archive, digest));
        try {
            assertTrue(new File(file.getPath() + ".sha256").setLastModified(1));
            copy(second, PDF);
            assertTrue(file.isFile());
            assertFalse(third.exists());
        } finally {
            AttachmentCache.release(file);
        }
        try {
            cache.clean();
            assertTrue(file.isFile());
        } finally {
            AttachmentCache.release(file);
        }
        cache.clean();
        assertFalse(file.exists());
        assertTrue(second.isFile());
    }

    @Test public void activeCopyCanBeReusedAtCapacityButCannotBeEvictedOrReplaced() throws IOException {
        cache = new AttachmentCache(temp.getRoot(), ONE);
        byte[] digest = copy(file, PDF);
        assertTrue(AttachmentCache.acquire(file, archive, digest));
        try {
            assertArrayEquals(digest, cache.prepare(file, archive, PDF.length, NO_READ));
            File second = cache.file(BOOK, "two.pdf");
            assertThrows(IOException.class, () -> cache.prepare(second, archive, PDF.length, NO_READ));
            Files.write(archive.toPath(), new byte[]{1});
            assertThrows(IOException.class, () -> cache.prepare(file, archive, PDF.length, NO_READ));
            assertArrayEquals(PDF, Files.readAllBytes(file.toPath()));
        } finally {
            AttachmentCache.release(file);
        }
        copy(file, OTHER);
        assertArrayEquals(OTHER, Files.readAllBytes(file.toPath()));
    }

    @Test public void rejectsImpossibleOrIncorrectSizesWithoutPublishingOrLeavingPartials() {
        assertThrows(IOException.class, () -> cache.prepare(file, archive, Long.MAX_VALUE, NO_READ));
        for (int wrong : new int[]{PDF.length - 1, PDF.length + 1}) {
            assertThrows(IOException.class, () -> cache.prepare(file, archive, wrong, () -> new ByteArrayInputStream(PDF)));
            assertEquals(0, file.getParentFile().list().length);
        }
    }
}
