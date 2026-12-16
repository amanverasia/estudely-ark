package cc.esdy.ark;

import android.content.Context;
import android.content.Intent;

import org.kiwix.libzim.Archive;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Worker side of Quick Find. Only the catalogue is reusable: storage and saved files can change. */
final class LibrarySearch {
    private static final int PER_ARCHIVE = 8;
    private BookCatalog catalogue;

    interface Results {
        void titles(List<ModuleCatalog.Module> books);
        void progress(int current, int count);
        void group(String book, String title, List<ZimSearch.Result> rows);
        void finished(int articles, int archives, boolean unavailable);
    }

    /** A result may outlive a storage move. Resolve the current file only when the user opens it. */
    static Intent reader(Context context, String book, String entry) {
        if (entry == null || entry.isEmpty()) return null;
        File file = LibraryEngine.get(context).readableBook(book);
        // Exact-place mode refuses a missing entry instead of silently opening the home page.
        return file == null ? null : new Intent(context, ZimActivity.class)
                .putExtra("path", file.getAbsolutePath()).putExtra("entry", entry).putExtra("bookmark", true);
    }

    void search(Context context, LibrarySearchWork.Request request, String text, Results results) {
        LibraryEngine engine = LibraryEngine.get(context);
        if (!engine.storageAvailable()) {
            request.post(() -> results.finished(0, 0, true));
            return;
        }
        File pack = engine.packDir();
        Set<String> verified = engine.verified();
        if (catalogue == null) catalogue = BookCatalog.build(engine.torrentIndex());
        boolean missing = false;
        List<ModuleCatalog.Module> sources = new ArrayList<>();
        Set<String> readable = new java.util.HashSet<>();
        for (ModuleCatalog.Module book : engine.catalog.booksIn(verified)) {
            if (request.isCancelled()) return;
            if (SubjectFiles.readable(pack, book.id, book.bytes) == null) { missing = true; continue; }
            readable.add(book.id);
            if (book.id.endsWith(".zim")) sources.add(book);
        }
        List<ModuleCatalog.Module> titles = new ArrayList<>();
        for (BookCatalog.Item match : catalogue.search(text, null)) {
            if (readable.contains(match.id)) titles.add(engine.catalog.find(match.id));
        }
        request.post(() -> results.titles(titles));

        BookCatalog.Query query = new BookCatalog.Query(text);
        List<ModuleCatalog.Module> extra = new ArrayList<>();
        int total = 0, matches = 0;
        int max = AppSettings.Limit.LIBRARY_RESULTS.get(context);
        for (int i = 0; i < sources.size(); i++) {
            if (request.isCancelled()) return;
            ModuleCatalog.Module book = sources.get(i);
            File file = new File(pack, book.id);
            if (total >= max) {
                // The article limit doesn't cap book matches. Only read metadata on a cache miss.
                if (!titles.contains(book)) {
                    ModuleActivity.loadTitle(file);
                    if (query.matchesTitle(ModuleActivity.displayName(file))) extra.add(book);
                }
                continue;
            }
            int position = i + 1;
            request.post(() -> results.progress(position, sources.size()));
            List<ZimSearch.Result> rows = new ArrayList<>();
            Archive archive = null;
            try {
                archive = ZimArchives.open(file);
                if (request.isCancelled()) return;
                ModuleActivity.loadTitle(file, archive);
                if (!titles.contains(book) && query.matchesTitle(ModuleActivity.displayName(file))) extra.add(book);
                int limit = Math.min(PER_ARCHIVE, max - total);
                for (ZimSearch.Result row : ZimSearch.find(archive, text, limit, request::isCancelled)) {
                    // Embedded PDFs require extraction in the archive reader.
                    if (!row.pdf && row.path != null && !row.path.isEmpty()) rows.add(row);
                }
            } catch (Exception | StackOverflowError e) {
                missing = true;
                android.util.Log.w("EstudelyArk", "library search skipped an archive", e);
            } finally {
                if (archive != null) archive.dispose();
            }
            if (request.isCancelled() || rows.isEmpty()) continue;
            String title = ModuleActivity.displayName(file);
            total += rows.size();
            matches++;
            request.post(() -> results.group(book.id, title, rows));
        }
        if (!extra.isEmpty()) request.post(() -> results.titles(extra));
        int articles = total, archives = matches;
        boolean unavailable = missing || !engine.storageAvailable() || !pack.equals(engine.packDir());
        request.post(() -> results.finished(articles, archives, unavailable));
    }
}
