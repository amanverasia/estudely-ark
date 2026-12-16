package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

public class AskHtmlTest {
    private static AskEvidence ask(String question, String html) {
        AskEvidence answer = new AskEvidence(question);
        answer.offer("book.zim", "home", "Water Treatment Library", -1, AskHtml.text(html, () -> false), () -> false);
        return answer;
    }

    @Test public void waterTreatmentHomeIsASearchShellNotAnArticle() {
        // Reduced from zimgit-water_en_2024-08.zim, entry "home". Both display:none rules
        // are in styles.css, not inline. The empty list is populated by JavaScript.
        String home = """
                <head><title>Water Treatment Library</title><link href="styles.css" rel="stylesheet"></head>
                <header><form class="search-box"><input type="search"><button>Search</button></form></header>
                <section class="scrollable-content">
                  <div id="modal" class="modal" role="dialog" aria-hidden="true">
                    <div role="document"><div class="modal-body">Loading…</div></div>
                  </div>
                  <ul id="doc-list" class="event-list"></ul>
                  <div class="no-result"><p>No result for this search request.</p></div>
                  <div id="loader" role="status"><span class="sr-only">Loading…</span></div>
                </section>
                <script src="init.js"></script>
                <div id="about-content"><p>Resources about water collection and purification</p></div>
                """;
        assertTrue(AskHtml.text(home, () -> false).trim().isEmpty());
        for (String question : List.of("water", "purification", "search request"))
            assertTrue(question, ask(question, home).hits.isEmpty());
        assertTrue(ask("search", "<p>No result for this search request.</p>").hits.isEmpty());
    }

    @Test public void nestedHiddenPanelsCannotLeakTextOrPromoteTheirArticleToTheRoot() {
        String hidden = "Water appears only inside a hidden panel.";
        for (String attributes : List.of("hidden", "role='article' hidden='hidden'", "ARIA-hidden = TRUE",
                "class='card sr-only selected'", "class=search-status", "inert", "role='status'",
                "style='color: red; DISPLAY : none !important'", "style=\"visibility:hidden\"", "style='opacity: 0'")) {
            String html = "<div " + attributes + "><div>Nested</div><script>let end='</div>';</script>"
                    + "<article><p>" + hidden + "</p></article></div>"
                    + "<p title='not hidden' aria-hidden=false style='opacity:0.6'>Earth orbits the sun once a year.</p>";
            assertTrue(attributes, ask("water", html).hits.isEmpty());
            assertEquals(attributes, "Earth orbits the sun once a year.", ask("earth", html).hits.get(0).quote);
        }
    }

    @Test public void articleWinsOverLongPreambleAndSurroundingMainWithoutMergingAcrossUi() {
        String html = "<p>Water library contents and quick links.</p>".repeat(1_000)
                + "<main><p>Water search is available in this library.</p>"
                + "<article><h1>Water topics in this book</h1><div>Water is clear"
                + "<button>Show other water treatment results.</button>and the sky is blue.</div>"
                + "<p>Wa<em>ter</em> freezes at zero degrees Celsius.</p></article>"
                + "<p>Water links for related books.</p></main>";
        assertEquals("Water freezes at zero degrees Celsius.", ask("water", html).hits.get(0).quote);
        assertTrue(ask("water sky", html).hits.isEmpty());
        assertTrue(ask("water library", html).hits.isEmpty());
        assertTrue(ask("treatment", html).hits.isEmpty());
    }

    @Test public void devDocsKeepsItsDefinitionAndOmitsTheSidebarAndAttribution() {
        String html = """
                <div class="_app"><div class="_sidebar">Asyncio guides for writing concurrent code.</div>
                  <main class="_content"><div class="_page _python">
                    <h1>asyncio — Asynchronous I/O</h1><aside class="sidebar">Hello world!</aside>
                    <p>asyncio is a library to write <strong>concurrent</strong> code using the <strong>async/await</strong> syntax.</p>
                    <div class="_attribution"><p>Licensed under the PSF License.</p></div>
                  </div></main>
                </div>
                """;
        assertEquals("asyncio is a library to write concurrent code using the async/await syntax.",
                ask("asyncio", html).hits.get(0).quote);
        assertTrue(ask("license", html).hits.isEmpty());
    }

    @Test public void cancellationAndTruncationDoNotCiteAnIncompleteExtract() {
        String article = "<article>" + "<p>Water covers most of the Earth.</p>".repeat(100) + "</article>";
        AtomicInteger checks = new AtomicInteger();
        assertEquals("", AskHtml.text(article, () -> checks.incrementAndGet() >= 8));
        String longPage = "<main>" + " ".repeat(AskEvidence.MAX_TEXT - 40)
                + "Water covers most of the Earth and continues well beyond the text limit.</main>";
        assertEquals(AskEvidence.MAX_TEXT + 1, AskHtml.text(longPage, () -> false).length());
        assertTrue(ask("water", longPage).hits.isEmpty());
    }
}
