package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReadinessTest {
    private static final String SUBJECT = "Core/02-Health-and-Sanitation";
    private static final String BOOK = SUBJECT + "/water_2024-08.zim";
    private static final String PDF = SUBJECT + "/OpenStax/Nursing.pdf";
    private final Map<String, Long> index = new LinkedHashMap<>();
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private Path save(String path) throws IOException {
        index.put(path, 3L);
        Path file = temp.getRoot().toPath().resolve(path);
        Files.createDirectories(file.getParent());
        return Files.write(file, new byte[]{1, 2, 3});
    }

    private Readiness scan(Set<String> selected, Set<String> verified, File pack) {
        ModuleCatalog catalog = ModuleCatalog.build(new ArrayList<>(index.keySet()), new ArrayList<>(index.values()));
        return new Readiness(catalog, index, selected, verified, pack);
    }

    @Test public void queuedUpgradeKeepsTheVerifiedBookButNotOtherFullSizeFiles() throws IOException {
        save(BOOK);
        save(PDF);
        String old = "Extras/iFixit/old.zim";
        save(old);
        Set<String> selection = Set.of(SUBJECT, BOOK);
        Readiness pending = scan(selection, Set.of(BOOK, old), temp.getRoot());
        assertEquals(2, pending.selectedBooks);
        assertEquals(1, pending.archives);
        assertEquals(0, pending.pdfs);
        assertEquals(0, pending.wholeSubjects);
        assertEquals(1, pending.shareableItems());
        assertEquals(0, pending.missingFiles);
        assertEquals(Readiness.MapState.NOT_SAVED, pending.map);

        Readiness complete = scan(selection, selection, temp.getRoot());
        assertEquals(2, complete.readableBooks());
        assertEquals(1, complete.wholeSubjects);
        assertEquals(1, complete.shareableItems());
    }

    @Test public void damagedSubjectKeepsReadableBooksButCannotBeSharedAsComplete() throws IOException {
        Path valid = save(BOOK);
        Files.write(save(PDF), new byte[]{9});
        Path replaced = save(SUBJECT + "/link.zim");
        Files.delete(replaced);
        Files.createSymbolicLink(replaced, valid);
        Files.delete(save(SUBJECT + "/gone.zim"));
        Readiness files = scan(Set.of(SUBJECT), Set.of(SUBJECT), temp.getRoot());
        assertEquals(4, files.selectedBooks);
        assertEquals(1, files.readableBooks());
        assertEquals(1, files.books.size());
        assertEquals(BOOK, files.books.get(0).id);
        assertTrue(files.whole.isEmpty());
        assertEquals(3, files.missingFiles);
        assertEquals(0, files.shareableItems());
    }

    @Test public void aMissingStandaloneBookCanBeRepairedWithoutChangingVerification() throws IOException {
        save(BOOK);
        Path file = save(PDF);
        Set<String> verified = Set.of(BOOK, PDF);
        Files.delete(file);
        Readiness missing = scan(verified, verified, temp.getRoot());
        assertEquals(1, missing.missingFiles);
        assertEquals(1, missing.books.size());
        assertEquals(BOOK, missing.books.get(0).id);
        save(PDF);
        assertEquals(2, scan(verified, verified, temp.getRoot()).books.size());
    }

    @Test public void mapNeedsVerificationAndEveryViewerAsset() throws IOException {
        String map = Readiness.MAP;
        save(map + "/index.html");
        save(map + "/india.pmtiles");
        save(map + "/places.tsv");
        Path font = save(map + "/fonts/labels.pbf");
        Set<String> selected = Set.of(map);
        assertEquals(Readiness.MapState.UNFINISHED, scan(selected, Set.of(), temp.getRoot()).map);
        Readiness ready = scan(selected, selected, temp.getRoot());
        assertEquals(Readiness.MapState.AVAILABLE, ready.map);
        assertEquals(0, ready.readableBooks());
        assertEquals(1, ready.shareableItems());
        Files.move(font, font.resolveSibling("labels.pbf.part"));
        Readiness partial = scan(selected, selected, temp.getRoot());
        assertEquals(Readiness.MapState.DAMAGED, partial.map);
        assertEquals(0, partial.shareableItems());
    }

    @Test public void mapBuildDateDoesNotFollowTheFilenameIntoAnotherEdition() throws IOException {
        String digest = null;
        try (InputStream in = getClass().getResourceAsStream("/MANIFEST.tsv")) {
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n"))
                if (line.startsWith(Readiness.MAP + "/india.pmtiles\t")) digest = line.split("\t")[2];
        }
        assertEquals(LocalDate.of(2026, 11, 14), Readiness.tileBuild(digest));
        assertNull(Readiness.tileBuild("a".repeat(64)));
        assertNull(Readiness.tileBuild(null));
    }

    @Test public void disconnectedCardDoesNotLookLikeCorruptionOrAnAvailableCopy() throws IOException {
        save(BOOK);
        save(Readiness.MAP + "/index.html");
        Set<String> saved = Set.of(BOOK, Readiness.MAP);
        Readiness files = scan(saved, saved, null);
        assertEquals(Readiness.MapState.UNAVAILABLE, files.map);
        assertEquals(0, files.readableBooks());
        assertEquals(0, files.missingFiles);
        assertEquals(0, files.shareableItems());
        assertNull(files.oldestArchive);
    }

    @Test public void datesUseOnlyExplicitEditionsOfReadableContent() throws IOException {
        save(SUBJECT + "/medicine_2026-09.zim");
        save(BOOK);
        save(SUBJECT + "/broken_2026-13.zim");
        Files.delete(save(SUBJECT + "/missing_2001-02.zim"));
        save(SUBJECT + "/Hesperian/Health-2012/en_cgeh_2012_01.pdf");
        save(SUBJECT + "/Hesperian/Midwives-2026/en_midw_2026_11.pdf");
        save(SUBJECT + "/Hesperian/Conflict-2026/en_abc_2010_01.pdf");
        save(PDF);
        Readiness books = scan(Set.of(SUBJECT), Set.of(SUBJECT), temp.getRoot());
        assertEquals(YearMonth.of(2024, 8), books.oldestArchive);
        assertEquals(YearMonth.of(2026, 9), books.newestArchive);
        assertEquals(2012, books.oldestPdfYear);
        assertEquals(2026, books.newestPdfYear);
        assertEquals(3, books.undated);
    }

    @Test public void unknownOrFutureCheckIsNeverFresh() {
        long now = TimeUnit.DAYS.toMillis(100);
        assertEquals(Readiness.Check.UNKNOWN, Readiness.lastCheck(0, now));
        assertEquals(Readiness.Check.FUTURE, Readiness.lastCheck(now + 1, now));
        assertEquals(Readiness.Check.STALE, Readiness.lastCheck(now - TimeUnit.DAYS.toMillis(30), now));
        assertEquals(Readiness.Check.RECENT, Readiness.lastCheck(now - TimeUnit.DAYS.toMillis(29), now));
    }

    @Test public void lowSpaceIncludesTheQueueAndLargeDownloads() {
        long queued = 3_570_695_757L;
        assertEquals(Readiness.Space.SHORT, Readiness.space(queued - 1, queued));
        assertEquals(Readiness.Space.LOW, Readiness.space(queued, queued));
        assertEquals(Readiness.Space.LOW, Readiness.space(0, 0));
        assertEquals(Readiness.Space.OK, Readiness.space(queued + LibraryMover.MARGIN_BYTES, queued));
    }

    @Test public void onlyInstalledMatchingOfflineVoicesCount() {
        Readiness.Voices found = new Readiness.Voices();
        Locale hindi = Locale.forLanguageTag("hi-IN");
        found.include(Locale.US, true, false);
        found.include(hindi, false, true);
        found.include(Locale.FRANCE, false, false);
        assertFalse(found.english);
        assertFalse(found.hindi);
        found.include(Locale.UK, false, false);
        assertTrue(found.english);
        assertFalse(found.hindi);
        found.include(hindi, false, false);
        assertTrue(found.hindi);
    }
}
