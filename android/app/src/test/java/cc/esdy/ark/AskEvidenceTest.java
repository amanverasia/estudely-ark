package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

public class AskEvidenceTest {
    @Test public void hindiQuestionFindsEnglishArticleAndKeepsItsExactAddressAndWords() {
        AskEvidence answer = new AskEvidence("भारत की राजधानी क्या है?");
        assertEquals("india capital", answer.query);
        String text = AskHtml.text("<head><title>India</title></head><nav>Capital of India</nav>"
                + "<p>New <b>Delhi</b> is the cap<i>ital</i> of&nbsp;India&#46;</p>", () -> false);
        answer.offer("a.zim", "places/Delhi?lang=en%20GB", "India", -1, text, () -> false);
        AskEvidence.Hit hit = answer.hits.get(0);
        assertEquals("New Delhi is the capital of India.", hit.quote);
        assertEquals("places/Delhi?lang=en%20GB", hit.entry);
        assertEquals(-1, hit.page);
    }

    @Test public void onlyTheMatchingPageIsCitedWithoutTranslatingTheBook() {
        AskEvidence answer = new AskEvidence("solar energy");
        answer.offer("a.pdf", "", "Energy", 0, "Wind supplies energy for homes.", () -> false);
        answer.offer("a.pdf", "", "Energy", 7, "यह पहला वाक्य है। सौर ऊर्जा सूर्य से मिलती है।", () -> false);
        assertEquals(1, answer.hits.size());
        assertEquals("सौर ऊर्जा सूर्य से मिलती है।", answer.hits.get(0).quote);
        assertEquals(7, answer.hits.get(0).page);
    }

    @Test public void firstClearDefinitionWinsOverLongerIncidentalMention() {
        AskEvidence answer = new AskEvidence("What is asyncio?");
        String definition = "Asyncio is a library for writing concurrent Python code.";
        answer.offer("a.zim", "library/asyncio-dev", "Developing with asyncio", -1,
                "Asyncio logs warnings in debug mode by default.", () -> false);
        answer.offer("a.zim", "library/asyncio", "Asyncio", -1, definition
                + " Asyncio is also a topic covered in several chapters found later in this book.", () -> false);
        assertEquals(definition, answer.hits.get(0).quote);
    }

    @Test public void refusesTitleOnlyHiddenTextRepeatedTermsAndCrossSentenceMatches() {
        AskEvidence answer = new AskEvidence("clean water");
        String hidden = "Everyone should have clean water.";
        String text = AskHtml.text("<head><title>" + hidden + "</title></head><!--" + hidden + "-->"
                + "<SCRIPT>" + hidden + "</SCRIPT><style>" + hidden + "</style><nav>" + hidden + "</nav>"
                + "<h1>" + hidden + "</h1><p>Water water water water.</p>"
                + "<p>Keep the room clean.</p><p>Clean waterproof coats last longer.</p>", () -> false);
        assertFalse(text.contains(hidden));
        answer.offer("a.zim", "page", hidden, -1, text, () -> false);
        assertTrue(answer.hits.isEmpty());
    }

    @Test public void rejectsMeaninglessOrOverlyBroadQuestionsRatherThanDroppingTerms() {
        for (String question : List.of("?", "what is it", "क्या है", "123", "a".repeat(181),
                "one two three four five six seven eight nine")) {
            assertTrue(question, new AskEvidence(question).query.isEmpty());
        }
    }

    @Test public void bestPassagesAreDistinctAndBoundedEvenWithManyPages() {
        AskEvidence answer = new AskEvidence("rivers");
        for (int i = 0; i < 100; i++) {
            answer.offer("a.pdf", "", "Places", i, "This is river number " + i + ".", () -> false);
        }
        for (int i = 0; i < 5; i++) {
            answer.offer("b.pdf", "", "Rivers", i, "This river runs through the town.", () -> false);
        }
        assertEquals(3, answer.hits.size());
        assertEquals("b.pdf", answer.hits.get(0).book);
        assertEquals("a.pdf", answer.hits.get(1).book);
    }

    @Test public void cancelsMidPageAndDoesNotScanPastBudget() {
        AskEvidence answer = new AskEvidence("sun");
        AtomicInteger calls = new AtomicInteger();
        answer.offer("a.pdf", "", "Sun", 0, "The sun is a star. ".repeat(200),
                () -> calls.incrementAndGet() >= 4);
        assertTrue(calls.get() >= 4);
        answer.offer("a.pdf", "", "Sun", 1, "A quiet night. ".repeat(4096) + "The sun is a star.", () -> false);
        assertTrue(answer.hits.isEmpty());
    }

    @Test public void manyBooksLeaveRoomForBothFormatsAndAnExactChoiceCannotAddAnUnknownBook() {
        Map<String, String> titles = new LinkedHashMap<>();
        for (int i = 0; i < 450; i++) titles.put(i + ".pdf", "Chapter " + i);
        for (int i = 0; i < 40; i++) titles.put(i + ".zim", "Book " + i);
        titles.put("last.pdf", "Solar power");
        AskEvidence answer = new AskEvidence("solar");
        AskPlan plan = new AskPlan(titles, null, answer);
        assertEquals("last.pdf", plan.books.get(0));
        assertTrue(plan.books.contains("0.zim"));
        assertEquals(AskPlan.MAX_ARCHIVES + AskPlan.MAX_PDFS, new HashSet<>(plan.books).size());
        assertTrue(AskPlan.MAX_PDFS * plan.pagesPerPdf <= AskPlan.MAX_PAGES);
        assertEquals(List.of("449.pdf"), new AskPlan(titles, "449.pdf", answer).books);
        assertTrue(new AskPlan(titles, "absent.pdf", answer).books.isEmpty());
    }

    @Test public void pageSamplePrioritisesChapterDestinationsWithoutLosingShortBooks() {
        assertEquals(List.of(0, 1, 2), AskPlan.pages(3, 6, Collections.emptyList()));
        List<Integer> pages = AskPlan.pages(1000, 6, List.of(-1, 500, 500, 1000));
        assertEquals(List.of(500, 501), pages.subList(0, 2));
        assertEquals(6, new HashSet<>(pages).size());
        assertTrue(pages.stream().allMatch(i -> i >= 0 && i < 1000));
        assertTrue(AskPlan.pages(1000, 6, Collections.emptyList()).contains(999));
    }
}
