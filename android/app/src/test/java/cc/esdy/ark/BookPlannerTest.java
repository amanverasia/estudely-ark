package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import cc.esdy.ark.BookPlanner.Kit;
import cc.esdy.ark.BookPlanner.Plan;
import cc.esdy.ark.BookPlanner.Status;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Before;
import org.junit.Test;

public class BookPlannerTest {
    private static final String COMPUTING = "Core/07-Computing-and-Documentation";
    private static final String PYTHON = COMPUTING + "/devdocs_en_python_2026-10.zim";
    private static final String GIT = COMPUTING + "/devdocs_en_git_2026-10.zim";
    private static final String SQLITE = COMPUTING + "/devdocs_en_sqlite_2026-10.zim";
    private static final String MAP = "Core/05-Maps/Desktop-Map";
    private final Map<String, Long> index = new LinkedHashMap<>();

    @Before public void releaseIndex() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/MANIFEST.tsv")) {
            byte[] manifest = in.readAllBytes();
            for (String line : new String(manifest, StandardCharsets.UTF_8).split("\n")) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] fields = line.split("\t");
                index.put(fields[0], Long.parseLong(fields[1]));
            }
            index.put("MANIFEST.tsv", (long) manifest.length);
        }
        try (InputStream in = getClass().getResourceAsStream("/MANIFEST.tsv.sig")) {
            index.put("MANIFEST.tsv.sig", (long) in.readAllBytes().length);
        }
    }

    private BookPlanner planner(Set<String> saved, Set<String> queued, Set<String> selected) {
        return new BookPlanner(BookCatalog.build(index), index, saved, queued, selected);
    }

    @Test public void everyPresetResolvesToPhoneItemsInTheRelease() {
        BookCatalog books = BookCatalog.build(index);
        for (Kit kit : Kit.values()) for (String id : kit.ids) assertNotNull(id, books.find(id));
        assertEquals(List.of(PYTHON, GIT, SQLITE), Kit.PYTHON.ids);
    }

    @Test public void exactBoundaryIncludesTheSignedListOnceAndNeverSplitsATitle() {
        BookPlanner planner = planner(Set.of(), Set.of(), Set.of());
        Plan full = planner.plan(List.of(Kit.PYTHON), Set.of(), BookPlanner.limitBytes("10.019577"));
        assertEquals(Set.of(PYTHON, GIT, SQLITE), full.cart);
        assertEquals(9_851_376L, full.totalBytes);
        assertEquals(10_019_577L, full.neededBytes);
        Plan shortByOne = planner.plan(List.of(Kit.PYTHON), Set.of(), full.neededBytes - 1);
        assertEquals(Set.of(PYTHON, GIT), shortByOne.cart);
        assertEquals(Status.TOO_LARGE, shortByOne.preview.get(SQLITE));
        Plan small = planner.plan(List.of(Kit.PYTHON), Set.of(), 2_000_000L);
        assertEquals(Set.of(GIT), small.cart);
        assertEquals(2, small.tooLarge);
    }

    @Test public void sharedBooksAndPartialSubjectsAreCountedOnlyOnce() {
        String css = COMPUTING + "/devdocs_en_css_2026-10.zim";
        BookPlanner planner = planner(Set.of(GIT), Set.of(css, GIT), Set.of(PYTHON));
        Plan plan = planner.plan(List.of(Kit.PYTHON, Kit.WEB), Set.of(), Long.MAX_VALUE);
        assertEquals(6, plan.preview.size());
        assertEquals(16_946_696L, plan.totalBytes);
        assertEquals(1_588_644L, plan.savedBytes);
        assertEquals(2_732_639L, plan.queuedBytes);
        assertEquals(12_625_413L + 168_201L, plan.neededBytes);
        assertEquals(3, plan.additions);
        assertEquals(Status.KEPT, plan.preview.get(PYTHON));
        assertFalse(plan.cart.contains(GIT));
        assertFalse(plan.cart.contains(css));
    }

    @Test public void wholeSubjectCoverageDoesNotConfuseQueuedWithSavedOrChargeEmptyCart() {
        Plan saved = planner(Set.of(COMPUTING), Set.of(COMPUTING), Set.of())
                .plan(List.of(Kit.PYTHON), Set.of(), 0);
        assertEquals(9_851_376L, saved.savedBytes);
        assertEquals(0, saved.neededBytes);
        assertTrue(saved.cart.isEmpty());
        Plan partial = planner(Set.of(GIT), Set.of(COMPUTING), Set.of())
                .plan(List.of(Kit.PYTHON), Set.of(), 0);
        assertEquals(Status.SAVED, partial.preview.get(GIT));
        assertEquals(Status.QUEUED, partial.preview.get(PYTHON));
        assertEquals(8_262_732L, partial.queuedBytes);
        assertEquals(0, partial.neededBytes);
    }

    @Test public void existingCartWinsEvenWhenOverBudgetAndAnEditAffectsBothKits() {
        BookPlanner planner = planner(Set.of(), Set.of(), Set.of(MAP, PYTHON));
        Plan over = planner.plan(List.of(Kit.PYTHON), Set.of(PYTHON), 10_000_000L);
        assertEquals(Set.of(MAP, PYTHON), over.cart);
        assertEquals(2_642_565_472L + 4_775_641L + 168_201L, over.neededBytes);
        assertEquals(0, over.additions);
        Plan edited = planner.plan(List.of(Kit.WEB, Kit.PYTHON), Set.of(GIT), Long.MAX_VALUE);
        assertEquals(Status.EXCLUDED, edited.preview.get(GIT));
        assertFalse(edited.cart.contains(GIT));
        assertTrue(edited.cart.contains(MAP));
        assertTrue(edited.cart.contains(SQLITE));
    }

    @Test public void expandsSubjectPicksOnceAndMakesRoomWhenATitleIsUnchecked() {
        String food = "Core/03-Food-and-Growing";
        String garden = food + "/gardenology.org_en_all_2026-09.zim";
        String cooking = food + "/zimgit-food-preparation_en_2025-04.zim";
        BookPlanner planner = planner(Set.of(cooking), Set.of(), Set.of(food, garden));
        long budget = 112_499_438L + 168_201L + 5_100_000L;
        Plan before = planner.plan(List.of(Kit.PYTHON), Set.of(), budget);
        assertEquals(Set.of(garden, PYTHON), before.cart);
        Plan after = planner.plan(List.of(Kit.PYTHON), Set.of(PYTHON), budget);
        assertEquals(List.of(garden, GIT, SQLITE), List.copyOf(after.cart));
        assertTrue(after.neededBytes <= budget);
    }

    @Test public void aChangedReleaseDoesNotSilentlySubstituteAnotherEdition() {
        index.remove(GIT);
        index.put(COMPUTING + "/devdocs_en_git_2027-01.zim", 100L);
        BookPlanner planner = planner(Set.of(), Set.of(), Set.of(GIT));
        assertTrue(planner.unknownSelection);
        Plan plan = planner.plan(List.of(Kit.PYTHON, Kit.WEB), Set.of(), Long.MAX_VALUE);
        assertEquals(1, plan.missing);
        assertEquals(Status.MISSING, plan.preview.get(GIT));
        assertEquals(5, plan.additions);
    }

    @Test public void onlyBlankMeansUnlimitedAndNoFractionalBytesAreRoundedUp() {
        assertEquals(Long.MAX_VALUE, BookPlanner.limitBytes(" "));
        assertEquals(0, BookPlanner.limitBytes("0"));
        assertEquals(1, BookPlanner.limitBytes(".000001"));
        assertEquals(25_500_000L, BookPlanner.limitBytes("२५.५"));
        for (String bad : List.of(".", "-1", "1e3", "0.0000009", "2.5.1", "9223372036855"))
            assertEquals(bad, -1, BookPlanner.limitBytes(bad));
    }
}
