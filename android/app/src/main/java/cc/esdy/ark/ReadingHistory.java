package cc.esdy.ark;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * The last article read in each archive, newest first. Stored as plain text in the library preferences so the
 * bookshelf can offer a "Continue reading" row without opening every archive at startup.
 *
 * One entry per line, fields separated by unit separators. ZIM entry paths and titles cannot contain control
 * characters, so this needs no quoting. Kept small (at most {@link #MAX} archives).
 */
final class ReadingHistory {
    static final class Entry {
        final long updatedAt;
        final String archivePath, archiveTitle, entryPath, title;

        Entry(long updatedAt, String archivePath, String archiveTitle, String entryPath, String title) {
            this.updatedAt = updatedAt;
            this.archivePath = archivePath;
            this.archiveTitle = archiveTitle;
            this.entryPath = entryPath;
            this.title = title;
        }
    }

    private static final int MAX = 20;
    private static final char FIELD = '\u001f';
    private static final char ROW = '\u001e';

    private ReadingHistory() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("library", Context.MODE_PRIVATE);
    }

    /** Moves this archive to the front and remembers the article on screen. */
    static synchronized void record(Context c, String archivePath, String archiveTitle, String entryPath, String title) {
        if (archivePath == null || entryPath == null || entryPath.isEmpty()) return;
        List<Entry> all = decode(prefs(c).getString("reading.history", ""));
        all.removeIf(e -> e.archivePath.equals(archivePath));
        all.add(0, new Entry(System.currentTimeMillis(), archivePath, clean(archiveTitle), entryPath, clean(title)));
        while (all.size() > MAX) all.remove(all.size() - 1);
        prefs(c).edit().putString("reading.history", encode(all)).apply();
    }

    /** Newest first. Stale entries whose archive no longer exists are skipped. */
    static synchronized List<Entry> recent(Context c, int limit) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : decode(prefs(c).getString("reading.history", ""))) {
            if (out.size() >= limit) break;
            if (new File(e.archivePath).isFile()) out.add(e);
        }
        return out;
    }

    /** Cheap change token for the bookshelf: changes whenever an article is recorded. */
    static synchronized String key(Context c) {
        List<Entry> all = decode(prefs(c).getString("reading.history", ""));
        return all.isEmpty() ? "" : all.get(0).updatedAt + "|" + all.size();
    }

    /** The last article read in this archive, or null. */
    static synchronized Entry last(Context c, String archivePath) {
        for (Entry e : decode(prefs(c).getString("reading.history", "")))
            if (e.archivePath.equals(archivePath)) return e;
        return null;
    }

    /** After the library moves, point saved history at the new pack location. */
    static synchronized void rewriteRoot(Context c, String oldPackDir, String newPackDir) {
        List<Entry> all = decode(prefs(c).getString("reading.history", ""));
        String oldPrefix = oldPackDir.endsWith("/") ? oldPackDir : oldPackDir + "/";
        String newPrefix = newPackDir.endsWith("/") ? newPackDir : newPackDir + "/";
        boolean changed = false;
        List<Entry> out = new ArrayList<>(all.size());
        for (Entry e : all) {
            if (e.archivePath.startsWith(oldPrefix)) {
                out.add(new Entry(e.updatedAt, newPrefix + e.archivePath.substring(oldPrefix.length()), e.archiveTitle, e.entryPath, e.title));
                changed = true;
            } else {
                out.add(e);
            }
        }
        if (changed) prefs(c).edit().putString("reading.history", encode(out)).apply();
    }

    static String encode(List<Entry> entries) {
        StringBuilder out = new StringBuilder();
        for (Entry e : entries) {
            if (out.length() > 0) out.append(ROW);
            out.append(e.updatedAt).append(FIELD)
                    .append(clean(e.archivePath)).append(FIELD)
                    .append(clean(e.archiveTitle)).append(FIELD)
                    .append(clean(e.entryPath)).append(FIELD)
                    .append(clean(e.title));
        }
        return out.toString();
    }

    static List<Entry> decode(String raw) {
        List<Entry> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String row : raw.split(String.valueOf(ROW), -1)) {
            if (row.isEmpty()) continue;
            String[] f = row.split(String.valueOf(FIELD), -1);
            if (f.length != 5) continue;
            try {
                String archive = f[1], entry = f[3];
                if (archive.isEmpty() || entry.isEmpty()) continue;
                out.add(new Entry(Long.parseLong(f[0]), archive, f[2], entry, f[4]));
            } catch (NumberFormatException ignored) {
                // A damaged line is skipped; the rest of the history is still usable.
            }
        }
        return out;
    }

    /** Control characters would break the line format; titles are display text, so spaces are fine. */
    private static String clean(String s) {
        if (s == null) return "";
        return s.replace(FIELD, ' ').replace(ROW, ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }
}
