package cc.esdy.ark;

import android.content.Context;
import android.os.Looper;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/** Pre-count large preference snapshots away from the reader. Never trust cached capacity
 * after a restore, rollback or another edit: compare the exact inputs before applying a delta. */
final class BookmarkCapacity {
    // At most 2,004,016 bytes of study data, 20 history rows (1,536,480), 512 PDF
    // positions (1,576,960), and <1 KiB of settings/framing. Only fetch those stores
    // when the proposed bookmarks might need some of this headroom.
    private static final int GUARANTEED = PortableFile.MAX_BYTES - (5 << 20);
    private static final int SMALL = 32;
    private static volatile BookmarkCapacity ready;
    private static boolean preparing;

    private final Map<String, ?> saved;
    private final BookmarkBudget budget;
    private final Other other;

    private BookmarkCapacity(Map<String, ?> saved, BookmarkBudget budget, Other other) {
        this.saved = saved;
        this.budget = budget;
        this.other = other;
    }

    static void prepare(Context context) {
        BookmarkCapacity cached = ready;
        if (cached == null || cached.budget.bytes > GUARANTEED) prepare(context, false);
    }

    static void invalidate(Context context) {
        ready = null;
        prepare(context);
    }

    private static synchronized void prepare(Context context, boolean needOther) {
        if (preparing) return;
        preparing = true;
        Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                Map<String, ?> rows = Bookmarks.prefs(app).getAll();
                BookmarkCapacity cached = ready;
                if (cached != null && !rows.equals(cached.saved)) cached = null;
                BookmarkBudget budget = cached == null ? new BookmarkBudget(rows) : cached.budget;
                Other other = cached == null ? null : cached.other;
                if ((needOther || budget.bytes > GUARANTEED) && (other == null || !other.current(app)))
                    other = new Other(app);
                synchronized (Bookmarks.class) {
                    if (rows.equals(Bookmarks.prefs(app).getAll()))
                        ready = new BookmarkCapacity(rows, budget, other);
                }
            } finally {
                synchronized (BookmarkCapacity.class) { preparing = false; }
            }
        }, "ark-bookmark-capacity").start();
    }

    /** Called under the edit monitor. The reader needs a synchronous yes/no to paint a selection. */
    static Bookmarks.Change check(Context context, Map<String, ?> saved, Map<String, ?> changes) {
        BookmarkCapacity cached = ready;
        if (cached != null && !saved.equals(cached.saved)) cached = null;
        boolean ui = Looper.myLooper() == Looper.getMainLooper();
        if (cached == null && ui && saved.size() > SMALL) {
            prepare(context, false);
            return Bookmarks.Change.CHECKING;
        }
        BookmarkBudget before = cached == null ? new BookmarkBudget(saved) : cached.budget;
        BookmarkBudget after = before.after(saved, changes);
        Bookmarks.Change result = after.check(before, 0);
        if (result != Bookmarks.Change.SAVED) return result;
        Other other = cached == null ? null : cached.other;
        if (after.bytes > GUARANTEED && !after.shrinks(before)) {
            if (other == null || !other.current(context)) {
                if (ui) {
                    prepare(context, true);
                    return Bookmarks.Change.CHECKING;
                }
                other = new Other(context);
            }
            if (other.bytes < 0) return Bookmarks.Change.UNREADABLE;
            result = after.check(before, other.bytes);
            if (result != Bookmarks.Change.SAVED) return result;
        }
        Map<String, Object> updated = new HashMap<>(saved);
        changes.forEach((key, value) -> {
            if (value == null) updated.remove(key); else updated.put(key, value);
        });
        ready = new BookmarkCapacity(updated, after, other);
        return Bookmarks.Change.SAVED;
    }

    private static final class Other {
        final File pack;
        final Map<String, ?> library, pdf, study;
        final int bytes;

        Other(Context context) {
            pack = LibraryEngine.get(context).packDir();
            library = library(context);
            pdf = prefs(context, "pdf-positions");
            study = prefs(context, "study");
            int measured;
            try {
                Map<String, String> deck = new HashMap<>();
                for (Map.Entry<String, ?> row : study.entrySet()) {
                    if (!(row.getValue() instanceof String value)) throw new IOException();
                    deck.put(row.getKey(), value);
                }
                measured = PortableFile.checkSize(PortableData.capture(pack, context.getCacheDir(),
                        Collections.emptyMap(), library, pdf, deck));
            } catch (IOException invalid) { measured = -1; }
            bytes = measured;
        }

        boolean current(Context context) {
            return pack.equals(LibraryEngine.get(context).packDir()) && library.equals(library(context))
                    && pdf.equals(prefs(context, "pdf-positions")) && study.equals(prefs(context, "study"));
        }

        private static Map<String, ?> library(Context context) {
            return PortableData.libraryFields(prefs(context, "library"));
        }

        private static Map<String, ?> prefs(Context context, String name) {
            return context.getSharedPreferences(name, Context.MODE_PRIVATE).getAll();
        }
    }
}
