package cc.esdy.ark;

import java.io.File;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A quick inventory, never a substitute for the engine's signed, full-file recheck. */
final class Readiness {
    static final String MAP = "Core/05-Maps/Desktop-Map";
    static final int RECHECK_DAYS = 30;
    private static final Pattern ARCHIVE = Pattern.compile("_([1-9]\\d{3}-\\d{2})\\.zim$");
    private static final Pattern CHAPTER = Pattern.compile(
            "/Hesperian/[^/]+-([1-9]\\d{3})/en_[^/]+_\\1_[^/]+\\.pdf$");

    enum MapState { NOT_SAVED, UNFINISHED, UNAVAILABLE, DAMAGED, AVAILABLE }
    enum Check { UNKNOWN, FUTURE, STALE, RECENT }
    enum Space { SHORT, LOW, OK }

    int selectedBooks, archives, pdfs, missingFiles, wholeSubjects, independentBooks;
    final List<ModuleCatalog.Module> books = new ArrayList<>();
    final Set<String> whole = new HashSet<>();
    MapState map;
    YearMonth oldestArchive, newestArchive;
    int oldestPdfYear, newestPdfYear, undated;

    /** Null storage means the card is missing or a move is in progress, not that files were lost. */
    Readiness(ModuleCatalog catalog, Map<String, Long> index, Set<String> selected, Set<String> verified,
              File pack) {
        selectedBooks = catalog.booksIn(selected).size();
        map = selected.contains(MAP) ? MapState.UNFINISHED : MapState.NOT_SAVED;
        if (pack == null) {
            if (selected.contains(MAP)) map = MapState.UNAVAILABLE;
            return;
        }

        Set<String> saved = LibrarySelection.sharing(selected, verified);
        if (saved.isEmpty()) return;
        for (ModuleCatalog.Module m : catalog.modules) if (saved.contains(m.id)) whole.add(m.id);
        // Visit each torrent path once, including the map's viewer, search index and fonts. A book
        // retained during an upgrade is readable independently, but cannot stand in for a subject.
        for (Map.Entry<String, Long> entry : index.entrySet()) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            String path = entry.getKey(), folder = ModuleCatalog.folderOf(path);
            boolean book = catalog.coversBook(saved, path);
            if (!book && (folder == null || !saved.contains(folder) || catalog.find(folder) == null)) continue;
            if (SubjectFiles.readable(pack, path, entry.getValue()) == null) {
                missingFiles++;
                whole.remove(folder);
            } else if (book) {
                books.add(catalog.find(path));
                if (!saved.contains(folder)) independentBooks++;
                recordEdition(path);
            }
        }
        wholeSubjects = whole.size();
        if (saved.contains(MAP)) map = whole.contains(MAP) ? MapState.AVAILABLE : MapState.DAMAGED;
    }

    int readableBooks() { return archives + pdfs; }
    int shareableItems() { return wholeSubjects + independentBooks; }

    /** manifest/candidates.tsv, protomaps_india_z14: the build date belongs only to this extract. */
    static LocalDate tileBuild(String signedHash) {
        return "17b8b24c6e72bf824e38123d66aa97c0f484fd774e894c8d2ad8c31a564e085d".equals(signedHash)
                ? LocalDate.of(2026, 11, 14) : null;
    }

    /** Only explicit edition labels count. Copy time, pack release and chapter numbers are not dates. */
    private void recordEdition(String path) {
        if (path.endsWith(".zim")) {
            archives++;
            Matcher match = ARCHIVE.matcher(path);
            if (match.find()) {
                try {
                    YearMonth month = YearMonth.parse(match.group(1));
                    if (oldestArchive == null || month.isBefore(oldestArchive)) oldestArchive = month;
                    if (newestArchive == null || month.isAfter(newestArchive)) newestArchive = month;
                    return;
                } catch (DateTimeException ignored) { } // e.g. 2026-13
            }
        } else {
            pdfs++;
            Matcher match = CHAPTER.matcher(path);
            if (match.find()) {
                int year = Integer.parseInt(match.group(1));
                if (oldestPdfYear == 0 || year < oldestPdfYear) oldestPdfYear = year;
                newestPdfYear = Math.max(newestPdfYear, year);
                return;
            }
        }
        undated++;
    }

    static Check lastCheck(long lastSuccess, long now) {
        if (lastSuccess <= 0) return Check.UNKNOWN;
        if (lastSuccess > now) return Check.FUTURE;
        return now - lastSuccess >= TimeUnit.DAYS.toMillis(RECHECK_DAYS) ? Check.STALE : Check.RECENT;
    }

    static Space space(long available, long remaining) {
        if (remaining > available) return Space.SHORT;
        return available - remaining < LibraryMover.MARGIN_BYTES ? Space.LOW : Space.OK;
    }

    /** A voice requiring a download is not available offline, even if the engine lists it. */
    static final class Voices {
        private static final Locale HINDI = Locale.forLanguageTag("hi-IN");
        boolean english, hindi;

        void include(Locale locale, boolean networkRequired, boolean notInstalled) {
            if (VoiceLanguage.rank(Locale.ENGLISH, locale, networkRequired, notInstalled, 0) >= 0) english = true;
            if (VoiceLanguage.rank(HINDI, locale, networkRequired, notInstalled, 0) >= 0) hindi = true;
        }
    }
}
