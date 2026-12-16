package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

public class PdfPositionsTest {
    @Test public void stalePauseAndRecreatedReaderYieldToRestoredOrClearedPosition() {
        String key = "Ark/Core/Guide.pdf";
        PdfActivity.Position opened = new PdfActivity.Position(7, null);
        assertNull(opened.remember(Map.of(key, 18), key, "replace", 12));
        assertEquals(18, opened.resume(12, new PdfActivity.Position(18, "replace")));
        assertNull(opened.remember(Map.of(), key, "cleared", 12));
        assertEquals(0, opened.resume(12, new PdfActivity.Position(0, "cleared")));

        // The old reader may be on an explicit bookmark and have no automatic position yet.
        PdfActivity.Position first = new PdfActivity.Position(0, null);
        assertNull(first.remember(Map.of(), key, "replace", 9));
        assertEquals(0, first.resume(9, new PdfActivity.Position(0, "replace")));
        assertEquals(9, first.resume(9, new PdfActivity.Position(0, null)));
    }

    @Test public void resumedReaderCanSaveAgainAndPreservesOtherBooksButNotOverANewerReader() {
        String key = "Ark/Core/Guide.pdf", other = "Ark/Core/Other.pdf";
        PdfActivity.Position resumed = new PdfActivity.Position(18, "restored");
        Map<String, Integer> current = Map.of(key, 18, other, 3);
        String recent = resumed.remember(current, key, "restored", 21);
        assertEquals(Map.of(key, 21, other, 3), PdfPositions.read(Map.of(PdfPositions.RECENT, recent,
                PortableStore.PDF_REVISION, "restored"), "Ark"));
        assertNull(resumed.remember(Map.of(key, 21), key, "restored", 22));
        assertEquals(21, resumed.resume(22, new PdfActivity.Position(21, "restored")));
    }

    @Test public void legacyPositionsSurviveMovesInBothDirections() {
        String phone = "/phone/Ark-v1/Health/Guide.pdf", card = "/card/Ark-v1/Health/Guide.pdf";
        Map<String, Integer> pages = PdfPositions.read(Map.of(phone, 42, "/cache/other.pdf", 3), "Ark-v1");
        String key = PdfPositions.key(card, "Ark-v1");
        assertEquals(Integer.valueOf(42), pages.get(key));
        String saved = PdfPositions.remember(pages, key, 85);
        pages = PdfPositions.read(Map.of(PdfPositions.RECENT, saved), "Ark-v1");
        assertEquals(Integer.valueOf(85), pages.get(PdfPositions.key(phone, "Ark-v1")));
        assertEquals(Integer.valueOf(3), pages.get("/cache/other.pdf"));
        assertEquals(2, pages.size());
    }

    @Test public void keepsRecentlyReopenedBooksAndDropsBookmarksAtTheStart() {
        Map<String, Integer> pages = new LinkedHashMap<>();
        for (int i = 0; i <= PdfPositions.MAX; i++) pages.put("file" + i, i + 1);
        String latest = "file" + PdfPositions.MAX;
        String saved = PdfPositions.remember(pages, latest, 10);
        pages = PdfPositions.read(Map.of(PdfPositions.RECENT, saved), "Ark-v1");
        assertEquals(PdfPositions.MAX, pages.size());
        assertEquals(latest, pages.keySet().iterator().next());
        assertFalse(pages.containsKey("file" + (PdfPositions.MAX - 1)));
        saved = PdfPositions.remember(pages, latest, 0);
        assertFalse(PdfPositions.read(Map.of(PdfPositions.RECENT, saved), "Ark-v1").containsKey(latest));
    }

    @Test public void oldAttachmentPositionIsClaimedOnceAndCannotOverrideANewerPage() {
        String entry = "Reports/first aid.pdf", legacy = "/cache/zim-pdf/Reports_first_aid.pdf";
        String one = "/cache/zim-pdf/" + Bookmark.cacheName("Core/One.zim", entry);
        String two = "/cache/zim-pdf/" + Bookmark.cacheName("Core/Two.zim", entry);
        Map<String, Integer> pages = PdfPositions.read(Map.of(legacy, 6), "Ark");
        PdfPositions.migrateAttachment(pages, one, entry);
        assertEquals(Map.of(one, 6), pages);
        pages = PdfPositions.read(Map.of(PdfPositions.RECENT, PdfPositions.remember(pages, one, 9)), "Ark");
        PdfPositions.migrateAttachment(pages, two, entry);
        assertEquals(Map.of(one, 9), pages);
        pages.put(legacy, 6);
        PdfPositions.migrateAttachment(pages, one, entry);
        assertEquals(Map.of(one, 9), pages);
    }
}
