package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReaderSourceTest {
    private static final String BOOK = "Core/03-Food/Guide.zim";
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private File book(File pack) throws IOException {
        File file = new File(pack, BOOK);
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), new byte[]{1, 2});
        return file;
    }

    private ReaderSource resolve(File pack, String saved, File launch) throws IOException {
        return ReaderSource.resolve(pack, saved, launch.getPath(), false,
                id -> BOOK.equals(id) ? SubjectFiles.readable(pack, id, 2L) : null);
    }

    @Test public void moveResolvesTheSavedIdEvenWhenTheOldFileStillExists() throws IOException {
        File phone = temp.newFolder("phone", "pack"), card = temp.newFolder("card", "pack");
        File old = book(phone), moved = book(card);
        ReaderSource first = resolve(phone, null, old);
        assertEquals(BOOK, first.id);
        assertTrue(first.sameFile(resolve(phone, first.id, old)));
        ReaderSource next = resolve(card, first.id, old);
        assertEquals(moved, next.file);
        assertFalse(first.sameFile(next));
        Files.delete(moved.toPath());
        assertNull(resolve(card, first.id, old));
        assertNull(ReaderSource.resolve(card, first.id, old.getPath(), true, ignored -> old));
    }

    @Test public void samePathReplacementAndTruncationInvalidateARetainedHandle() throws IOException {
        File pack = temp.newFolder("pack"), file = book(pack);
        ReaderSource first = resolve(pack, null, file);
        File replacement = temp.newFile("replacement");
        Files.write(replacement.toPath(), new byte[]{3, 4});
        Files.setLastModifiedTime(replacement.toPath(), Files.getLastModifiedTime(file.toPath()));
        Files.move(replacement.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        assertFalse(first.stillCurrent(pack, id -> SubjectFiles.readable(pack, id, 2L)));
        Files.write(file.toPath(), new byte[]{5});
        assertNull(resolve(pack, first.id, file));
    }

    @Test public void attachmentKeepsItsPageKeyButRequiresTheMovedArchiveAndOriginalBytes() throws IOException {
        File phone = temp.newFolder("phone"), card = temp.newFolder("card");
        File old = book(phone), moved = book(card);
        AttachmentCache cache = new AttachmentCache(temp.getRoot());
        String entry = "Files/1 report.pdf";
        File pdf = cache.file(BOOK, entry);
        byte[] data = {4, 5, 6};
        byte[] digest = cache.prepare(pdf, old, data.length, () -> new ByteArrayInputStream(data));
        ReaderSource parent = ReaderSource.resolve(card, BOOK, null, false, id -> moved);
        assertEquals(pdf, cache.file(parent.id, entry));
        assertFalse(AttachmentCache.acquire(pdf, parent.file, digest));
        cache.prepare(pdf, parent.file, data.length, () -> new ByteArrayInputStream(data));
        assertTrue(AttachmentCache.acquire(pdf, parent.file, digest));
        AttachmentCache.release(pdf);
    }

    @Test public void debugAllowsStandaloneFixturesButNeverBypassesRevokedCatalogueAccess() throws IOException {
        File pack = temp.newFolder("pack"), file = book(pack), fixture = temp.newFile("fixture.pdf");
        assertNull(ReaderSource.resolve(pack, null, null, true, id -> null));
        assertNull(ReaderSource.resolve(pack, null, fixture.getPath(), false, id -> null));
        assertNotNull(ReaderSource.resolve(pack, null, fixture.getPath(), true, id -> null));
        assertNull(ReaderSource.resolve(pack, null, file.getPath(), true, id -> null));
        assertNull(ReaderSource.resolve(pack, BOOK, fixture.getPath(), true, id -> null));
    }
}
