package cc.esdy.ark;

import android.content.Context;
import android.content.SharedPreferences;

import cc.esdy.ark.RestoreJournal.Area;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Worker-thread boundary between a portable snapshot and the private Android preference stores. */
final class PortableStore {
    // Local only: a reader can outlive a restore, even one that clears an already empty page map.
    static final String PDF_REVISION = "restoreId";
    private final Context app;
    private final File pack, cache;
    private final Map<Area, Map<String, ?>> saved;

    private PortableStore(Context context) throws IOException {
        app = context.getApplicationContext();
        LibraryEngine engine = LibraryEngine.get(app);
        if (engine.isMoving() || engine.moveNeedsRecovery()) throw new Changed();
        pack = engine.packDir();
        cache = app.getCacheDir();
        synchronized (ReadingHistory.class) {
            synchronized (StudyBackup.class) {
                synchronized (Bookmarks.class) {
                    saved = journal(app).snapshot();
                }
            }
        }
    }

    private PortableData capture() throws IOException {
        Map<String, String> study = new HashMap<>();
        for (Map.Entry<String, ?> row : saved.get(Area.STUDY).entrySet()) {
            if (!(row.getValue() instanceof String)) throw new IOException("Invalid study data");
            study.put(row.getKey(), (String) row.getValue());
        }
        return PortableData.capture(pack, cache, saved.get(Area.MARKS), saved.get(Area.LIBRARY),
                saved.get(Area.PDF), study);
    }

    static byte[] exportData(Context context) throws IOException {
        return PortableFile.encode(new PortableStore(context).capture());
    }

    static final class Preview {
        private final PortableStore before;
        final PortableData incoming, local, merged;
        final List<String> missing = new ArrayList<>();

        Preview(Context context, InputStream source) throws IOException {
            // Retain exactly the validated input, never reopen a changeable document on confirmation.
            incoming = PortableFile.read(source);
            before = new PortableStore(context);
            PortableData existing = null, combined = null;
            try {
                existing = before.capture();
                combined = PortableData.merge(existing, incoming);
            } catch (IOException damagedOrOverLimit) {
                // A valid backup can still replace an unreadable deck or an overfull local store.
            }
            local = existing;
            merged = combined;
            LibraryEngine engine = LibraryEngine.get(before.app);
            for (String path : incoming.referencedBooks())
                if (engine.readableBook(path) == null) missing.add(BookCatalog.title(path));
            missing.sort(String.CASE_INSENSITIVE_ORDER);
        }

        void restore(boolean replace) throws IOException {
            PortableData target = replace ? incoming : merged;
            if (target == null) throw new IOException("Merged data exceeds limits");
            target.validate();
            // History and automatic PDF positions, study and bookmark edits share these
            // monitors. Revalidate the preview and keep them through any rollback.
            synchronized (ReadingHistory.class) {
                synchronized (StudyBackup.class) {
                    synchronized (Bookmarks.class) {
                        before.restore(target);
                    }
                }
            }
        }
    }

    static final class Changed extends IOException {}
    static final class RollbackFailed extends IOException {
        RollbackFailed(Exception failure) { super(failure); }
    }

    private void restore(PortableData target) throws IOException {
        LibraryEngine engine = LibraryEngine.get(app);
        if (engine.isMoving() || engine.moveNeedsRecovery() || !pack.equals(engine.packDir())
                || !cache.equals(app.getCacheDir())) throw new Changed();
        journal(app).restore(saved, values(target, pack, cache));
    }

    static Map<Area, Map<String, ?>> values(PortableData target, File pack, File cache) throws IOException {
        Map<Area, Map<String, ?>> values = new EnumMap<>(Area.class);
        Map<String, Object> positions = target.pdfValues(pack, cache);
        positions.put(PDF_REVISION, UUID.randomUUID().toString());
        values.put(Area.MARKS, target.bookmarkValues());
        values.put(Area.PDF, positions);
        values.put(Area.LIBRARY, target.libraryValues(pack));
        values.put(Area.STUDY, target.study); // Preview already merged and validated the complete deck.
        return values;
    }

    interface Change { void write(boolean undo) throws IOException; }

    /** SharedPreferences can change its in-memory map even on a false commit. Undo the failed
     * write too, then unwind every earlier store even if one of the rollback writes fails. */
    static void commit(Change... changes) throws IOException {
        int index = 0;
        try {
            for (; index < changes.length; index++) changes[index].write(false);
        } catch (IOException | RuntimeException failure) {
            boolean failed = false;
            for (; index >= 0; index--) {
                try { changes[index].write(true); }
                catch (IOException | RuntimeException restore) { failed = true; }
            }
            if (failed) throw new RollbackFailed(failure);
            throw new IOException("Could not restore personal data", failure);
        }
    }

    static RestoreJournal journal(Context app) {
        return new RestoreJournal(app.getNoBackupFilesDir(), new RestoreJournal.Preferences() {
            private SharedPreferences prefs(Area area) {
                return app.getSharedPreferences(area.name, Context.MODE_PRIVATE);
            }

            @Override public Map<String, ?> read(Area area) { return prefs(area).getAll(); }

            @SuppressWarnings("unchecked") // Android preferences only support sets of strings.
            @Override public boolean write(Area area, Set<String> remove, Map<String, ?> put) {
                SharedPreferences.Editor edit = prefs(area).edit();
                // Downloads can change other library keys even while restoring or rolling back.
                for (String key : remove) if (!put.containsKey(key)) edit.remove(key);
                for (Map.Entry<String, ?> row : put.entrySet()) {
                    String key = row.getKey();
                    Object value = row.getValue();
                    if (value instanceof String) edit.putString(key, (String) value);
                    else if (value instanceof Integer) edit.putInt(key, (Integer) value);
                    else if (value instanceof Set<?>) edit.putStringSet(key, (Set<String>) value);
                    else if (value instanceof Long) edit.putLong(key, (Long) value);
                    else if (value instanceof Float) edit.putFloat(key, (Float) value);
                    else if (value instanceof Boolean) edit.putBoolean(key, (Boolean) value);
                    else throw new IllegalArgumentException("Unexpected personal data type");
                }
                return edit.commit();
            }
        });
    }
}
