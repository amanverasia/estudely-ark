package cc.esdy.ark;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.kiwix.libzim.Archive;
import org.kiwix.libzim.Entry;
import org.kiwix.libzim.Query;
import org.kiwix.libzim.Search;
import org.kiwix.libzim.SearchIterator;
import org.kiwix.libzim.Searcher;
import org.kiwix.libzim.SuggestionItem;
import org.kiwix.libzim.SuggestionIterator;
import org.kiwix.libzim.SuggestionSearch;
import org.kiwix.libzim.SuggestionSearcher;

/**
 * Searches one ZIM archive: full text first, then title suggestions when the archive has no matches or no
 * full-text index. Shared by the single-archive reader and the library-wide search screen.
 */
final class ZimSearch {
    static final class Result {
        final String title, path;
        final boolean pdf;

        Result(String title, String path, boolean pdf) {
            this.title = title;
            this.path = path;
            this.pdf = pdf;
        }
    }

    private ZimSearch() {}

    /** Native calls must finish before disposal. Check for cancellation between calls, including within a page. */
    static List<Result> find(Archive a, String text, int limit, BooleanSupplier cancelled) {
        List<Result> found = new ArrayList<>();
        if (limit <= 0 || cancelled.getAsBoolean()) return found;
        try {
            if (a.hasFulltextIndex() && !cancelled.getAsBoolean()) {
                Searcher searcher = null;
                Query q = null;
                Search s = null;
                SearchIterator it = null;
                try {
                    searcher = new Searcher(a);
                    q = new Query(text);
                    if (cancelled.getAsBoolean()) return found;
                    s = searcher.search(q);
                    if (cancelled.getAsBoolean()) return found;
                    it = s.getResults(0, limit);
                    while (!cancelled.getAsBoolean() && it.hasNext()) {
                        try {
                            // libzim's Java SearchIterator.next() returns the current Entry and advances to the next one;
                            // reading from the iterator itself afterwards would skip the first match and throw on the last.
                            Entry entry = it.next();
                            if (entry == null || cancelled.getAsBoolean()) break;
                            String entryPath = entry.getPath();
                            String entryTitle = entry.getTitle();
                            if (entryTitle == null || entryTitle.isEmpty()) entryTitle = entryPath;
                            found.add(new Result(entryTitle, entryPath, ZimWebClient.isPdf(a, entryPath)));
                        } catch (Exception end) {
                            android.util.Log.w("EstudelyArk", "full-text results ended early", end);
                            break;
                        }
                    }
                } catch (Exception e) {
                    android.util.Log.w("EstudelyArk", "full-text search failed", e);
                } finally {
                    if (it != null) it.dispose();
                    if (s != null) s.dispose();
                    if (q != null) q.dispose();
                    if (searcher != null) searcher.dispose();
                }
            }
            if (found.isEmpty() && !cancelled.getAsBoolean()) { // fall back to title suggestions
                SuggestionSearcher searcher = null;
                SuggestionSearch s = null;
                SuggestionIterator it = null;
                try {
                    searcher = new SuggestionSearcher(a);
                    if (cancelled.getAsBoolean()) return found;
                    s = searcher.suggest(text);
                    if (cancelled.getAsBoolean()) return found;
                    it = s.getResults(0, limit);
                    while (!cancelled.getAsBoolean() && it.hasNext()) {
                        try {
                            SuggestionItem item = it.next();
                            if (item == null || cancelled.getAsBoolean()) break;
                            found.add(new Result(item.getTitle(), item.getPath(), ZimWebClient.isPdf(a, item.getPath())));
                        } catch (Exception end) {
                            android.util.Log.w("EstudelyArk", "suggestions ended early", end);
                            break;
                        }
                    }
                } catch (Exception e) {
                    android.util.Log.w("EstudelyArk", "suggestion search failed", e);
                } finally {
                    if (it != null) it.dispose();
                    if (s != null) s.dispose();
                    if (searcher != null) searcher.dispose();
                }
            }
        } catch (Exception e) {
            android.util.Log.w("EstudelyArk", "search failed", e);
        }
        if (cancelled.getAsBoolean()) found.clear();
        return found;
    }
}
