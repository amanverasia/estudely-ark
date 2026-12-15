package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static cc.esdy.ark.RoomText.Label.*;

/** Browser routes under one session token. The catalogue is made from the sharing selection, never the manifest. */
final class ReadingRoom {
    private static final String MAP = "Core/05-Maps/Desktop-Map/";
    private final String base;
    private final Map<String, File> files;
    private final BookCatalog books;
    private final boolean mapAvailable;
    private final Map<String, Integer> numbers = new LinkedHashMap<>();
    private final ModuleCatalog subjects;
    private final RoomArchive.Opener opener;
    private final BooleanSupplier stopped;
    private final LinkedHashMap<File, RoomArchive> archives = new LinkedHashMap<>(4, 0.75f, true);

    ReadingRoom(String base, Map<String, File> files, Map<String, Long> sizes,
                RoomArchive.Opener opener, BooleanSupplier stopped) {
        this.base = base;
        this.files = files;
        this.opener = opener;
        this.stopped = stopped;
        mapAvailable = sizes.containsKey(MAP + "index.html") && sizes.containsKey(MAP + "india.pmtiles");
        if (!mapAvailable) {
            sizes = new LinkedHashMap<>(sizes);
            sizes.keySet().removeIf(name -> name.startsWith(MAP));
        }
        books = BookCatalog.build(sizes);
        subjects = ModuleCatalog.build(new ArrayList<>(sizes.keySet()), new ArrayList<>(sizes.values()));
        for (BookCatalog.Item book : books.items) numbers.put(book.id, numbers.size());
    }

    RoomResponse serve(RoomText t, String rel, String query, boolean head, boolean apk) throws IOException {
        if (rel.isEmpty() || rel.equals("view/START-HERE.html")) {
            String term = parameter(query, "q"), subject = parameter(query, "subject");
            return RoomPages.shelf(t, base, books.search(term, subject), numbers, subjects,
                    term, subject, files.keySet(), apk);
        }
        if (rel.startsWith("view/")) {
            String key = rel.substring(5);
            File file = files.get(key);
            if (PackServer.available(file)) {
                BookCatalog.Item book = books.find(key);
                if (book != null && book.isPdf()) return RoomResponse.file(file, "application/pdf", null, head);
                if (mapAvailable && key.startsWith(MAP)) {
                    String mime = PackWebClient.mime(key);
                    if (!mime.equals("text/html") || key.equals(MAP + "index.html"))
                        return RoomResponse.file(file, mime, null, head);
                }
            }
        }
        boolean search = rel.startsWith("find/");
        if (search || rel.startsWith("book/")) {
            int slash = rel.indexOf('/', 5);
            String number = slash < 0 ? rel.substring(5) : rel.substring(5, slash);
            if (number.matches("[0-9]{1,5}") && (!search || slash < 0)) {
                int n = Integer.parseInt(number);
                BookCatalog.Item book = n < books.items.size() ? books.items.get(n) : null;
                if (book != null && !book.isPdf() && !book.isMap()) {
                    File file = files.get(book.id);
                    if (PackServer.available(file)) {
                        String path = slash < 0 ? "" : rel.substring(slash + 1);
                        return archive(t, book, n, file, search, path, query, head);
                    }
                }
            }
        }
        return RoomResponse.text(404, t.get(NOT_SHARED));
    }

    /** Only catalogue and search forms treat '+' as a space; captured article paths/queries do not. */
    private static String parameter(String query, String name) throws IOException {
        if (query == null) return "";
        for (String part : query.split("&")) {
            if (!part.startsWith(name + "=")) continue;
            try {
                String value = URLDecoder.decode(part.substring(name.length() + 1), "UTF-8").trim();
                return value.substring(0, Math.min(120, value.length())).replaceAll("\\p{Cntrl}", " ");
            } catch (IllegalArgumentException badEscape) {
                return "";
            }
        }
        return "";
    }

    /**
     * Serialise native calls and page parsing on a phone-sized budget. Keep at most two warm archives.
     * Neither the archive lock nor any native handle is needed while writing to a slow client.
     */
    private synchronized RoomResponse archive(RoomText t, BookCatalog.Item book, int n, File file,
                                              boolean search, String path, String query, boolean head) {
        if (stopped.getAsBoolean()) return RoomResponse.text(503, t.get(BOOK_UNAVAILABLE));
        try {
            RoomArchive reader = archives.get(file);
            if (reader == null) {
                if (archives.size() >= 2) archives.remove(archives.keySet().iterator().next()).close();
                reader = opener.open(file);
                archives.put(file, reader);
            }
            if (search) {
                String term = parameter(query, "q");
                List<ZimSearch.Result> matches = term.isEmpty() ? new ArrayList<>() : reader.search(term, stopped);
                return RoomPages.results(t, base, n, book.title, term, matches);
            }
            RoomArchive.Resource resource = reader.read(path, query, head);
            if (resource != null) return RoomArticle.render(resource, base, n, book.title, t);
            return RoomPages.problem(404, t, base, n, book, NOT_SHARED);
        } catch (ZimEntryData.TooLargeException e) {
            return RoomPages.problem(413, t, base, n, book, PAGE_TOO_LARGE);
        } catch (Exception | LinkageError e) {
            return RoomPages.problem(503, t, base, n, book, BOOK_UNAVAILABLE);
        }
    }

    synchronized void close() {
        for (RoomArchive archive : archives.values()) archive.close();
        archives.clear();
    }

}
