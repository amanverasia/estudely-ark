package cc.esdy.ark;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Private backup boundary. Values are versioned, portable strings; card IDs are stable UUIDs
 * and the only location is a canonical Bookmark.key(). No pack files or bookmark data are
 * required to validate or restore. Call restore on a worker: it waits for the preference write.
 */
public final class StudyBackup {
    private StudyBackup() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("study", Context.MODE_PRIVATE);
    }

    /** Returns a detached snapshot. An empty map is a valid empty deck. */
    public static synchronized Map<String, String> exportData(Context context) {
        Map<String, String> result = new HashMap<>();
        for (Map.Entry<String, ?> row : prefs(context).getAll().entrySet()) {
            Object value = row.getValue();
            result.put(row.getKey(), value instanceof String ? (String) value : null);
        }
        return result;
    }

    /** Validate the entire input before beginning a multi-section restore. */
    public static void validate(Map<String, String> data) throws IOException {
        StudyDeck.read(data);
    }

    /** Replace clears even with empty input. Merge adds missing IDs; local edits, scores and goal win. */
    public static synchronized void restore(Context context, Map<String, String> data, boolean replace) throws IOException {
        Map<String, String> before = exportData(context);
        Map<String, String> rows = StudyDeck.restore(before, data, replace);
        SharedPreferences saved = prefs(context);
        if (!write(saved, rows).commit()) {
            // commit() updates the in-memory view even when it reports a disk write failure.
            write(saved, before).apply();
            throw new IOException("Could not save study data");
        }
    }

    private static SharedPreferences.Editor write(SharedPreferences saved, Map<String, String> rows) {
        SharedPreferences.Editor edit = saved.edit().clear();
        rows.forEach(edit::putString);
        return edit;
    }

    /** Never let an older editor or a resumed session undo a restore, reset or deletion. */
    static synchronized boolean update(Context context, Map<String, String> before, Map<String, String> after) {
        if (!before.equals(exportData(context))) return false;
        SharedPreferences.Editor edit = prefs(context).edit();
        for (String key : before.keySet()) if (!after.containsKey(key)) edit.remove(key);
        after.forEach((key, value) -> {
            if (!value.equals(before.get(key))) edit.putString(key, value);
        });
        edit.apply();
        return true;
    }
}
