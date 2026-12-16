package cc.esdy.ark;

import static org.junit.Assert.assertEquals;

import cc.esdy.ark.BookCatalogUiCart.Status;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

public class BookCatalogUiCartTest {
    private static final String HEALTH = "Core/02-Health-and-Sanitation";
    private static final String GUIDE = HEALTH + "/Guide.pdf", ENCYCLOPEDIA = HEALTH + "/Medicine.zim";
    private static final String MAP = "Core/05-Maps/Desktop-Map";
    private final BookCatalog books = BookCatalog.build(Map.of(
            GUIDE, 100L, ENCYCLOPEDIA, 900L, MAP + "/india.pmtiles", 2_600_000_000L, MAP + "/index.html", 20L));
    private final BookCatalogUiCart cart = new BookCatalogUiCart(books);

    @Test public void reviewSpansFiltersAndCountsTheMapOnceAsAWhole() {
        cart.toggle(books.search("guide", HEALTH).get(0));
        cart.toggle(books.search("", MAP).get(0));
        assertEquals(List.of(books.find(GUIDE), books.find(MAP)), cart.items());
        assertEquals(2_600_000_120L, cart.bytes());
        cart.toggle(books.find(GUIDE));
        assertEquals(Set.of(MAP), cart.ids());
        assertEquals(2_600_000_020L, cart.bytes());
    }

    @Test public void restoredOrKitIdsMustBeAvailableExactItems() {
        cart.refresh(Set.of(GUIDE), Set.of(MAP));
        cart.replace(List.of(GUIDE, ENCYCLOPEDIA, MAP, HEALTH, "unknown", ENCYCLOPEDIA));
        assertEquals(Set.of(ENCYCLOPEDIA), cart.ids());
        assertEquals(900L, cart.bytes());
        cart.refresh(Set.of(HEALTH), Set.of());
        assertEquals(Status.SAVED, cart.status(books.find(ENCYCLOPEDIA)));
        assertEquals(0, cart.size());
    }

    @Test public void queuedSubjectBlocksNewPicksButDoesNotHideVerifiedBooks() {
        cart.refresh(Set.of(GUIDE), Set.of(GUIDE, HEALTH));
        assertEquals(Status.SAVED, cart.status(books.find(GUIDE)));
        assertEquals(Status.QUEUED, cart.status(books.find(ENCYCLOPEDIA)));
        cart.toggle(books.find(GUIDE));
        cart.toggle(books.find(ENCYCLOPEDIA));
        assertEquals(0, cart.size());
        cart.refresh(Set.of(), Set.of(GUIDE));
        assertEquals(Status.QUEUED, cart.status(books.find(GUIDE)));
        assertEquals(Status.AVAILABLE, cart.status(books.find(ENCYCLOPEDIA)));
    }

    @Test public void aMissingChapterAndAnUnavailableMapOfferRepairWithoutLosingOtherBooks() {
        cart.refresh(Set.of(HEALTH, MAP), Set.of(HEALTH, MAP));
        cart.inventory(Set.of(GUIDE));
        assertEquals(Status.SAVED, cart.status(books.find(GUIDE)));
        assertEquals(Status.UNAVAILABLE, cart.status(books.find(ENCYCLOPEDIA)));
        assertEquals(Status.UNAVAILABLE, cart.status(books.find(MAP)));
        cart.toggle(books.find(MAP));
        assertEquals(0, cart.size());
        cart.inventory(Set.of(ENCYCLOPEDIA, GUIDE, MAP));
        assertEquals(Status.SAVED, cart.status(books.find(MAP)));
        assertEquals(Status.SAVED, cart.status(books.find(ENCYCLOPEDIA)));
    }
}
