package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class BookmarkTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void staleEditAndDeletionCannotReplaceNewerDetailsOrARecreatedBookmark() {
        Bookmark mark = Bookmark.of("Core/Guide.pdf", "", 1, "Guide", "");
        String key = mark.key();
        Map<String, Object> saved = new HashMap<>();
        saved.put(key, mark.value(1));
        saved.put(Bookmarks.NOTE + key, "before");
        saved.put(Bookmarks.HIGHLIGHTS + key, Set.of(Highlight.of(1, "first").encoded()));
        Bookmarks.Draft draft = new Bookmarks.Draft(key, saved);
        assertTrue(draft.canRemove(new Bookmarks.Draft(key, saved)));
        for (String field : List.of(key, Bookmarks.NOTE + key, Bookmarks.HIGHLIGHTS + key)) {
            Map<String, Object> changed = new HashMap<>(saved);
            changed.remove(field);
            Bookmarks.Draft deleted = new Bookmarks.Draft(key, changed);
            assertFalse(draft.canRemove(deleted));
            assertNull(draft.reconcile(deleted, Set.of()));
            changed.put(field, field.equals(key) ? mark.value(2) : field.startsWith(Bookmarks.NOTE)
                    ? "restored" : Set.of(Highlight.of(2, "second").encoded()));
            Bookmarks.Draft restored = new Bookmarks.Draft(key, changed);
            assertFalse(draft.canRemove(restored));
            assertNull(draft.reconcile(restored, Set.of()));
        }
    }

    @Test public void editAppliesOnlyChangedCheckboxesAndKeepsUnseenListChanges() {
        String key = "place";
        Map<String, Object> saved = new HashMap<>(Map.of(key, "1", "list:Read", Set.of(key),
                "list:Study", Set.of("other"), "list:Later", Set.of()));
        Bookmarks.Draft draft = new Bookmarks.Draft(key, saved);
        saved.put("list:Read", Set.of("other"));
        saved.put("list:Later", Set.of(key));
        saved.put("list:Imported", Set.of(key));
        Bookmarks.Draft latest = new Bookmarks.Draft(key, saved);
        assertEquals(Set.of("Study", "Later", "Imported"), draft.reconcile(latest, Set.of("Read", "Study")));
        assertEquals(Set.of("Later", "Imported"), latest.selected);
        assertFalse(draft.canRemove(latest));
        saved.put("list:Renamed", saved.remove("list:Study"));
        Bookmarks.Draft renamed = new Bookmarks.Draft(key, saved);
        assertNull(draft.reconcile(renamed, Set.of("Read", "Study")));
        assertEquals(Set.of("Later", "Imported"), draft.reconcile(renamed, Set.of("Read")));
    }

    @Test public void renamingOrDeletingAListChecksTheExactNameAndOriginalMembersOnly() {
        Set<String> members = new HashSet<>(Set.of("one"));
        Map<String, Object> saved = new HashMap<>(Map.of("list:Read", members));
        Bookmarks.ListDraft list = new Bookmarks.ListDraft("Read", saved);
        saved.put("list:Other", Set.of("two"));
        assertTrue(list.current(saved));
        members.add("two");
        assertFalse(list.current(saved));
        saved.remove("list:Read");
        assertFalse(list.current(saved));
        saved.put("list:READ", Set.of("one"));
        assertFalse(list.current(saved));
    }

    @Test public void differentArticlesAndPagesSurviveTogetherAndCanBeRemovedIndividually() {
        String entry = "A/पानी?format=print%20view&n=1";
        Bookmark first = Bookmark.of("Core/Wiki.zim", entry, Bookmark.ARTICLE, "Water\nsafety", "Wiki");
        Bookmark second = Bookmark.of("Core/Wiki.zim", "A/Milk", Bookmark.ARTICLE, "Milk", "Wiki");
        Bookmark start = Bookmark.of("Core/Guide.pdf", "", 0, "Guide", "");
        Bookmark later = Bookmark.of("Core/Guide.pdf", "", 16, "Guide", "");
        Map<String, String> saved = new HashMap<>();
        saved.put(first.key(), first.value(3));
        saved.put(second.key(), second.value(1));
        saved.put(start.key(), start.value(2));
        saved.put(later.key(), later.value(4));
        List<Bookmark> marks = Bookmark.read(saved);
        assertEquals(4, marks.size());
        assertEquals(16, marks.get(0).page);
        assertEquals(entry, marks.get(1).entry);
        assertEquals("Water safety", marks.get(1).title);
        assertEquals(0, marks.get(2).page);
        assertEquals("Milk", marks.get(3).title);

        saved.remove(Bookmark.of("Core/Wiki.zim", entry, Bookmark.ARTICLE, "New title", "Wiki").key());
        saved.remove(start.key());
        marks = Bookmark.read(saved);
        assertEquals(2, marks.size());
        assertEquals(later.key(), marks.get(0).key());
        assertEquals(second.key(), marks.get(1).key());
    }

    @Test public void attachmentUsesTheArchiveAndExactEntryRatherThanTheCacheFilename() {
        String path = "Health/Medicine.zim", entry = "Reports/a b.pdf";
        Bookmark page = Bookmark.of(path, entry, 2, "Report", "Medicine");
        Bookmark restored = Bookmark.read(Map.of(page.key(), page.value(1))).get(0);
        assertEquals(path, restored.path);
        assertEquals(entry, restored.entry);
        assertEquals(2, restored.page);
        assertNotEquals(page.key(), Bookmark.of("Other.zim", entry, 2, "Report", "Medicine").key());
        assertNotEquals(Bookmark.cacheName(path, entry), Bookmark.cacheName("Other.zim", entry));
        assertNotEquals(Bookmark.cacheName(path, entry), Bookmark.cacheName(path, "Reports/a_b.pdf"));
        assertFalse(Bookmark.cacheName(path, "../x.pdf").contains("/"));
    }

    @Test public void reopensOnlyAnIntactFileAtTheCurrentPackRoot() throws IOException {
        Path old = temp.newFolder("phone").toPath(), card = old.resolveSibling("card");
        Path pdf = Files.createDirectories(old.resolve("Health")).resolve("Guide.pdf");
        Files.write(pdf, new byte[]{1, 2, 3});
        String path = Bookmark.relative(old.toFile(), pdf.toFile());
        assertEquals("Health/Guide.pdf", path);
        Bookmark mark = Bookmark.of(path, "", 5, "Guide", "");
        Files.move(old, card);
        assertNull(SubjectFiles.readable(old.toFile(), mark.path, 3L));
        assertNull(SubjectFiles.readable(card.toFile(), mark.path, null));
        assertNull(SubjectFiles.readable(card.toFile(), mark.path, 2L));
        assertEquals(card.resolve(path).toFile(), SubjectFiles.readable(card.toFile(), mark.path, 3L));
        Path outside = Files.move(card.resolve("Health"), card.resolveSibling("elsewhere"));
        Files.createSymbolicLink(card.resolve("Health"), outside);
        assertNull(SubjectFiles.readable(card.toFile(), mark.path, 3L));
    }

    @Test public void rejectsOutsideFilesWrongKindsAndDamagedRecords() {
        File root = new File("/phone/Ark");
        assertNull(Bookmark.relative(root, new File("/cache/Ark/Guide.pdf")));
        assertNull(Bookmark.relative(root, new File("/phone/Ark-old/Guide.pdf")));
        assertNull(Bookmark.relative(root, new File(root, "../Guide.pdf")));
        assertNull(Bookmark.of("/outside.pdf", "", 1, "Book", ""));
        assertNull(Bookmark.of("Core/../outside.pdf", "", 1, "Book", ""));
        assertNull(Bookmark.of("Core/Guide.pdf", "", -1, "Book", ""));
        assertNull(Bookmark.of("Core/Guide.pdf", "A/Entry", 0, "Book", ""));
        assertNull(Bookmark.of("Core/Wiki.zim", "", 0, "Book", ""));
        Bookmark valid = Bookmark.of("Core/Guide.pdf", "", 0, "Book", "");
        List<Bookmark> rows = Bookmark.read(Map.of(valid.key(), valid.value(1), "broken!", "row", "other", 1));
        assertEquals(1, rows.size());
        assertEquals(valid.key(), rows.get(0).key());
    }
}
