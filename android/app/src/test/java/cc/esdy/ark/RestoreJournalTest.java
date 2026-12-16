package cc.esdy.ark;

import static cc.esdy.ark.RestoreJournal.Area.LIBRARY;
import static cc.esdy.ark.RestoreJournal.Area.MARKS;
import static cc.esdy.ark.RestoreJournal.Area.PDF;
import static cc.esdy.ark.RestoreJournal.Area.STUDY;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import cc.esdy.ark.RestoreJournal.Area;

import java.io.File;
import java.io.IOException;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class RestoreJournalTest {
    @Rule public final TemporaryFolder tmp = new TemporaryFolder();
    private static final File PACK = new File("/phone/Ark"), CACHE = new File("/phone/cache");
    private static final String BOOK = "Core/Health/Guide.pdf";
    private static final Bookmark PAGE = Bookmark.of(BOOK, "", 3, "Guide", "");

    /** The process disappears without running any catch/rollback code. Only disk survives. */
    private static final class Killed extends Error {}

    private static final class Phone implements RestoreJournal.Preferences {
        final Map<Area, Map<String, Object>> disk = new EnumMap<>(Area.class);
        final Map<Area, Map<String, Object>> memory = new EnumMap<>(Area.class);
        int writes, killBefore, killAfter;
        Set<Integer> failures = Set.of();
        Runnable afterStaging;

        Phone(Map<Area, Map<String, ?>> initial) {
            initial.forEach((area, values) -> disk.put(area, new HashMap<>(values)));
            restart();
        }

        void restart() {
            disk.forEach((area, values) -> memory.put(area, new HashMap<>(values)));
            writes = killBefore = killAfter = 0;
            failures = Set.of();
            afterStaging = null;
        }

        @Override public Map<String, ?> read(Area area) { return new HashMap<>(memory.get(area)); }

        @Override public boolean write(Area area, Set<String> remove, Map<String, ?> put) {
            if (++writes == killBefore) throw new Killed();
            Map<String, Object> live = memory.get(area);
            live.keySet().removeAll(remove);
            live.putAll(put);
            if (failures.contains(writes)) return false; // Android changes memory even on disk failure.
            disk.put(area, new HashMap<>(live));
            if (writes == 4 && afterStaging != null) afterStaging.run();
            if (writes == killAfter) throw new Killed();
            return true;
        }

        void edit(Area area, String key, Object value) {
            memory.get(area).put(key, value);
            disk.put(area, new HashMap<>(memory.get(area)));
        }
    }

    private static PortableData data(boolean local) throws IOException {
        PortableData data = new PortableData();
        data.marks.put(PAGE.key(), PAGE.value(local ? 1 : 2));
        data.notes.put(PAGE.key(), local ? "local" : "backup");
        data.lists.put(local ? "Today" : "Later", Set.of(PAGE.key()));
        data.settings.put("theme", local ? "dark" : "light");
        if (!local) data.settings.put("textZoom", "125");
        data.pages.put(BOOK, local ? 7 : 12);
        data.study.put("goal", local ? "5" : "10");
        StudyCard card = StudyCard.create(PAGE, local ? "Q1" : "Q2", "A");
        data.study.put(card.id, card.value());
        data.validate();
        return data;
    }

    private static Map<Area, Map<String, ?>> values(PortableData data) throws IOException {
        return PortableStore.values(data, PACK, CACHE);
    }

    @Test public void replaceAndMergeHaveOneDecisionAtEveryWriteBoundary() throws Exception {
        PortableData local = data(true), backup = data(false);
        Map<Area, Map<String, ?>> old = values(local);
        for (boolean replace : new boolean[]{true, false}) {
            Map<Area, Map<String, ?>> target = values(replace ? backup : PortableData.merge(local, backup));
            assertEquals(replace ? "10" : "5", target.get(STUDY).get("goal"));
            assertEquals(replace ? 2 : 3, target.get(STUDY).size());
            assertEquals(replace ? "backup" : "local", target.get(MARKS).get(Bookmarks.NOTE + PAGE.key()));
            assertNotEquals(old.get(PDF).get(PortableStore.PDF_REVISION), target.get(PDF).get(PortableStore.PDF_REVISION));
            // Stop after creating the marker, each of four store writes, the rename, and
            // each of four cleanup writes (including immediately before deleting the marker).
            for (int boundary = 0; boundary <= 9; boundary++) {
                File dir = tmp.newFolder();
                Phone phone = new Phone(old);
                RestoreJournal journal = new RestoreJournal(dir, phone);
                phone.edit(LIBRARY, "selected", Set.of("Health"));
                Map<Area, Map<String, ?>> before = journal.snapshot();
                phone.edit(LIBRARY, "pausedByUser", true);
                if (boundary == 0) phone.killBefore = 1;
                else if (boundary == 5) phone.killBefore = 5;
                else phone.killAfter = boundary < 5 ? boundary : boundary - 1;
                assertThrows(Killed.class, () -> journal.restore(before, target));
                phone.restart();
                phone.edit(LIBRARY, "selected", Set.of("Maps"));
                RestoreJournal startup = new RestoreJournal(dir, phone);
                startup.recover();
                assertEquals("boundary " + boundary, boundary < 5 ? old : target, startup.snapshot());
                assertEquals(Set.of("Maps"), phone.read(LIBRARY).get("selected"));
                assertEquals(true, phone.read(LIBRARY).get("pausedByUser"));
                assertEquals(0, dir.list().length);
                phone.edit(MARKS, "note:new", "later");
                phone.restart();
                new RestoreJournal(dir, phone).recover();
                assertEquals("later", phone.read(MARKS).get("note:new"));
                assertEquals(0, phone.writes);
            }
        }
    }

    @Test public void interruptedUndoRestoresRawPreferencesThatCannotBeExported() throws Exception {
        Map<Area, Map<String, ?>> empty = values(new PortableData());
        for (int step = 1; step <= 4; step++) {
            File dir = tmp.newFolder();
            Phone phone = new Phone(values(data(true)));
            phone.edit(MARKS, "orphan", "x".repeat(100_000));
            phone.edit(MARKS, "legacy", Set.of("one", "two"));
            phone.edit(PDF, "/legacy/place/page.pdf", 45);
            phone.edit(STUDY, "invalid", 17L);
            phone.edit(LIBRARY, ReadingHistory.KEY, "unparseable");
            RestoreJournal journal = new RestoreJournal(dir, phone);
            Map<Area, Map<String, ?>> original = journal.snapshot();
            phone.killAfter = 4;
            assertThrows(Killed.class, () -> journal.restore(original, empty));
            phone.restart();
            phone.killAfter = step;
            assertThrows(Killed.class, () -> new RestoreJournal(dir, phone).recover());
            phone.restart();
            new RestoreJournal(dir, phone).recover();
            assertEquals(original, phone.disk);
            assertEquals(0, dir.list().length);
        }
    }

    @Test public void failedRollbackReconcilesMemoryAndDoesNotUndoNewEditsOnRetry() throws Exception {
        File dir = tmp.newFolder();
        Map<Area, Map<String, ?>> old = values(data(true)), next = values(data(false));
        Phone phone = new Phone(old);
        RestoreJournal journal = new RestoreJournal(dir, phone);
        // Study fails; rolling back both library and PDF then fails on disk as well.
        phone.failures = Set.of(4, 6, 7);
        assertThrows(PortableStore.RollbackFailed.class, () -> journal.restore(old, next));
        assertEquals(old, phone.memory);
        assertNotEquals(old, phone.disk);
        assertThrows(IOException.class, () -> journal.restore(old, next));
        phone.edit(PDF, "recent", "24\tArk/" + BOOK);
        phone.restart();
        phone.failures = Set.of(1); // Still full on the first restart.
        new RestoreJournal(dir, phone).recover();
        assertEquals(old.get(LIBRARY), phone.read(LIBRARY));
        assertEquals(1, dir.list().length);
        phone.restart();
        new RestoreJournal(dir, phone).recover();
        assertEquals("24\tArk/" + BOOK, phone.read(PDF).get("recent"));
        assertEquals(old.get(LIBRARY), phone.disk.get(LIBRARY));
        assertEquals(0, dir.list().length);
    }

    @Test public void deathDuringAnyRollbackWriteLeavesAnUndoableGeneration() throws Exception {
        Map<Area, Map<String, ?>> old = values(data(true)), next = values(data(false));
        for (int step = 5; step <= 8; step++) {
            File dir = tmp.newFolder();
            Phone phone = new Phone(old);
            phone.failures = Set.of(4);
            phone.killAfter = step;
            assertThrows(Killed.class, () -> new RestoreJournal(dir, phone).restore(old, next));
            phone.restart();
            new RestoreJournal(dir, phone).recover();
            assertEquals(old, phone.disk);
            assertEquals(0, dir.list().length);
        }
    }

    @Test public void failedPostCommitCleanupNeverRevertsTheNewGeneration() throws Exception {
        File dir = tmp.newFolder();
        Phone phone = new Phone(values(new PortableData()));
        RestoreJournal journal = new RestoreJournal(dir, phone);
        Map<Area, Map<String, ?>> next = values(data(false));
        phone.failures = Set.of(5, 8);
        journal.restore(journal.snapshot(), next);
        assertEquals(next, phone.memory);
        assertEquals(1, dir.list().length);
        phone.edit(STUDY, "goal", "20");
        phone.restart();
        new RestoreJournal(dir, phone).recover();
        assertEquals("20", phone.read(STUDY).get("goal"));
        assertEquals(next.get(MARKS), phone.read(MARKS));
        assertEquals(0, dir.list().length);
    }

    @Test public void staleRawStudyOrPdfRevisionStopsBeforeTheFirstWrite() throws Exception {
        for (Area area : new Area[]{STUDY, PDF}) {
            File dir = tmp.newFolder();
            Phone phone = new Phone(values(new PortableData()));
            RestoreJournal journal = new RestoreJournal(dir, phone);
            phone.edit(STUDY, "damaged", 1L);
            Map<Area, Map<String, ?>> before = journal.snapshot();
            if (area == STUDY) phone.edit(STUDY, "damaged", 2L);
            else phone.edit(PDF, PortableStore.PDF_REVISION, "newer");
            assertThrows(PortableStore.Changed.class, () -> journal.restore(before, values(data(false))));
            assertEquals(0, phone.writes);
            assertEquals(0, dir.list().length);
        }
    }

    @Test public void failedDecisionRenameUndoesAllFourFilesAndPreservesLiveDownloads() throws Exception {
        File dir = tmp.newFolder();
        Map<Area, Map<String, ?>> original = values(data(true));
        Phone phone = new Phone(original);
        RestoreJournal journal = new RestoreJournal(dir, phone);
        phone.afterStaging = () -> {
            phone.edit(LIBRARY, "pausedModules", Set.of("Health"));
            assertTrue(new File(dir, "restore.committed").mkdir()); // A file cannot replace a directory.
        };
        assertThrows(IOException.class, () -> journal.restore(original, values(new PortableData())));
        assertEquals(8, phone.writes);
        assertEquals(original, journal.snapshot());
        assertEquals(Set.of("Health"), phone.disk.get(LIBRARY).get("pausedModules"));
    }

    @Test public void journalCreationFailureAndPendingDecisionsBlockAnotherRestore() throws Exception {
        Map<Area, Map<String, ?>> original = values(data(true)), next = values(new PortableData());
        Phone phone = new Phone(original);
        RestoreJournal inaccessible = new RestoreJournal(tmp.newFile(), phone);
        assertThrows(IOException.class, () -> inaccessible.restore(original, next));
        assertEquals(0, phone.writes);
        File dir = tmp.newFolder();
        RestoreJournal journal = new RestoreJournal(dir, phone);
        phone.killAfter = 2;
        assertThrows(Killed.class, () -> journal.restore(original, next));
        phone.restart();
        assertThrows(IOException.class, () -> journal.restore(journal.snapshot(), next));
        assertEquals(0, phone.writes);
        journal.recover();
        assertEquals(original, phone.disk);
        journal.restore(original, next);
        assertEquals(next, phone.disk);
        assertTrue(phone.read(MARKS).isEmpty());
        assertFalse(phone.read(PDF).containsKey(PdfPositions.RECENT));
        assertTrue(phone.read(PDF).containsKey(PortableStore.PDF_REVISION));
    }
}
