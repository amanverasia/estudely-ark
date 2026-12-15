package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** A place in a pack file. An attached PDF belongs to its ZIM entry, never to the temporary copy. */
final class Bookmark {
    static final int ARTICLE = -1;
    final String path, entry, title, archive;
    final int page; // zero-based, or ARTICLE
    private final long added;

    private Bookmark(String path, String entry, int page, String title, String archive, long added) {
        this.path = path;
        this.entry = entry;
        this.page = page;
        this.title = title;
        this.archive = archive;
        this.added = added;
    }

    static Bookmark of(String path, String entry, int page, String title, String archive) {
        return of(path, entry, page, title, archive, 0);
    }

    Bookmark atPage(int index) { return of(path, entry, index, title, archive); }

    private static Bookmark of(String path, String entry, int page, String title, String archive, long added) {
        if (!validPath(path) || entry == null || entry.indexOf('\0') >= 0 || entry.length() > 8192
                || page < ARTICLE || page == Integer.MAX_VALUE) return null;
        String name = path.toLowerCase(Locale.ROOT);
        if (entry.isEmpty() ? !name.endsWith(".pdf") || page == ARTICLE : !name.endsWith(".zim")) return null;
        String caption = label(title);
        if (caption.isEmpty()) caption = label(entry.isEmpty() ? new File(path).getName() : entry);
        return new Bookmark(path, entry, page, caption, label(archive), added);
    }

    private static String label(String text) {
        if (text == null) return "";
        // An archive supplies its own titles. Keep a long page title from filling the preferences.
        if (text.length() > 512) text = text.substring(0, Character.isHighSurrogate(text.charAt(511)) ? 511 : 512);
        return text.replaceAll("\\p{Cntrl}", " ").trim();
    }

    private static boolean validPath(String path) {
        if (path == null) return false;
        try {
            PackImport.validatePath(path, 1);
            return true;
        } catch (IOException invalid) { return false; }
    }

    static String relative(File pack, File file) {
        String prefix = pack.getAbsolutePath() + File.separator;
        String path = file.getAbsolutePath();
        if (!path.startsWith(prefix)) return null;
        String relative = path.substring(prefix.length());
        return validPath(relative) ? relative : null;
    }

    /** Never use raw entry names as filenames; different archives can also contain the same name. */
    static String cacheName(String archive, String entry) {
        return UUID.nameUUIDFromBytes((archive + '\0' + entry).getBytes(StandardCharsets.UTF_8)) + ".pdf";
    }

    // Keep opaque ZIM paths (including query strings) intact in XML preference keys. Titles are
    // display text, not identity: changing a title must not create a second bookmark for the same place.
    String key() {
        return Base64.getEncoder().encodeToString((page + "\t" + path + "\t" + entry).getBytes(StandardCharsets.UTF_8));
    }

    String value(long savedAt) { return savedAt + "\t" + title + "\t" + archive; }

    static List<Bookmark> read(Map<String, ?> saved) {
        List<Bookmark> all = new ArrayList<>();
        for (Map.Entry<String, ?> row : saved.entrySet()) {
            if (row.getKey().contains(":") || !(row.getValue() instanceof String)) continue;
            try {
                String key = new String(Base64.getDecoder().decode(row.getKey()), StandardCharsets.UTF_8);
                String[] location = key.split("\t", 3);
                String[] fields = ((String) row.getValue()).split("\t", -1);
                if (location.length != 3 || fields.length != 3) continue;
                Bookmark mark = of(location[1], location[2], Integer.parseInt(location[0]),
                        fields[1], fields[2], Long.parseLong(fields[0]));
                if (mark != null && mark.key().equals(row.getKey())) all.add(mark);
            } catch (IllegalArgumentException ignored) { /* Skip damaged rows independently. */ }
        }
        all.sort((a, b) -> Long.compare(b.added, a.added));
        return all;
    }
}
