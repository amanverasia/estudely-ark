package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.junit.Test;

public class AskLibraryTest {
    private static final String SUBJECT = "Core/Health";
    private static final String BOOK = SUBJECT + "/last.pdf";
    private static final String OTHER = "Core/Computing/python.zim";

    private static ModuleCatalog catalog() {
        List<String> paths = new ArrayList<>();
        for (int i = 0; i < 440; i++) paths.add(SUBJECT + "/chapter" + i + ".pdf");
        paths.add(BOOK);
        paths.add(OTHER);
        return ModuleCatalog.build(paths, Collections.nCopies(paths.size(), 100L));
    }

    @Test public void focusedSearchOnlyProbesTheVerifiedChoiceEvenAtTheEndOfALargeSubject() {
        ModuleCatalog catalog = catalog();
        for (String verified : List.of(BOOK, SUBJECT)) {
            List<String> probes = new ArrayList<>();
            AskLibrary.Result result = new AskLibrary.Result();
            result.select(catalog, Set.of(verified, OTHER), BOOK, book -> probes.add(book.id), () -> false);
            assertEquals(List.of(BOOK), probes);
            assertEquals(Set.of(BOOK), result.books.keySet());
            assertEquals(0, result.error);
            assertEquals(AskPlan.MAX_PAGES, new AskPlan(result.books, BOOK, new AskEvidence("water")).pagesPerPdf);
        }
    }

    @Test public void invalidOrMissingFocusNeverFallsBackToAnotherBook() {
        ModuleCatalog catalog = catalog();
        for (String focus : List.of(BOOK, SUBJECT, SUBJECT + "/unknown.pdf")) {
            AskLibrary.Result result = new AskLibrary.Result();
            result.select(catalog, focus.equals(BOOK) ? Set.of(OTHER) : Set.of(SUBJECT, OTHER), focus, book -> {
                fail("Probed " + book.id);
                return true;
            }, () -> false);
            assertEquals(R.string.ask_unavailable, result.error);
            assertTrue(result.books.isEmpty());
        }
        AskLibrary.Result missing = new AskLibrary.Result();
        missing.select(catalog, Set.of(SUBJECT, OTHER), BOOK, book -> !BOOK.equals(book.id), () -> false);
        assertEquals(R.string.ask_unavailable, missing.error);
        assertTrue(missing.books.isEmpty());
    }

    @Test public void allBooksPlansOnlyReadableSourcesAndDistinguishesAbsentFromUnavailable() {
        ModuleCatalog catalog = catalog();
        AskLibrary.Result partial = new AskLibrary.Result();
        partial.select(catalog, Set.of(SUBJECT, OTHER), null,
                book -> book.id.equals(BOOK) || book.id.equals(OTHER), () -> false);
        assertEquals(0, partial.error);
        assertEquals(Set.of(BOOK, OTHER), partial.books.keySet());
        AskLibrary.Result missing = new AskLibrary.Result();
        missing.select(catalog, Set.of(OTHER), null, book -> false, () -> false);
        assertEquals(R.string.ask_unavailable, missing.error);
        AskLibrary.Result empty = new AskLibrary.Result();
        empty.select(catalog, Set.of(), null, book -> true, () -> false);
        assertEquals(R.string.ask_empty, empty.error);
    }

    @Test public void timeoutStopsProbesAndIsNotReportedAsMissingOrInsufficientEvidence() {
        List<String> probes = new ArrayList<>();
        AskLibrary.Result result = new AskLibrary.Result();
        result.select(catalog(), Set.of(SUBJECT), null, book -> {
            probes.add(book.id);
            return false;
        }, () -> !probes.isEmpty());
        assertEquals(1, probes.size());
        assertEquals(0, result.error);
        result.finish(false, true);
        assertEquals(R.string.ask_timeout, result.error);
        AskLibrary.Result slowPage = new AskLibrary.Result();
        slowPage.finish(true, true);
        assertEquals(R.string.ask_timeout, slowPage.error);
        AskLibrary.Result complete = new AskLibrary.Result();
        complete.finish(true, false);
        assertFalse(complete.timedOut);
        assertEquals(0, complete.error);
    }

    @Test public void deadlinePreservesCompletedPassages() {
        AskLibrary.Result result = new AskLibrary.Result();
        AskEvidence evidence = new AskEvidence("water");
        evidence.offer(BOOK, "", "Water", 2, "Water turns to ice when it freezes.", () -> false);
        result.hits.addAll(evidence.hits);
        result.finish(true, true);
        assertTrue(result.timedOut);
        assertEquals(0, result.error);
        assertEquals(2, result.hits.get(0).page);
    }
}
