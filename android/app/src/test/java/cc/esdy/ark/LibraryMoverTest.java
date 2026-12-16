package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class LibraryMoverTest {
    @Rule public final TemporaryFolder tmp = new TemporaryFolder();

    private LibraryMover.Journal journal;
    private File unmounted;

    @Before public void setUp() throws Exception {
        journal = new LibraryMover.Journal(new File(tmp.newFolder("state"), "move.journal"),
                root -> !root.equals(unmounted) && root.isDirectory());
    }

    @Test public void successfulNestedMove() throws Exception {
        File from = tmp.newFolder("phone", "pack");
        File to = target("card");
        write(new File(from, "MANIFEST.tsv"), "manifest\n");
        write(new File(from, "nested/deep/book.zim"), "book contents");
        assertTrue(new File(from, "empty/child").mkdirs());
        AtomicBoolean committed = new AtomicBoolean();
        LibraryMover.Commit commit = () -> committed.set(true);

        assertEquals(LibraryMover.Result.FINISHED,
                LibraryMover.move(from, to, journal, spaceFor(from), false, progress(false), commit));

        assertTrue(committed.get());
        assertFalse(from.exists());
        assertEquals("manifest\n", read(new File(to, "MANIFEST.tsv")));
        assertEquals("book contents", read(new File(to, "nested/deep/book.zim")));
        assertTrue(new File(to, "empty/child").isDirectory());
        assertJournalCleared();
    }

    @Test public void insufficientSpaceLeavesSourceUntouched() throws Exception {
        File from = pack("phone", "source");
        File to = target("card");
        long justTooLittle = LibraryMover.treeSize(from) + LibraryMover.MARGIN_BYTES - 1;
        AtomicBoolean committed = new AtomicBoolean();

        assertThrows(IOException.class, () -> LibraryMover.move(
                from, to, journal, justTooLittle, false, progress(false), () -> committed.set(true)));

        assertEquals("source", read(new File(from, "book.txt")));
        assertFalse(to.exists());
        assertFalse(committed.get());
        assertNull(journal.read());
    }

    @Test public void cancellationLeavesSourceAndCleansStaging() throws Exception {
        File from = pack("phone", "source");
        File to = target("card");

        assertThrows(InterruptedException.class, () -> LibraryMover.move(
                from, to, journal, spaceFor(from), false, progress(true), () -> { }));

        assertEquals("source", read(new File(from, "book.txt")));
        assertFalse(to.exists());
        assertFalse(staging(to).exists());
        assertJournalCleared();
    }

    @Test public void newMoveNeverClearsAnUnrelatedStagingFolder() throws Exception {
        File from = pack("phone", "source");
        File to = target("card");
        File existing = new File(staging(to), "book.txt");
        write(existing, "unrelated");
        assertThrows(IOException.class, () -> LibraryMover.move(
                from, to, journal, spaceFor(from), false, progress(false), () -> { }));
        assertEquals("unrelated", read(existing));
        assertEquals("source", read(new File(from, "book.txt")));
        assertJournalCleared();
    }

    @Test public void preCommitRecoveryRemovesPartialStagingCopy() throws Exception {
        File from = pack("phone", "source");
        File to = target("card");
        write(new File(staging(to), "book.txt"), "sou");
        journal.write(LibraryMover.Phase.COPY, from, to);

        assertEquals(LibraryMover.Result.UNDONE, LibraryMover.recover(journal, from));

        assertEquals("source", read(new File(from, "book.txt")));
        assertFalse(staging(to).exists());
        assertFalse(to.exists());
        assertJournalCleared();
    }

    @Test public void cardRemovedAtCommitDefersDeleteUntilOriginalReturns() throws Exception {
        File from = pack("card", "original");
        File to = target("phone");
        File away = new File(tmp.getRoot(), "away");
        LibraryMover.Result moved = LibraryMover.move(from, to, journal, spaceFor(from), false, progress(false), () -> {
            unmounted = from.getParentFile();
            Files.move(from.toPath(), away.toPath()); // The mount point is still a writable directory.
        });
        assertEquals(LibraryMover.Result.DEFERRED, moved);
        assertEquals("DELETE", journal.read()[0]);
        assertNotNull(journal.readHashes());
        assertFalse(journal.bothMounted());
        assertEquals(LibraryMover.Result.DEFERRED, LibraryMover.recover(journal, to));
        assertEquals("original", read(new File(to, "book.txt")));

        File another = target("another");
        assertThrows(IOException.class, () -> LibraryMover.move(
                to, another, journal, spaceFor(to), false, progress(false), () -> { }));
        assertEquals("DELETE", journal.read()[0]);

        // Same storage path, file name and length, different contents.
        unmounted = null;
        write(new File(from, "book.txt"), "stranger");
        assertEquals(LibraryMover.Result.DEFERRED, LibraryMover.recover(journal, to));
        assertEquals("stranger", read(new File(from, "book.txt")));
        assertNotNull(journal.readHashes());
        Files.move(from.toPath(), new File(tmp.getRoot(), "replacement").toPath());
        Files.move(away.toPath(), from.toPath());
        assertTrue(journal.bothMounted());
        assertEquals(LibraryMover.Result.FINISHED, LibraryMover.recover(journal, to));
        assertFalse(from.exists());
        assertEquals("original", read(new File(to, "book.txt")));
        assertJournalCleared();
    }

    @Test public void failedCopyKeepsStagingIntentAcrossCardRemoval() throws Exception {
        File from = pack("phone", "source");
        File to = target("card");
        LibraryMover.Progress abort = new LibraryMover.Progress() {
            @Override public void update(long done, long total) { unmounted = to.getParentFile(); }
            @Override public boolean cancelled() { return unmounted != null; }
        };
        assertThrows(InterruptedException.class, () -> LibraryMover.move(
                from, to, journal, spaceFor(from), false, abort, () -> { throw new AssertionError(); }));
        assertEquals("COPY", journal.read()[0]);
        assertNull(journal.readHashes());
        assertEquals(LibraryMover.Result.DEFERRED, LibraryMover.recover(journal, from));
        File staged = new File(staging(to), "book.txt");
        assertEquals("source", read(staged));
        unmounted = null;
        write(staged, "other");
        assertEquals(LibraryMover.Result.DEFERRED, LibraryMover.recover(journal, from));
        assertEquals("other", read(staged));
        write(staged, "source");
        assertEquals(LibraryMover.Result.UNDONE, LibraryMover.recover(journal, from));
        assertFalse(staging(to).exists());
        assertEquals("source", read(new File(from, "book.txt")));
        assertJournalCleared();
    }

    @Test public void renamedCopyOnDisconnectedCardIsCheckedBeforeRollback() throws Exception {
        File from = pack("phone", "source");
        File to = target("card");
        assertThrows(IOException.class, () -> LibraryMover.move(from, to, journal, spaceFor(from), false,
                progress(false), () -> {
                    unmounted = to.getParentFile();
                    throw new IOException("commit failed");
                }));
        assertEquals(LibraryMover.Result.DEFERRED, LibraryMover.recover(journal, from));
        assertEquals("COPY", journal.read()[0]);
        assertNotNull(journal.readHashes());
        unmounted = null;
        File book = new File(to, "book.txt");
        write(book, "unsafe");
        assertEquals(LibraryMover.Result.DEFERRED, LibraryMover.recover(journal, from));
        assertEquals("unsafe", read(book));
        write(book, "source");
        assertEquals(LibraryMover.Result.UNDONE, LibraryMover.recover(journal, from));
        assertFalse(to.exists());
        assertJournalCleared();
    }

    @Test public void crashAfterSwitchChecksActiveEvenWithOldCardUnavailable() throws Exception {
        File from = pack("card", "complete");
        File to = pack("phone", "complete");
        record(LibraryMover.Phase.COPY, from, to, to);
        unmounted = from.getParentFile();
        assertEquals(LibraryMover.Result.DEFERRED, LibraryMover.recover(journal, to));
        write(new File(to, "book.txt"), "corrupt");
        assertThrows(IOException.class, () -> LibraryMover.recover(journal, to));
        unmounted = null;
        assertThrows(IOException.class, () -> LibraryMover.recover(journal, to));
        assertEquals("complete", read(new File(from, "book.txt")));
        assertNotNull(journal.readHashes());
    }

    @Test public void crashWhileClearingJournalNeverReplaysDeletion() throws Exception {
        File from = pack("card", "unrelated");
        File to = pack("phone", "checked");
        record(LibraryMover.Phase.DELETE, from, to, to);
        Files.move(journal.file.toPath(), new File(journal.file.getPath() + ".clearing").toPath());
        assertFalse(journal.isClear());
        assertEquals(LibraryMover.Result.NONE, LibraryMover.recover(journal, to));
        assertJournalCleared();
        assertEquals("unrelated", read(new File(from, "book.txt")));
        assertEquals("checked", read(new File(to, "book.txt")));
    }

    @Test public void missingFolderOnMountedVolumeFinishesCleanup() throws Exception {
        File from = target("card");
        File to = pack("phone", "complete");
        record(LibraryMover.Phase.DELETE, from, to, to);
        assertEquals(LibraryMover.Result.FINISHED, LibraryMover.recover(journal, to));
        assertJournalCleared();
    }

    @Test public void postCommitCopyRecoveryFinishesMove() throws Exception {
        File from = pack("phone", "complete");
        File to = pack("card", "complete");
        record(LibraryMover.Phase.COPY, from, to, to);

        LibraryMover.recover(journal, to);

        assertFalse(from.exists());
        assertEquals("complete", read(new File(to, "book.txt")));
        assertJournalCleared();
    }

    @Test public void postCommitDeleteRecoveryFinishesMove() throws Exception {
        File from = pack("phone", "complete target");
        File to = pack("card", "complete target");
        File second = new File(to, "second.txt");
        write(second, "already deleted from the source");
        journal.write(LibraryMover.Phase.DELETE, from, to);
        journal.writeHashes(Map.of("book.txt", LibraryMover.hashFile(new File(to, "book.txt")),
                "second.txt", LibraryMover.hashFile(second)));

        LibraryMover.recover(journal, to);

        assertFalse(from.exists());
        assertEquals("complete target", read(new File(to, "book.txt")));
        assertJournalCleared();
    }

    @Test public void unavailableActiveSourceKeepsTargetAndJournal() throws Exception {
        File from = target("removed-card");
        File to = pack("phone", "target");
        record(LibraryMover.Phase.COPY, from, to, to);

        assertEquals(LibraryMover.Result.BLOCKED, LibraryMover.recover(journal, from));

        assertEquals("target", read(new File(to, "book.txt")));
        assertNotNull(journal.read());
    }

    @Test public void unavailableActiveTargetKeepsSourceAndJournal() throws Exception {
        File from = pack("phone", "source");
        File to = pack("removed-card", "source");
        record(LibraryMover.Phase.DELETE, from, to, from);
        unmounted = to.getParentFile(); // Stale entries can still be visible while Android unmounts.

        assertEquals(LibraryMover.Result.BLOCKED, LibraryMover.recover(journal, to));

        assertEquals("source", read(new File(from, "book.txt")));
        assertNotNull(journal.read());
    }

    @Test public void emptyHashesCannotAuthorizeDeletionInEitherDirection() throws Exception {
        File from = pack("phone", "source");
        File to = pack("card", "target");
        journal.write(LibraryMover.Phase.COPY, from, to);
        journal.writeHashes(Map.of());

        for (File active : new File[]{from, to}) {
            assertThrows(IOException.class, () -> LibraryMover.recover(journal, active));
            assertEquals("source", read(new File(from, "book.txt")));
            assertEquals("target", read(new File(to, "book.txt")));
            assertNotNull(journal.read());
        }
    }

    @Test public void recoverVerifiedEmptyLibrary() throws Exception {
        File from = tmp.newFolder("phone", "pack");
        File to = tmp.newFolder("card", "pack");
        journal.write(LibraryMover.Phase.DELETE, from, to);
        journal.writeHashes(Map.of());
        LibraryMover.recover(journal, to);
        assertFalse(from.exists());
        assertTrue(to.isDirectory());
        assertNull(journal.read());
    }

    @Test public void incompleteHashListRetainsUnrecordedFiles() throws Exception {
        File from = pack("phone", "target");
        File to = pack("card", "target");
        write(new File(from, "nested/second.txt"), "only copy");
        record(LibraryMover.Phase.DELETE, from, to, to);
        assertThrows(IOException.class, () -> LibraryMover.recover(journal, to));
        assertEquals("only copy", read(new File(from, "nested/second.txt")));
        assertNotNull(journal.read());
    }

    @Test public void truncatedActiveTargetRetainsSource() throws Exception {
        File from = pack("phone", "complete source");
        File to = pack("card", "complete source");
        record(LibraryMover.Phase.DELETE, from, to, from);
        write(new File(to, "book.txt"), "");

        assertThrows(IOException.class, () -> LibraryMover.recover(journal, to));

        assertEquals("complete source", read(new File(from, "book.txt")));
        assertEquals("", read(new File(to, "book.txt")));
        assertNotNull(journal.read());
    }

    @Test public void inconsistentDeleteWithActiveSourceDeletesNothing() throws Exception {
        File from = pack("phone", "source");
        File to = pack("card", "target");
        record(LibraryMover.Phase.DELETE, from, to, to);

        assertThrows(IOException.class, () -> LibraryMover.recover(journal, from));

        assertEquals("source", read(new File(from, "book.txt")));
        assertEquals("target", read(new File(to, "book.txt")));
        assertNotNull(journal.read());
    }

    @Test public void unrelatedCurrentDeletesNothing() throws Exception {
        File from = pack("phone", "source");
        File to = pack("card", "target");
        File unrelated = tmp.newFolder("other", "pack");
        record(LibraryMover.Phase.COPY, from, to, to);

        assertThrows(IOException.class, () -> LibraryMover.recover(journal, unrelated));

        assertEquals("source", read(new File(from, "book.txt")));
        assertEquals("target", read(new File(to, "book.txt")));
        assertNotNull(journal.read());
    }

    @Test public void malformedJournalDeletesNothing() throws Exception {
        File from = pack("phone", "source");
        File to = pack("card", "target");
        write(journal.file, "not a move journal");

        assertEquals(LibraryMover.Result.BLOCKED, LibraryMover.recover(journal, from));

        assertEquals("source", read(new File(from, "book.txt")));
        assertEquals("target", read(new File(to, "book.txt")));
    }

    @Test public void commitFailureThenRecoveryRollsBackRenamedTarget() throws Exception {
        File from = pack("phone", "source");
        File to = target("card");
        LibraryMover.Commit failingCommit = () -> { throw new IOException("commit failed"); };

        assertThrows(IOException.class, () -> LibraryMover.move(
                from, to, journal, spaceFor(from), false, progress(false), failingCommit));
        assertTrue(to.isDirectory());
        assertEquals("source", read(new File(from, "book.txt")));

        LibraryMover.recover(journal, from);

        assertEquals("source", read(new File(from, "book.txt")));
        assertFalse(to.exists());
        assertJournalCleared();
    }

    @Test public void recoveryRejectsSymlinkAndPreservesSentinelWhereSupported() throws Exception {
        File outside = tmp.newFolder("outside");
        File sentinel = new File(outside, "keep.txt");
        write(sentinel, "keep");
        File from = pack("card", "complete");
        File to = pack("phone", "complete");
        record(LibraryMover.Phase.DELETE, from, to, to);
        File link = new File(from, "linked-directory");
        try {
            Files.createSymbolicLink(link.toPath(), outside.toPath());
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            Assume.assumeNoException("symbolic links are unavailable", e);
        }

        assertThrows(IOException.class, () -> LibraryMover.recover(journal, to));

        assertEquals("complete", read(new File(from, "book.txt")));
        assertEquals("keep", read(sentinel));
        assertNotNull(journal.read());
        Files.delete(link.toPath());
    }

    private static LibraryMover.Progress progress(boolean cancelled) {
        return new LibraryMover.Progress() {
            @Override public void update(long doneBytes, long totalBytes) { }
            @Override public boolean cancelled() { return cancelled; }
        };
    }

    private File pack(String parent, String contents) throws IOException {
        File dir = tmp.newFolder(parent, "pack");
        write(new File(dir, "book.txt"), contents);
        return dir;
    }

    private File target(String parent) throws IOException {
        return new File(tmp.newFolder(parent), "pack");
    }

    private static File staging(File to) {
        return new File(to.getParentFile(), to.getName() + ".moving");
    }

    private static long spaceFor(File from) throws IOException {
        return LibraryMover.treeSize(from) + LibraryMover.MARGIN_BYTES;
    }

    private void record(LibraryMover.Phase phase, File from, File to, File hashBasis) throws IOException {
        journal.write(phase, from, to);
        journal.writeHashes(Map.of("book.txt", LibraryMover.hashFile(new File(hashBasis, "book.txt"))));
    }

    private void assertJournalCleared() {
        assertFalse(journal.file.exists());
        assertFalse(new File(journal.file.getPath() + ".hashes").exists());
    }

    private static void write(File file, String text) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory()) assertTrue(parent.mkdirs());
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
