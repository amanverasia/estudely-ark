package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

public class PdfPositionsTest {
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
}
