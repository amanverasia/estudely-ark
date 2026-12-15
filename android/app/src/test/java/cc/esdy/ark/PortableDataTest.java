package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

public class PortableDataTest {
    private static final String ZIM = "Core/Health/First aid.zim";
    private static final String PDF = "Core/Health/Guide.pdf";
    private static final String ENTRY = "A/पानी?print=1";
    private static final Bookmark ARTICLE = Bookmark.of(ZIM, ENTRY, Bookmark.ARTICLE, "पानी", "First aid");
    private static final Bookmark PAGE = Bookmark.of(PDF, "", 17, "Guide", "");

    private static PortableData read(byte[] bytes) throws IOException {
        return PortableFile.read(new ByteArrayInputStream(bytes));
    }

    @Test public void movingToADifferentPhoneAndCardKeepsStableIdentitiesAndOnlyPersonalData() throws Exception {
        File oldPack = new File("/old-phone/Ark-v1"), oldCache = new File("/old-phone/cache");
        File newPack = new File("/card/Ark-v1"), newCache = new File("/new-phone/cache");
        String attachment = Bookmark.cacheName(ZIM, "ch 1/report.pdf");
        Bookmark attached = Bookmark.of(ZIM, "ch 1/report.pdf", 4, "Report", "First aid");
        String highlight = Highlight.of(32, "जल\n💧").encoded();
        Map<String, Object> marks = Map.of(ARTICLE.key(), ARTICLE.value(4), attached.key(), attached.value(8),
                "note:" + ARTICLE.key(), "Check\nthis\tlater", "highlights:" + ARTICLE.key(), Set.of(highlight),
                "list:कल", Set.of(ARTICLE.key(), attached.key()), "list:Empty", Set.of());
        Map<String, Object> settings = new HashMap<>();
        settings.put("theme", "dark");
        settings.put("textZoom", 125);
        settings.put("libraryResults", 40);
        settings.put("reading.history", ReadingHistory.encode(List.of(
                new ReadingHistory.Entry(9, new File(oldPack, ZIM).getPath(), "First aid", ENTRY, "पानी"),
                new ReadingHistory.Entry(8, "/outside/other.zim", "Other", "outside", "Test"))));
        settings.put("storagePath", "/old-phone");
        settings.put("importTree", "content://device/private");
        settings.put("sharing", true);
        settings.put("mobileData", true);
        settings.put("verified", Set.of(PDF));
        settings.put("resumeFor", "other-subject");
        settings.put("token", "private-value");
        settings.put("location", "private-location");
        Map<String, Integer> positions = Map.of(new File(oldPack, PDF).getPath(), 42,
                "/old-phone/cache/zim-pdf/" + attachment, 6, "/outside/debug.pdf", 18);
        String retired = "Extras/Science/Notes.zim";
        StudyCard card = StudyCard.create(Bookmark.of(retired, "A/Plant", -1, "Plant", "Notes"),
                "Q", "रंग").review(LocalDate.of(2026, 12, 4), true);
        Map<String, String> study = Map.of(card.id, card.value(), "goal", "10");
        byte[] backup = PortableFile.encode(PortableData.capture(oldPack, oldCache, marks, settings, positions, study));
        String raw = new String(backup, StandardCharsets.ISO_8859_1);
        for (String excluded : List.of("/old-phone", "/outside", "content://", "private-value",
                "private-location", "other-subject", "mobileData", "sharing", "verified", "storagePath"))
            assertFalse(raw.contains(excluded));

        PortableData data = read(backup);
        assertEquals(Set.of(ZIM, PDF, retired), data.referencedBooks());
        assertEquals(marks, data.bookmarkValues());
        assertEquals(study, data.study);
        assertEquals(1, StudyDeck.read(data.study).cards.get(card.id).reviews);
        Map<String, Object> restored = data.libraryValues(newPack);
        assertEquals(Set.of("theme", "textZoom", "libraryResults", "reading.history"), restored.keySet());
        assertEquals(125, restored.get("textZoom"));
        List<ReadingHistory.Entry> history = ReadingHistory.decode((String) restored.get("reading.history"));
        assertEquals(1, history.size());
        assertEquals(new File(newPack, ZIM).getPath(), history.get(0).archivePath);
        assertEquals(ENTRY, history.get(0).entryPath);
        assertEquals(Map.of("Ark-v1/" + PDF, 42, "/new-phone/cache/zim-pdf/" + attachment, 6),
                PdfPositions.read(data.pdfValues(newPack, newCache), newPack.getName()));
    }

    @Test public void mergeIsIdempotentCombinesReferencesAndKeepsLocalEdits() throws IOException {
        PortableData local = new PortableData(), backup = new PortableData();
        String id = ARTICLE.key(), first = Highlight.of(0, "one").encoded(), second = Highlight.of(5, "two").encoded();
        local.marks.put(id, ARTICLE.value(5));
        local.notes.put(id, "local");
        local.lists.put("Read", Set.of(id));
        local.highlights.put(id, Set.of(first));
        local.settings.put("theme", "dark");
        local.pages.put(PDF, 2);
        local.history.add(new ReadingHistory.Entry(10, ZIM, "Health", "A/One", "One"));
        local.study.put("goal", "8");
        backup.marks.put(id, ARTICLE.value(20));
        backup.marks.put(PAGE.key(), PAGE.value(9));
        backup.notes.put(id, "other");
        backup.notes.put(PAGE.key(), "extra");
        backup.lists.put("READ", Set.of(PAGE.key()));
        backup.highlights.put(id, Set.of(first, second));
        backup.settings.put("theme", "light");
        backup.settings.put("textZoom", "150");
        backup.pages.put(PDF, 11);
        backup.history.add(new ReadingHistory.Entry(20, ZIM, "Health", "A/Two", "Two"));
        backup.study.put("goal", "12");

        PortableData merged = PortableData.merge(local, backup);
        assertEquals(Map.of("Read", Set.of(id, PAGE.key())), merged.lists);
        assertEquals(Set.of(first, second), merged.highlights.get(id));
        assertEquals(Map.of(id, "local", PAGE.key(), "extra"), merged.notes);
        assertEquals(ARTICLE.value(5), merged.marks.get(id));
        assertEquals(Map.of("theme", "dark", "textZoom", "150"), merged.settings);
        assertEquals(Map.of(PDF, 2), merged.pages);
        assertEquals(1, merged.history.size());
        assertEquals("A/Two", merged.history.get(0).entryPath);
        assertEquals("8", merged.study.get("goal"));
        assertEquals(merged.bookmarkValues(), PortableData.merge(merged, backup).bookmarkValues());
        assertEquals(Set.of(id), local.lists.get("Read"));
        assertEquals("other", backup.notes.get(id)); // Replace still has the original snapshot.
    }

    @Test public void invalidReferencesHighlightsSettingsAndStudyRecordsCannotEnterAFile() {
        PortableData bad = new PortableData();
        bad.lists.put("read", Set.of(ARTICLE.key()));
        assertThrows(IOException.class, bad::validate);
        bad.marks.put(ARTICLE.key(), ARTICLE.value(1));
        bad.highlights.put(ARTICLE.key(), Set.of("-1:invalid"));
        assertThrows(IOException.class, bad::validate);
        bad.highlights.clear();
        bad.notes.put(ARTICLE.key(), "x".repeat(Bookmarks.MAX_NOTE + 1));
        assertThrows(IOException.class, bad::validate);
        bad.notes.clear();
        for (String key : List.of("mobileData", "sharing", "storagePath", "importTree", "dht", "textZoom")) {
            bad.settings.put(key, "1");
            assertThrows(IOException.class, bad::validate);
            bad.settings.clear();
        }
        bad.study.put("goal", "-1");
        assertThrows(IOException.class, bad::validate);
        bad.study.clear();
        bad.pages.put("attachment/../other.pdf", 1);
        assertThrows(IOException.class, bad::validate);
    }

    @Test public void tooManyHighlightsBlocksMergeWithoutTruncatingEitherCopy() throws IOException {
        PortableData local = new PortableData(), incoming = new PortableData();
        local.marks.put(ARTICLE.key(), ARTICLE.value(1));
        incoming.marks.putAll(local.marks);
        Set<String> hits = new HashSet<>();
        for (int i = 0; i < Highlight.MAX_PER_PLACE; i++) hits.add(Highlight.of(i, "x").encoded());
        local.highlights.put(ARTICLE.key(), hits);
        incoming.highlights.put(ARTICLE.key(), Set.of(Highlight.of(99, "new").encoded()));
        assertThrows(IOException.class, () -> PortableData.merge(local, incoming));
        assertEquals(Highlight.MAX_PER_PLACE, hits.size());
        assertEquals(incoming.highlights, read(PortableFile.encode(incoming)).highlights);
    }

    @Test public void automaticHistoryAndPdfLimitsDoNotAffectExplicitBookmarks() throws IOException {
        PortableData local = new PortableData(), incoming = new PortableData();
        for (int i = 0; i < ReadingHistory.MAX; i++)
            local.history.add(new ReadingHistory.Entry(100 - i, "Core/Health/" + i + ".zim", "", "A/page", "Page"));
        for (int i = 0; i < PdfPositions.MAX; i++) local.pages.put("Core/Health/" + i + ".pdf", 2);
        incoming.history.add(new ReadingHistory.Entry(150, ZIM, "Health", "A/Water", "Water"));
        incoming.pages.put(PDF, 4);
        incoming.marks.put(PAGE.key(), PAGE.value(180));
        PortableData merged = PortableData.merge(local, incoming);
        PortableFile.checkSize(merged);
        assertEquals(ReadingHistory.MAX, merged.history.size());
        assertEquals(ZIM, merged.history.get(0).archivePath);
        assertEquals(local.pages, merged.pages);
        assertTrue(merged.marks.containsKey(PAGE.key()));
        assertEquals(Integer.valueOf(4), incoming.pages.get(PDF));
    }

    @Test public void emptyReplaceResetsOnlyPortableLibraryFields() throws IOException {
        Map<String, Object> library = new HashMap<>(Map.of("theme", "dark", "textZoom", 150,
                ReadingHistory.KEY, "old", "mobileData", false, "sharing", false, "selected", Set.of("Core/Health")));
        PortableData empty = read(PortableFile.encode(new PortableData()));
        library.keySet().removeAll(PortableData.libraryFields(library).keySet());
        library.putAll(empty.libraryValues(new File("/card/Ark-v1")));
        assertEquals(Map.of("mobileData", false, "sharing", false, "selected", Set.of("Core/Health")), library);
    }

    /** Recompute the trailer so malformed inputs exercise the schema checks as well as the checksum. */
    private static byte[] checked(byte[] bytes) throws Exception {
        int payload = bytes.length - 32;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(bytes, 0, payload);
        System.arraycopy(digest.digest(), 0, bytes, payload, 32);
        return bytes;
    }

    private static byte[] replace(byte[] original, String before, String after) throws Exception {
        byte[] bytes = original.clone();
        int at = new String(bytes, StandardCharsets.ISO_8859_1).indexOf(before);
        assertTrue(at >= 0);
        assertEquals(before.length(), after.length());
        System.arraycopy(after.getBytes(StandardCharsets.ISO_8859_1), 0, bytes, at, after.length());
        return checked(bytes);
    }

    @Test public void rejectsCorruptionUnknownVersionsDuplicateListsAndMalformedCheckedInput() throws Exception {
        PortableData sample = new PortableData();
        sample.pages.put("Core/ok/guide.pdf", 3);
        sample.lists.put("Today", Set.of());
        sample.lists.put("Later", Set.of());
        sample.settings.put("theme", "dark");
        byte[] good = PortableFile.encode(sample);
        assertThrows(IOException.class, () -> read(Arrays.copyOf(good, good.length - 1)));
        byte[] corrupt = good.clone();
        corrupt[corrupt.length - 1] ^= 1;
        assertThrows(IOException.class, () -> read(corrupt));
        assertThrows(IOException.class, () -> read(checked(ByteBuffer.wrap(good.clone()).putInt(8, 9).array())));
        assertThrows(IOException.class, () -> read(checked(ByteBuffer.wrap(good.clone()).putInt(12, Integer.MAX_VALUE).array())));
        assertThrows(IOException.class, () -> read(checked(Arrays.copyOf(good, good.length + 1))));
        assertThrows(IOException.class, () -> read(replace(good, "Today", "LATER")));
        assertThrows(IOException.class, () -> read(replace(good, "Today", "Tod\u00ffy")));
        assertThrows(IOException.class, () -> read(replace(good, "Core/ok/", "Core/../")));
        assertThrows(IOException.class, () -> read(replace(good, "theme", "share")));
        assertThrows(IOException.class, () -> read(replace(good, "dark", "nope")));
    }

    @Test public void stopsAfterFirstExcessByteEvenWhenProviderDoesNotReportALength() {
        int[] read = {0};
        InputStream endless = new InputStream() {
            @Override public int read() { read[0]++; return 0; }
            @Override public int read(byte[] b, int off, int len) { read[0] += len; return len; }
        };
        assertThrows(IOException.class, () -> PortableFile.read(endless));
        assertEquals(PortableFile.MAX_BYTES + 1, read[0]);
    }

    @Test public void failedCommitRollsBackTheChangedInMemoryViewAndEarlierWrites() {
        List<String> state = new ArrayList<>(List.of("old marks", "old pages", "old history"));
        PortableStore.Change marks = undo -> state.set(0, undo ? "old marks" : "new marks");
        PortableStore.Change pages = undo -> {
            state.set(1, undo ? "old pages" : "new pages");
            if (!undo) throw new IOException("No space");
        };
        PortableStore.Change history = undo -> { throw new AssertionError("Later stores must not run"); };
        assertThrows(IOException.class, () -> PortableStore.commit(marks, pages, history));
        assertEquals(List.of("old marks", "old pages", "old history"), state);
        PortableStore.Change broken = undo -> { throw new IOException("Unavailable even during rollback"); };
        assertThrows(PortableStore.RollbackFailed.class, () -> PortableStore.commit(marks, broken));
        assertEquals("old marks", state.get(0));
    }
}
