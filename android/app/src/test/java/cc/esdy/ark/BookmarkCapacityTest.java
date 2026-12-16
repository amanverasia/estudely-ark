package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.junit.Test;

public class BookmarkCapacityTest {
    private static String add(PortableData data, int page) {
        Bookmark mark = Bookmark.of("Core/Guide.pdf", "", page, "Guide", "");
        data.marks.put(mark.key(), mark.value(10));
        return mark.key();
    }

    @Test public void projectedEditsMatchTheWriterIncludingRepeatedKeysAndMultibyteText() throws IOException {
        PortableData data = new PortableData();
        data.settings.put("theme", "dark");
        data.pages.put("Core/Guide.pdf", 4);
        data.study.put("goal", "10");
        int other = PortableFile.checkSize(data);
        String id = add(data, 1), second = add(data, 2);
        data.notes.put(id, "one");
        data.highlights.put(id, Set.of(Highlight.of(5, "पानी").encoded()));
        data.lists.put("Old", Set.of(id, second));
        Map<String, Object> saved = data.bookmarkValues();
        BookmarkBudget before = new BookmarkBudget(saved);
        assertEquals(PortableFile.encode(data).length, other + before.bytes);

        Map<String, Object> edits = new HashMap<>();
        edits.put("note:" + id, "दो\n💧");
        edits.put("highlights:" + id, null);
        edits.put("list:Old", null);
        edits.put("list:कल", Set.of(second));
        BookmarkBudget after = before.after(saved, edits);
        data.notes.put(id, "दो\n💧");
        data.highlights.clear();
        data.lists.clear();
        data.lists.put("कल", Set.of(second));
        assertEquals(PortableFile.encode(data).length, other + after.bytes);
        assertEquals(1, after.members);
        assertEquals(0, after.highlights);
        assertEquals("one", saved.get("note:" + id));
        assertFalse(PortableData.validText("bad\ud800", Bookmarks.MAX_NOTE, true));
        assertFalse(Bookmarks.validName("bad\udc00"));
    }

    @Test public void independentLimitsApplyToTheFinalUnionAndAllowIncrementalCleanup() throws IOException {
        PortableData data = new PortableData();
        for (int i = 0; i < 5000; i++) add(data, i);
        Set<String> ids = new HashSet<>(data.marks.keySet());
        for (int i = 0; i < 512; i++) data.lists.put("List " + i, i < 10 ? ids : Set.of());
        Map<String, Object> saved = data.bookmarkValues();
        BookmarkBudget before = new BookmarkBudget(saved);
        assertEquals(Bookmarks.Change.SAVED, before.check(new BookmarkBudget(), 76));
        assertEquals(50000, before.members);
        assertEquals(PortableFile.checkSize(data), before.bytes + 76);
        PortableData extra = new PortableData();
        String id = add(extra, 5000);
        assertEquals(Bookmarks.Change.MARKS_FULL, before.after(saved, extra.bookmarkValues()).check(before, 76));
        assertThrows(IOException.class, () -> PortableData.merge(data, extra));
        assertFalse(data.marks.containsKey(id));
        BookmarkBudget full = before.after(saved, Map.of("list:extra", Set.of()));
        assertEquals(Bookmarks.Change.LISTS_FULL, full.check(before, 76));
        assertEquals(Bookmarks.Change.MEMBERS_FULL, before.after(saved,
                Map.of("list:List 10", Set.of(ids.iterator().next()))).check(before, 76));
        BookmarkBudget shrinking = full.after(saved, Map.of("list:List 0", Set.of()));
        assertEquals(Bookmarks.Change.SAVED, shrinking.check(full, 76));
        assertEquals(513, shrinking.lists);
        assertEquals(45000, shrinking.members);
    }

    @Test public void aggregateHighlightLimitIsSeparateFromMembershipAndPerPlaceLimits() throws IOException {
        PortableData data = new PortableData();
        Set<String> hits = new HashSet<>();
        for (int i = 0; i < 50; i++) hits.add(Highlight.of(i, "a").encoded());
        for (int i = 0; i < 1000; i++) data.highlights.put(add(data, i), hits);
        String id = add(data, 1000);
        data.lists.put("Next", Set.of(id));
        Map<String, Object> saved = data.bookmarkValues();
        BookmarkBudget before = new BookmarkBudget(saved);
        assertEquals(PortableFile.checkSize(data), before.bytes + 76);
        PortableData incoming = new PortableData();
        incoming.highlights.put(add(incoming, 1000), Set.of(Highlight.of(1, "b").encoded()));
        assertEquals(Bookmarks.Change.HIGHLIGHTS_FULL,
                before.after(saved, incoming.bookmarkValues()).check(before, 76));
        assertThrows(IOException.class, () -> PortableData.merge(data, incoming));
        assertFalse(data.highlights.containsKey(id));
    }

    @Test public void exactEightMiBAllowsLastByteAndRejectsMultibyteGrowthAndMerge() throws IOException {
        PortableData data = new PortableData();
        data.settings.put("theme", "dark");
        int other = PortableFile.checkSize(data);
        String page = add(data, 0);
        data.notes.put(page, "a");
        Bookmark longEntry = Bookmark.of("Core/Book.zim", "क".repeat(5000), -1, "Page", "Book");
        String id = longEntry.key();
        data.marks.put(id, longEntry.value(10));
        // Repeated long IDs exercise wire bytes independently of the small number of bookmarks.
        int space = PortableFile.MAX_BYTES - PortableFile.checkSize(data);
        int perList = 8 + 5 + 4 + id.length();
        int count = space / perList, padding = space % perList;
        for (int i = 0; i < count; i++) {
            int extra = Math.min(55, padding);
            data.lists.put("L" + (1000 + i) + "x".repeat(extra), Set.of(id));
            padding -= extra;
        }
        assertEquals(0, padding);
        assertEquals(PortableFile.MAX_BYTES, PortableFile.encode(data).length);
        Map<String, Object> saved = data.bookmarkValues();
        BookmarkBudget before = new BookmarkBudget(saved);
        assertEquals(Bookmarks.Change.SAVED, before.check(new BookmarkBudget(), other));
        BookmarkBudget after = before.after(saved, Map.of("note:" + page, "क"));
        assertEquals(2, after.bytes - before.bytes);
        assertEquals(Bookmarks.Change.BYTES_FULL, after.check(before, other));
        PortableData extra = new PortableData();
        extra.lists.put("More", Set.of());
        assertThrows(IOException.class, () -> PortableData.merge(data, extra));
        data.notes.put(page, "क");
        checkParts(data);
    }

    @Test public void splitKeepsEveryListAndMemberIncludingAnOversizedSingleList() throws IOException {
        PortableData data = new PortableData();
        for (int i = 0; i < 5001; i++) add(data, i);
        String first = add(data, 0);
        data.notes.put(first, "keep me");
        data.highlights.put(first, Set.of(Highlight.of(0, "keep").encoded()));
        data.lists.put("All", new HashSet<>(data.marks.keySet()));
        for (int i = 0; i < 512; i++) data.lists.put("Empty " + i, Set.of());
        data.study.put("goal", "4");
        data.pages.put("Core/Guide.pdf", 8);
        checkParts(data);
    }

    private static void checkParts(PortableData data) throws IOException {
        PortableFile.TooLarge full = assertThrows(PortableFile.TooLarge.class, () -> PortableFile.encode(data));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PortableParts.write(full.snapshot, out);
        PortableData recovered = new PortableData();
        int count = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                assertTrue(entry.getName().endsWith(".arkbackup"));
                PortableData part = PortableFile.read(zip);
                if (++count == 1) {
                    assertEquals(data.pages, part.pages);
                    assertEquals(data.study, part.study);
                    assertEquals(data.settings, part.settings);
                }
                recovered.marks.putAll(part.marks);
                recovered.notes.putAll(part.notes);
                recovered.highlights.putAll(part.highlights);
                part.lists.forEach((name, members) ->
                        recovered.lists.computeIfAbsent(name, key -> new HashSet<>()).addAll(members));
            }
        }
        assertTrue(count >= 2);
        assertEquals(data.bookmarkValues(), recovered.bookmarkValues());
    }

    @Test public void orphanedDataCannotBeReportedAsASuccessfulExport() {
        assertThrows(IOException.class, () -> PortableData.capture(new File("pack"), new File("cache"),
                Map.of("note:missing", "keep me"), Map.of(), Map.of(), Map.of()));
    }
}
