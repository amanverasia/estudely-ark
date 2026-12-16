package cc.esdy.ark;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import com.tom_roush.pdfbox.pdmodel.PDDocument;

import org.kiwix.libzim.Archive;
import org.kiwix.libzim.Item;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** All calls, including resolution of a citation after an SD-card move, run on the search worker. */
final class AskLibrary {
    private static final int MAX_MS = 12_000, PER_ARCHIVE = 4, MAX_ARTICLE_BYTES = 1 << 20;

    static final class Result {
        final Map<String, String> books = new LinkedHashMap<>();
        final List<AskEvidence.Hit> hits = new ArrayList<>();
        int articles, pages, error;
        boolean timedOut;

        /** Scope by verified catalogue ID before any file probes. In all-books mode, missing
         * chapters must not consume slots in the bounded plan. */
        void select(ModuleCatalog catalog, Set<String> verified, String focus,
                    Predicate<ModuleCatalog.Module> readable, BooleanSupplier stop) {
            List<ModuleCatalog.Module> saved;
            if (focus == null) saved = catalog.booksIn(verified);
            else if (catalog.coversBook(verified, focus)) saved = Collections.singletonList(catalog.find(focus));
            else {
                error = R.string.ask_unavailable;
                return;
            }
            for (ModuleCatalog.Module book : saved) {
                if (stop.getAsBoolean()) return;
                if (readable.test(book)) books.put(book.id, BookCatalog.title(book.id));
            }
            if (!stop.getAsBoolean() && books.isEmpty())
                error = saved.isEmpty() ? R.string.ask_empty : R.string.ask_unavailable;
        }

        // A cooperative deadline can expire in a file probe or native call, even the very last one.
        // Keep any completed, revalidated passages rather than turning a partial answer into an error.
        void finish(boolean readable, boolean expired) {
            timedOut = expired;
            if (timedOut && hits.isEmpty()) error = R.string.ask_timeout;
            else if (!readable) error = R.string.ask_unavailable;
        }
    }

    private AskLibrary() {}

    static Result search(Context context, String question, String focus, BooleanSupplier cancelled) {
        Result result = new Result();
        long deadline = SystemClock.elapsedRealtime() + MAX_MS;
        AskEvidence evidence = new AskEvidence(question);
        if (evidence.query.isEmpty()) {
            result.error = R.string.ask_prompt;
            return result;
        }
        LibraryEngine engine = LibraryEngine.get(context);
        File pack = engine.packDir();
        if (!engine.storageAvailable()) {
            result.error = R.string.ask_unavailable;
            return result;
        }
        BooleanSupplier stop = () -> cancelled.getAsBoolean() || engine.isMoving() || SystemClock.elapsedRealtime() >= deadline;
        result.select(engine.catalog, engine.verified(), focus,
                book -> SubjectFiles.readable(pack, book.id, book.bytes) != null, stop);
        if (result.error != 0 || cancelled.getAsBoolean()) return result;
        if (SystemClock.elapsedRealtime() >= deadline) {
            result.finish(false, true);
            return result;
        }
        AskPlan plan = new AskPlan(result.books, focus, evidence);
        boolean readable = false;
        for (String path : plan.books) {
            if (stop.getAsBoolean() || !pack.equals(engine.packDir())) break;
            File file = engine.readableBook(path);
            if (file == null || stop.getAsBoolean()) continue;
            readable = true;
            try {
                if (path.endsWith(".zim")) {
                    readArchive(file, path, evidence, result, stop);
                } else {
                    try (PDDocument document = PdfReading.open(context, file)) {
                        readPdf(document, path, plan.pagesPerPdf, evidence, result, stop);
                    }
                }
            } catch (Exception | StackOverflowError ignored) {
                // A missing index, broken outline or unreadable book must not hide other sources.
            }
        }
        if (cancelled.getAsBoolean()) return result;
        if (!pack.equals(engine.packDir()) || !engine.storageAvailable())
            result.error = R.string.ask_unavailable;
        else {
            for (AskEvidence.Hit hit : evidence.hits) {
                if (cancelled.getAsBoolean()) return result;
                if (engine.readableBook(hit.book) != null) result.hits.add(hit);
            }
            result.finish(readable, SystemClock.elapsedRealtime() >= deadline);
        }
        return result;
    }

    private static void readArchive(File file, String path, AskEvidence evidence, Result result,
                                    BooleanSupplier stop) throws Exception {
        Archive archive = ZimArchives.open(file);
        try {
            List<ZimSearch.Result> rows = ZimSearch.find(archive, evidence.query, PER_ARCHIVE * 3, stop);
            if (rows.isEmpty() && !stop.getAsBoolean() && !evidence.anchor.equals(evidence.query))
                rows = ZimSearch.find(archive, evidence.anchor, PER_ARCHIVE, stop);
            rows.sort(java.util.Comparator.comparing(row -> !evidence.exactTopic(row.path)));
            for (ZimSearch.Result row : rows.subList(0, Math.min(PER_ARCHIVE, rows.size()))) {
                if (stop.getAsBoolean()) break;
                if (row.pdf || row.path == null || row.path.isEmpty() || row.path.length() > 8192) continue;
                try {
                    Item item = archive.getEntryByPath(row.path).getItem(true);
                    String mime = item.getMimetype();
                    String type = mime.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
                    boolean html = type.equals("text/html") || type.equals("application/xhtml+xml");
                    if (!html && !type.equals("text/plain")) continue;
                    byte[] data = ZimEntryData.readBuffered(item, item.getSize(), MAX_ARTICLE_BYTES);
                    if (stop.getAsBoolean()) break;
                    String charset = ZimWebClient.responseCharset(mime, type);
                    String text = new String(data, charset == null ? StandardCharsets.UTF_8 : Charset.forName(charset));
                    if (html) text = AskHtml.text(text, stop);
                    String title = row.title == null || row.title.isEmpty() ? row.path : row.title;
                    result.articles++;
                    evidence.offer(path, row.path, title.substring(0, Math.min(512, title.length())), -1, text, stop);
                } catch (Exception ignored) {
                    // For example, a large entry refused before the JNI copy.
                }
            }
        } finally {
            archive.dispose();
        }
    }

    private static void readPdf(PDDocument document, String path, int budget, AskEvidence evidence,
                                Result result, BooleanSupplier stop) throws Exception {
        if (stop.getAsBoolean() || !document.getCurrentAccessPermission().canExtractContent()) return;
        int count = document.getNumberOfPages();
        List<Integer> chapters = new ArrayList<>();
        if (count > budget && count <= 2048 && !stop.getAsBoolean()) {
            try {
                for (PdfReading.Chapter chapter : PdfReading.outline(document)) {
                    if (stop.getAsBoolean()) return;
                    if (evidence.titleScore(chapter.title) > 0) chapters.add(chapter.page);
                }
            } catch (RuntimeException ignored) { /* No usable outline; sample the pages directly. */ }
        }
        for (int page : AskPlan.pages(count, budget, chapters)) {
            if (stop.getAsBoolean()) return;
            try {
                String text = PdfReading.text(document, page);
                result.pages++;
                evidence.offer(path, "", result.books.get(path), page, text, stop);
            } catch (IOException ignored) { /* One unreadable page need not hide the next one. */ }
        }
    }

    static Intent reader(Context context, AskEvidence.Hit hit) {
        if (hit.page < 0) return LibrarySearch.reader(context, hit.book, hit.entry);
        File file = LibraryEngine.get(context).readableBook(hit.book);
        if (file == null) return null;
        return new Intent(context, PdfActivity.class).putExtra("path", file.getAbsolutePath())
                .putExtra(PdfActivity.BOOKMARK_PAGE, hit.page);
    }
}
