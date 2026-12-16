package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** The portable subset of Ark's private stores. All book IDs are relative to the pack. */
final class PortableData {
    private static final String ATTACHMENT = "attachment/";
    private static final AppSettings.Limit[] READER_LIMITS = {
            AppSettings.Limit.PDF_CACHE_MIB, AppSettings.Limit.LIBRARY_RESULTS, AppSettings.Limit.ARCHIVE_RESULTS
    };
    final Map<String, String> marks = new LinkedHashMap<>(), notes = new LinkedHashMap<>();
    final Map<String, Set<String>> highlights = new LinkedHashMap<>();
    final Map<String, Set<String>> lists = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    final List<ReadingHistory.Entry> history = new ArrayList<>();
    final Map<String, Integer> pages = new LinkedHashMap<>();
    final Map<String, String> settings = new LinkedHashMap<>(), study = new LinkedHashMap<>();

    /** Also the entire set of library keys that replace and rollback may touch. */
    static Map<String, Object> libraryFields(Map<String, ?> saved) {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (String key : new String[]{ReadingHistory.KEY, "theme", "textZoom"})
            if (saved.containsKey(key)) fields.put(key, saved.get(key));
        for (AppSettings.Limit limit : READER_LIMITS)
            if (saved.containsKey(limit.key)) fields.put(limit.key, saved.get(limit.key));
        return fields;
    }

    static PortableData capture(File pack, File cache, Map<String, ?> saved, Map<String, ?> library,
                                Map<String, ?> pdf, Map<String, String> progress) throws IOException {
        PortableData data = new PortableData();
        // Unlike the shelf, an export must not silently skip a damaged or orphaned row.
        for (Map.Entry<String, ?> row : saved.entrySet()) {
            String key = row.getKey();
            Object value = row.getValue();
            if (key.startsWith(Bookmarks.LIST)) {
                String name = key.substring(Bookmarks.LIST.length());
                require(data.lists.put(name, strings(value)) == null);
            } else if (key.startsWith(Bookmarks.HIGHLIGHTS)) {
                data.highlights.put(key.substring(Bookmarks.HIGHLIGHTS.length()), strings(value));
            } else if (key.startsWith(Bookmarks.NOTE)) {
                require(value instanceof String);
                data.notes.put(key.substring(Bookmarks.NOTE.length()), (String) value);
            } else if (!key.contains(":")) {
                require(value instanceof String);
                data.marks.put(key, (String) value);
            }
        }
        for (Map.Entry<String, Object> field : libraryFields(library).entrySet()) {
            if (!ReadingHistory.KEY.equals(field.getKey()))
                data.settings.put(field.getKey(), field.getValue().toString());
        }
        Object recent = library.get(ReadingHistory.KEY);
        if (recent instanceof String) {
            for (ReadingHistory.Entry row : ReadingHistory.decode((String) recent)) {
                String path = Bookmark.relative(pack, new File(row.archivePath));
                if (path != null) data.history.add(withPath(row, path));
            }
        }
        // Attached PDFs have a stable UUID derived from archive + exact entry, or a legacy
        // sanitized leaf name claimed by PdfPositions.migrateAttachment on first open.
        String prefix = pack.getName() + "/";
        String attachments = new File(cache, "zim-pdf").getAbsolutePath() + "/";
        for (Map.Entry<String, Integer> row : PdfPositions.read(pdf, pack.getName()).entrySet()) {
            String key = row.getKey();
            if (key.startsWith(prefix)) data.pages.put(key.substring(prefix.length()), row.getValue());
            else if (key.startsWith(attachments))
                data.pages.put(ATTACHMENT + key.substring(attachments.length()), row.getValue());
        }
        data.study.putAll(progress);
        data.validate();
        return data;
    }

    private static Set<String> strings(Object raw) throws IOException {
        require(raw instanceof Set<?>);
        Set<String> result = new LinkedHashSet<>();
        for (Object item : (Set<?>) raw) {
            require(item instanceof String);
            result.add((String) item);
        }
        return result;
    }

    private static ReadingHistory.Entry withPath(ReadingHistory.Entry row, String path) {
        return new ReadingHistory.Entry(row.updatedAt, path, row.archiveTitle, row.entryPath, row.title);
    }

    Map<String, Object> bookmarkValues() {
        Map<String, Object> out = new LinkedHashMap<>(marks);
        notes.forEach((id, note) -> out.put(Bookmarks.NOTE + id, note));
        highlights.forEach((id, hits) -> out.put(Bookmarks.HIGHLIGHTS + id, hits));
        lists.forEach((name, members) -> out.put(Bookmarks.LIST + name, members));
        return out;
    }

    Map<String, Object> libraryValues(File pack) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> row : settings.entrySet())
            out.put(row.getKey(), setting(row.getKey(), row.getValue()));
        List<ReadingHistory.Entry> rows = new ArrayList<>();
        for (ReadingHistory.Entry row : history)
            rows.add(withPath(row, new File(pack, row.archivePath).getAbsolutePath()));
        if (!rows.isEmpty()) out.put(ReadingHistory.KEY, ReadingHistory.encode(rows));
        return out;
    }

    Map<String, Object> pdfValues(File pack, File cache) {
        Map<String, Integer> local = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> row : pages.entrySet()) {
            String id = row.getKey();
            String key = id.startsWith(ATTACHMENT)
                    ? new File(new File(cache, "zim-pdf"), id.substring(ATTACHMENT.length())).getAbsolutePath()
                    : pack.getName() + "/" + id;
            local.put(key, row.getValue());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (!local.isEmpty()) out.put(PdfPositions.RECENT, PdfPositions.remember(local, "", 0));
        return out;
    }

    /** Merge into a fresh snapshot. Local notes, page positions and explicit UI choices win ties. */
    static PortableData merge(PortableData local, PortableData incoming) throws IOException {
        PortableData out = new PortableData();
        for (PortableData source : new PortableData[]{local, incoming}) {
            source.marks.forEach(out.marks::putIfAbsent);
            source.notes.forEach(out.notes::putIfAbsent);
            source.settings.forEach(out.settings::putIfAbsent);
            union(out.lists, source.lists);
            union(out.highlights, source.highlights);
            out.history.addAll(source.history);
            for (Map.Entry<String, Integer> row : source.pages.entrySet()) {
                if (out.pages.size() == PdfPositions.MAX) break;
                out.pages.putIfAbsent(row.getKey(), row.getValue());
            }
        }
        out.history.sort((a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        Set<String> seen = new HashSet<>();
        out.history.removeIf(row -> seen.size() == ReadingHistory.MAX || !seen.add(row.archivePath));
        out.study.putAll(StudyDeck.restore(local.study, incoming.study, false));
        out.validate();
        PortableFile.checkSize(out);
        return out;
    }

    private static void union(Map<String, Set<String>> target, Map<String, Set<String>> source) {
        source.forEach((key, values) -> target.computeIfAbsent(key, k -> new LinkedHashSet<>()).addAll(values));
    }

    static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Invalid Ark personal data");
    }

    private static Object setting(String key, String value) throws IOException {
        if ("theme".equals(key)) {
            require(AppSettings.SYSTEM.equals(value) || AppSettings.LIGHT.equals(value) || AppSettings.DARK.equals(value));
            return value;
        }
        int[] choices = "textZoom".equals(key) ? AppSettings.TEXT_ZOOMS : null;
        for (AppSettings.Limit limit : READER_LIMITS) if (limit.key.equals(key)) choices = limit.choices;
        if (choices != null) for (int choice : choices) if (String.valueOf(choice).equals(value)) return choice;
        throw new IOException("Unknown reader setting");
    }

    private static void book(String id) throws IOException {
        PackImport.validatePath(id, 1);
        // A book can have disappeared from this edition's catalogue. It is never opened
        // through these paths directly; the reader still requires a verified catalogue ID.
        require((id.startsWith("Core/") || id.startsWith("Extras/")) && !id.startsWith("Core/05-Maps/")
                && (id.endsWith(".zim") || id.endsWith(".pdf")));
        text(id, 1024, false);
    }

    private static void text(String value, int max, boolean multiline) throws IOException {
        require(validText(value, max, multiline));
    }

    static boolean validText(String value, int max, boolean multiline) {
        if (value.length() > max) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 0xfffe || (c < ' ' && c != '\t' && !(multiline && c == '\n'))) return false;
        }
        return StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }

    static boolean canSave(Bookmark mark) {
        try {
            book(mark.path);
            return validText(mark.value(0), 1050, false) && StandardCharsets.UTF_8.newEncoder().canEncode(mark.entry);
        } catch (IOException invalid) { return false; }
    }

    /** Reject a damaged record or dangling reference instead of partially restoring a file. */
    void validate() throws IOException {
        for (String value : marks.values()) require(value.length() <= 1050);
        List<Bookmark> decoded = Bookmark.read(marks);
        require(decoded.size() == marks.size());
        for (Bookmark mark : decoded) {
            book(mark.path);
            String value = marks.get(mark.key());
            long time = Long.parseLong(value.substring(0, value.indexOf('\t'))); // Parsed by Bookmark.read.
            require(time >= 0 && value.equals(mark.value(time)));
            text(value, 1050, false);
        }
        require(marks.keySet().containsAll(notes.keySet()) && marks.keySet().containsAll(highlights.keySet()));
        for (String note : notes.values()) {
            text(note, Bookmarks.MAX_NOTE, true);
            require(!note.trim().isEmpty());
        }
        for (Set<String> hits : highlights.values())
            require(!hits.isEmpty() && hits.size() <= Highlight.MAX_PER_PLACE && Highlight.read(hits).size() == hits.size());
        for (Map.Entry<String, Set<String>> list : lists.entrySet()) {
            text(list.getKey(), Bookmarks.MAX_NAME, false);
            require(Bookmarks.validName(list.getKey()) && marks.keySet().containsAll(list.getValue()));
        }
        require(history.size() <= ReadingHistory.MAX && pages.size() <= PdfPositions.MAX);
        Set<String> archives = new HashSet<>();
        for (ReadingHistory.Entry row : history) {
            book(row.archivePath);
            require(row.archivePath.endsWith(".zim") && archives.add(row.archivePath) && row.updatedAt >= 0);
            text(row.archiveTitle, 8192, false);
            text(row.title, 8192, false);
            text(row.entryPath, 8192, false);
            require(!row.entryPath.isEmpty() && row.entryPath.equals(row.entryPath.trim()));
        }
        for (Map.Entry<String, Integer> row : pages.entrySet()) {
            String id = row.getKey();
            require(row.getValue() > 0 && row.getValue() < Integer.MAX_VALUE);
            if (id.startsWith(ATTACHMENT)) {
                String name = id.substring(ATTACHMENT.length());
                require(name.matches("[A-Za-z0-9._-]{1,255}") && !name.equals(".") && !name.equals(".."));
            } else {
                book(id);
                require(id.endsWith(".pdf"));
            }
        }
        for (Map.Entry<String, String> row : settings.entrySet()) setting(row.getKey(), row.getValue());
        StudyBackup.validate(study);
    }

    /** A card may outlive the bookmark from which it was made. */
    Set<String> referencedBooks() throws IOException {
        Set<String> books = new LinkedHashSet<>();
        for (Bookmark mark : Bookmark.read(marks)) books.add(mark.path);
        for (ReadingHistory.Entry row : history) books.add(row.archivePath);
        for (String id : pages.keySet()) if (!id.startsWith(ATTACHMENT)) books.add(id);
        for (StudyCard card : StudyDeck.read(study).cards.values()) books.add(card.source.path);
        return books;
    }

    int attachments() {
        int count = 0;
        for (String id : pages.keySet()) if (id.startsWith(ATTACHMENT)) count++;
        return count;
    }
}
