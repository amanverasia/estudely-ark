package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

public class BookCatalogTest {
    private static final String HEALTH = "Core/02-Health-and-Sanitation";
    private static final String MAP = "Core/05-Maps/Desktop-Map";
    private static final String EDUCATION = "Core/06-Education-and-Books";
    private static final String COMPUTING = "Core/07-Computing-and-Documentation";

    private static Map<String, Long> release() throws Exception {
        Map<String, Long> index = new LinkedHashMap<>();
        try (InputStream in = BookCatalogTest.class.getResourceAsStream("/MANIFEST.tsv")) {
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] fields = line.split("\t");
                index.put(fields[0], Long.parseLong(fields[1]));
            }
        }
        return index;
    }

    @Test public void everyReleaseBookAndOneCompleteMapAccountForAllPhoneBytes() throws Exception {
        Map<String, Long> index = release();
        BookCatalog catalog = BookCatalog.build(index);
        Set<String> titles = new HashSet<>(), subjects = new HashSet<>();
        int pdfs = 0, archives = 0;
        long bytes = 0;
        for (BookCatalog.Item item : catalog.items) {
            assertSame(item, catalog.find(item.id));
            assertTrue(item.title, titles.add(item.title));
            subjects.add(item.subject);
            bytes += item.bytes;
            if (item.isMap()) {
                assertEquals(MAP, item.id);
                assertEquals(MAP, item.subject);
                assertEquals(2_642_565_472L, item.bytes);
                assertFalse(item.isPdf());
            } else {
                assertEquals(ModuleCatalog.folderOf(item.id), item.subject);
                assertEquals(index.get(item.id).longValue(), item.bytes);
                if (item.isPdf()) { assertTrue(item.id.endsWith(".pdf")); pdfs++; }
                else { assertTrue(item.id.endsWith(".zim")); archives++; }
            }
        }
        assertEquals(483, catalog.items.size());
        assertEquals(450, pdfs);
        assertEquals(32, archives);
        assertEquals(9, subjects.size());
        assertEquals(15_482_891_841L, bytes);
        assertEquals(List.of(catalog.find(MAP)), catalog.search("India map", MAP));
        assertNull(catalog.find(MAP + "/india.pmtiles"));
        assertNull(catalog.find(HEALTH));
    }

    @Test public void duplicateNamesStayIndependentlySelectableByExactPath() {
        String a = HEALTH + "/a/Guide.pdf", b = HEALTH + "/b/Guide.pdf", c = EDUCATION + "/Guide.pdf";
        Map<String, Long> index = new LinkedHashMap<>();
        index.put(c, 19L);
        index.put(b, 12L);
        index.put(a, 12L);
        BookCatalog catalog = BookCatalog.build(index);
        index.clear();
        assertEquals(List.of(catalog.find(a), catalog.find(b), catalog.find(c)), catalog.search("guide", ""));
        assertEquals(List.of(catalog.find(a), catalog.find(b)), catalog.search("", HEALTH));
        assertEquals(19L, catalog.find(c).bytes);
        assertNull(catalog.find("Guide.pdf"));
        assertThrows(UnsupportedOperationException.class, catalog.items::clear);
    }

    @Test public void desktopSoftwareOrganicMapsAndOtherAssetsAreNotBooks() {
        assertTrue(BookCatalog.build(Map.of(
                "AI/Runner/Guide.pdf", 1L, "KEYS/a.pdf", 2L, "Shared-Readers/manual/help.zim", 3L,
                "Core/05-Maps/Android-Organic-Maps/help.pdf", 4L, "README.pdf", 5L,
                "MANIFEST.tsv", 6L, HEALTH + "/Guide.pdf.part", 7L, EDUCATION + "/index.html", 8L,
                COMPUTING + "/docs.zim.old", 9L, EDUCATION + "/map.pmtiles", 10L)).items.isEmpty());
    }

    @Test public void searchesTitlesAndFilenamesInAnyWordOrderWithinTheChosenSubject() throws Exception {
        BookCatalog catalog = BookCatalog.build(release());
        BookCatalog.Item python = catalog.find(COMPUTING + "/devdocs_en_python_2026-10.zim");
        BookCatalog.Item textbook = catalog.find(EDUCATION + "/OpenStax/Introduction-to-Python-Programming.pdf");
        assertEquals("DevDocs · Python", python.title);
        assertEquals("Introduction to Python Programming (OpenStax)", textbook.title);
        assertEquals(List.of(python, textbook), catalog.search("  PyTHon! ", null));
        assertEquals(List.of(textbook), catalog.search("python", EDUCATION));
        assertEquals(List.of(python), catalog.search("PYTHON...dev-docs", ""));
        assertEquals(List.of(python), catalog.search("devdocs_en_python_2026-10.zim", null));
        assertTrue(catalog.search("python", HEALTH).isEmpty());
        assertEquals(1, catalog.search("devdocs C", null).size());
        assertEquals("Simple English Wikipedia", catalog.search("english, simple", null).get(0).title);
        assertEquals("Water Treatment Library", catalog.search("zimgit-water", null).get(0).title);
        assertEquals(catalog.items, catalog.search(null, ""));
    }

    @Test public void onlyAnIntentionallyBlankFilterBrowsesAllTitles() throws Exception {
        BookCatalog catalog = BookCatalog.build(release());
        assertEquals(catalog.items, catalog.search("  ", null));
        assertTrue(catalog.search("???", null).isEmpty());
        assertTrue(catalog.search("++", COMPUTING, BookLanguage.ENGLISH).isEmpty());
        assertEquals(catalog.search("devdocs C", null), catalog.search("DevDocs C++", null));
        assertFalse(new BookCatalog.Query("...").matchesTitle("Python Docs"));
    }

    @Test public void savedMetadataCanMatchTermsAbsentFromTheCatalogue() throws Exception {
        BookCatalog catalog = BookCatalog.build(release());
        String term = "medical wikimed";
        assertTrue(catalog.search(term, null).isEmpty());
        assertTrue(new BookCatalog.Query(term).matchesTitle("WikiMed Medical Encyclopedia"));
        assertFalse(new BookCatalog.Query(term).matchesTitle("Medical Encyclopedia"));
        assertTrue(new BookCatalog.Query("भारत २").matchesTitle("भारत · 2"));
        assertFalse(new BookCatalog.Query("भारत २").matchesTitle("भारत 20"));
    }

    @Test public void chaptersAreNumberedInReadingOrderAndFrontMatterIsNotAChapter() throws Exception {
        BookCatalog catalog = BookCatalog.build(release());
        String midwives = HEALTH + "/Hesperian/A-Book-for-Midwives-2026/en_midw_2026_";
        List<BookCatalog.Item> chapters = catalog.search("chapter midwives", HEALTH);
        assertEquals(25, chapters.size());
        assertEquals("A Book for Midwives · Chapter 2", chapters.get(1).title);
        assertEquals(midwives + "10.pdf", chapters.get(9).id);
        assertEquals(List.of(chapters.get(1)), catalog.search("midwives Chapter 2", null));
        assertEquals(List.of(chapters.get(1)), catalog.search("en_midw_2026_02.pdf", null));
        assertEquals("A Book for Midwives · Front matter", catalog.find(midwives + "fm.pdf").title);
        assertEquals("A Book for Midwives · Index", catalog.find(midwives + "indx.pdf").title);
        String doctor = HEALTH + "/Hesperian/New-Where-There-Is-No-Doctor-2011/en_nwtnd_2014_";
        assertEquals("New Where There Is No Doctor · Table of contents", catalog.find(doctor + "tocd.pdf").title);
        assertTrue(catalog.find(doctor + "03g.pdf").title.endsWith("3g"));
    }

    @Test public void releaseHasEnglishBooksAndAnUntaggedMapNotRegionalEditions() throws Exception {
        BookCatalog catalog = BookCatalog.build(release());
        assertEquals(483, catalog.count(BookLanguage.ALL));
        assertEquals(482, catalog.count(BookLanguage.ENGLISH));
        assertEquals(List.of(catalog.find(MAP)), catalog.search("", null, BookLanguage.UNTAGGED));
        assertTrue(catalog.search("", MAP, BookLanguage.ENGLISH).isEmpty());
        for (BookLanguage language : List.of(BookLanguage.HINDI, BookLanguage.GUJARATI,
                BookLanguage.MARATHI, BookLanguage.TAMIL)) {
            assertEquals(0, catalog.count(language));
            assertTrue(catalog.offerEnglishGuide(language));
            assertTrue(catalog.search("", null, language).isEmpty());
        }
        assertEquals(BookLanguage.ALL, BookLanguage.restore(null));
        assertEquals(BookLanguage.ALL, BookLanguage.restore("obsolete"));
        assertEquals(BookLanguage.TAMIL, BookLanguage.restore("ta"));
    }

    @Test public void regionalTopicsFindRealEnglishTitlesOnlyWithAnExplicitMatchingFilter() throws Exception {
        BookCatalog catalog = BookCatalog.build(release());
        BookCatalog.Item water = catalog.find(HEALTH + "/zimgit-water_en_2024-08.zim");
        for (String term : List.of("पानी", "પાણી", "पाणी", "தண்ணீர்")) {
            assertEquals(List.of(water), catalog.search(term, null, BookLanguage.ENGLISH));
            assertTrue(catalog.search(term, EDUCATION).isEmpty());
            assertTrue(catalog.search(term, null, BookLanguage.HINDI).isEmpty());
        }
        for (String term : List.of("भोजन", "ખોરાક", "अन्न", "உணவு"))
            assertEquals("Food preparation library", catalog.search(term, null).get(0).title);
        for (String term : List.of("गणित", "ગણિત", "கணிதம்"))
            assertEquals("Wikipedia Mathematics", catalog.search(term, EDUCATION).get(0).title);
        for (String term : List.of("मरम्मत", "સમારકામ", "दुरुस्ती", "பழுதுபார்ப்பு"))
            assertEquals(2, catalog.search(term, null, BookLanguage.ENGLISH).size());
        assertEquals(List.of(catalog.find(MAP)), catalog.search("ભારતનો નકશો", null));
        assertEquals("DevDocs · Python", catalog.search("devdocs பைத்தான்", COMPUTING).get(0).title);
        assertEquals("A Book for Midwives · Chapter 2",
                catalog.search("midwives अध्याय २", HEALTH).get(0).title);
        assertEquals(catalog.search("midwives Chapter 2", null), catalog.search("midwives પ્રકરણ ૨", null));
    }

    @Test public void nativeMatchesSurviveAliasesAndUnknownBooksAreNotAssumedEnglish() {
        String gu = EDUCATION + "/phet_gu_all_2026-11.zim";
        String ta = EDUCATION + "/wikipedia_ta_all_nopic_2026-06.zim";
        String unknown = EDUCATION + "/OpenStax/தண்ணீர்.pdf";
        String hindi = EDUCATION + "/क़िताब.pdf";
        BookCatalog catalog = BookCatalog.build(Map.of(gu, 10L, ta, 11L, unknown, 12L, hindi, 13L,
                HEALTH + "/zimgit-water_en_2024-08.zim", 14L));
        assertEquals(List.of(catalog.find(gu)), catalog.search("phet", EDUCATION, BookLanguage.GUJARATI));
        assertTrue(catalog.search("phet", null, BookLanguage.TAMIL).isEmpty());
        assertFalse(catalog.offerEnglishGuide(BookLanguage.TAMIL)); // A query miss, not a missing edition.
        assertEquals(List.of(catalog.find(ta)), catalog.search("", null, BookLanguage.TAMIL));
        assertEquals(List.of(catalog.find(unknown)), catalog.search("தண்ணீர்", null, BookLanguage.UNTAGGED));
        assertEquals(List.of(catalog.find(hindi)), catalog.search("क\u093cि\u200dताब", null));
        assertFalse(BookCatalog.build(Map.of(unknown, 12L)).offerEnglishGuide(BookLanguage.GUJARATI));
    }
}
