package cc.esdy.ark;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Worker-thread boundary between a portable snapshot and the private Android preference stores. */
final class PortableStore {
    private final Context app;
    private final File pack, cache;
    private final SharedPreferences marks, library, pdf;
    private final Map<String, ?> savedMarks, savedLibrary, savedPdf;
    private final Map<String, String> savedStudy;

    private PortableStore(Context context) throws IOException {
        app = context.getApplicationContext();
        LibraryEngine engine = LibraryEngine.get(app);
        if (engine.isMoving() || engine.moveNeedsRecovery()) throw new Changed();
        pack = engine.packDir();
        cache = app.getCacheDir();
        marks = Bookmarks.prefs(app);
        pdf = app.getSharedPreferences("pdf-positions", Context.MODE_PRIVATE);
        library = app.getSharedPreferences("library", Context.MODE_PRIVATE);
        savedMarks = marks.getAll();
        savedPdf = pdf.getAll();
        savedLibrary = PortableData.libraryFields(library.getAll());
        savedStudy = StudyBackup.exportData(app);
    }

    private PortableData capture() throws IOException {
        return PortableData.capture(pack, cache, savedMarks, savedLibrary, savedPdf, savedStudy);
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
                PortableData candidate = PortableData.merge(existing, incoming);
                PortableFile.checkSize(candidate);
                combined = candidate;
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
            // ReadingHistory.rewriteRoot and study edits share these monitors. Check the preview
            // again after acquiring them, so a move or an edit cannot be silently overwritten.
            synchronized (ReadingHistory.class) {
                synchronized (StudyBackup.class) {
                    before.restore(target, incoming.study, replace);
                }
            }
        }
    }

    static final class Changed extends IOException {}
    static final class RollbackFailed extends IOException {
        RollbackFailed(Exception failure) { super(failure); }
    }

    private void restore(PortableData target, Map<String, String> study, boolean replace) throws IOException {
        PortableStore current = new PortableStore(app);
        if (!pack.equals(current.pack) || !cache.equals(current.cache) || !savedMarks.equals(current.savedMarks)
                || !savedLibrary.equals(current.savedLibrary) || !savedPdf.equals(current.savedPdf)
                || !savedStudy.equals(current.savedStudy)) throw new Changed();
        target.validate();
        commit(change(marks, savedMarks, target.bookmarkValues()),
                change(pdf, savedPdf, target.pdfValues(pack, cache)),
                change(library, savedLibrary, target.libraryValues(pack)),
                undo -> StudyBackup.restore(app, undo ? savedStudy : study, undo || replace));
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

    @SuppressWarnings("unchecked") // Android preferences only support sets of strings.
    private static Change change(SharedPreferences prefs, Map<String, ?> before, Map<String, ?> after) {
        return undo -> {
            Map<String, ?> from = undo ? after : before, to = undo ? before : after;
            SharedPreferences.Editor edit = prefs.edit();
            // Never clear the shared library file: downloads may update unrelated keys at any time.
            for (String key : from.keySet()) if (!to.containsKey(key)) edit.remove(key);
            for (Map.Entry<String, ?> row : to.entrySet()) {
                String key = row.getKey();
                Object value = row.getValue();
                if (value instanceof String) edit.putString(key, (String) value);
                else if (value instanceof Integer) edit.putInt(key, (Integer) value);
                else if (value instanceof Set<?>) edit.putStringSet(key, (Set<String>) value);
                else throw new IOException("Unexpected personal data type");
            }
            if (!edit.commit()) throw new IOException("Could not save personal data");
        };
    }
}
