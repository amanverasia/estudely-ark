package cc.esdy.ark;

import cc.esdy.ark.ui.ArkUi;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Explicit saves live separately from both reading history and automatic PDF positions. */
final class Bookmarks {
    static final int MAX_NOTE = 2000, MAX_NAME = 60;
    // ':' cannot occur in a Base64 bookmark key. Keep everything in the same private preference
    // file so removing a bookmark and its personal data takes one edit, outside the shared pack.
    static final String NOTE = "note:", HIGHLIGHTS = "highlights:", LIST = "list:";

    private Bookmarks() {}

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("bookmarks", Context.MODE_PRIVATE);
    }

    static List<Bookmark> all(Context context) { return Bookmark.read(prefs(context).getAll()); }

    static String note(Context context, Bookmark mark) {
        return prefs(context).getString(NOTE + mark.key(), "");
    }

    static List<Highlight> highlights(Context context, Bookmark mark) {
        return Highlight.read(prefs(context).getStringSet(HIGHLIGHTS + mark.key(), Collections.emptySet()));
    }

    // All read-modify-writes share this class monitor with PortableStore's restore and rollback.
    static synchronized boolean highlight(Context context, Bookmark mark, int start, String text) {
        Highlight hit = Highlight.of(start, text);
        if (hit == null || mark == null || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
            Toast.makeText(context, R.string.highlight_unavailable, Toast.LENGTH_LONG).show();
            return false;
        }
        SharedPreferences saved = prefs(context);
        String key = mark.key();
        Set<String> hits = new HashSet<>(saved.getStringSet(HIGHLIGHTS + key, Collections.emptySet()));
        if (!hits.add(hit.encoded())) {
            Toast.makeText(context, R.string.highlight_exists, Toast.LENGTH_SHORT).show();
            return true;
        }
        if (hits.size() > Highlight.MAX_PER_PLACE) {
            Toast.makeText(context, R.string.highlight_full, Toast.LENGTH_LONG).show();
            return false;
        }
        Change result = add(context, saved, mark, hits);
        if (result != Change.SAVED) {
            Toast.makeText(context, result.message, Toast.LENGTH_LONG).show();
            return false;
        }
        Toast.makeText(context, R.string.highlight_saved, Toast.LENGTH_SHORT).show();
        return true;
    }

    private static Change add(Context context, SharedPreferences saved, Bookmark mark, Set<String> hits) {
        Map<String, ?> current = saved.getAll();
        Map<String, Object> changes = new HashMap<>();
        String key = mark.key();
        if (!current.containsKey(key)) {
            if (!PortableData.canSave(mark)) return Change.INVALID_TEXT;
            changes.put(key, mark.value(System.currentTimeMillis()));
        }
        if (hits != null) changes.put(HIGHLIGHTS + key, hits);
        return apply(context, saved, current, changes);
    }

    /** Names are unique ignoring case. A list contains references, not copies of the saved places. */
    static Map<String, Set<String>> lists(Context context) {
        return lists(prefs(context).getAll());
    }

    @SuppressWarnings("unchecked") // Preference sets contain strings. Never mutate the backing set.
    private static Set<String> strings(Object value) {
        return value == null ? new HashSet<>() : new HashSet<>((Set<String>) value);
    }

    private static Map<String, Set<String>> lists(Map<String, ?> saved) {
        Map<String, Set<String>> lists = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String key : saved.keySet()) {
            if (key.startsWith(LIST)) lists.put(key.substring(LIST.length()), strings(saved.get(key)));
        }
        return lists;
    }

    enum Change {
        SAVED(0), INVALID(R.string.list_invalid), CHANGED(R.string.bookmark_changed),
        INVALID_TEXT(R.string.bookmark_invalid_text), MARKS_FULL(R.string.bookmark_marks_full),
        LISTS_FULL(R.string.bookmark_lists_full), MEMBERS_FULL(R.string.bookmark_members_full),
        HIGHLIGHTS_FULL(R.string.bookmark_highlights_full), BYTES_FULL(R.string.bookmark_bytes_full),
        CHECKING(R.string.bookmark_checking), UNREADABLE(R.string.bookmark_unreadable);

        final int message;
        Change(int message) { this.message = message; }
    }

    /** Validate the whole proposed edit before publishing even one of its fields. */
    private static Change apply(Context context, SharedPreferences saved, Map<String, ?> current,
                                Map<String, Object> changes) {
        Change result = BookmarkCapacity.check(context, current, changes);
        if (result == Change.SAVED) write(saved, changes);
        return result;
    }

    @SuppressWarnings("unchecked") // Only bookmark strings, sets of strings and removals are staged.
    private static void write(SharedPreferences saved, Map<String, Object> changes) {
        SharedPreferences.Editor edit = saved.edit();
        changes.forEach((key, value) -> {
            if (value == null) edit.remove(key);
            else if (value instanceof String text) edit.putString(key, text);
            else edit.putStringSet(key, (Set<String>) value);
        });
        edit.apply();
    }

    static final class ListDraft {
        final String name;
        private final Set<String> members;

        ListDraft(String name, Map<String, ?> saved) {
            this.name = name;
            members = name == null || !saved.containsKey(LIST + name) ? null : strings(saved.get(LIST + name));
        }

        boolean current(Map<String, ?> saved) {
            return name == null || members != null && members.equals(saved.get(LIST + name));
        }
    }

    static synchronized ListDraft listDraft(Context context, String name) {
        return new ListDraft(name, prefs(context).getAll());
    }

    static synchronized boolean changeList(Context context, String oldName, String newName) {
        return saveList(context, listDraft(context, oldName), newName) == Change.SAVED;
    }

    static synchronized Change saveList(Context context, ListDraft draft, String newName) {
        SharedPreferences saved = prefs(context);
        Map<String, ?> current = saved.getAll();
        if (!draft.current(current)) return Change.CHANGED;
        String oldName = draft.name;
        if (newName == null) {
            if (oldName != null) saved.edit().remove(LIST + oldName).apply();
            BookmarkCapacity.invalidate(context);
            return Change.SAVED;
        }
        if (!validName(newName) || (!newName.equalsIgnoreCase(oldName) && hasList(current, newName)))
            return Change.INVALID;
        Map<String, Object> changes = new HashMap<>();
        if (oldName != null) changes.put(LIST + oldName, null);
        changes.put(LIST + newName, oldName == null ? Collections.emptySet() : draft.members);
        return apply(context, saved, current, changes);
    }

    private static boolean hasList(Map<String, ?> saved, String name) {
        String key = LIST + name;
        for (String row : saved.keySet()) if (row.equalsIgnoreCase(key)) return true;
        return false;
    }

    static boolean validName(String name) {
        return !name.trim().isEmpty() && name.length() <= MAX_NAME && !name.matches("(?s).*\\p{Cntrl}.*")
                && PortableData.validText(name, MAX_NAME, false);
    }

    /** The exact place and fields shown when the dialog opened, including the saved-at identity. */
    static final class Draft {
        final String key, note;
        private final String value;
        final Set<String> hits, selected = new HashSet<>();
        final List<String> names = new ArrayList<>();

        Draft(String key, Map<String, ?> saved) {
            this.key = key;
            value = (String) saved.get(key);
            note = saved.containsKey(NOTE + key) ? (String) saved.get(NOTE + key) : "";
            hits = strings(saved.get(HIGHLIGHTS + key));
            for (String row : saved.keySet()) {
                if (!row.startsWith(LIST)) continue;
                String name = row.substring(LIST.length());
                names.add(name);
                if (((Set<?>) saved.get(row)).contains(key)) selected.add(name);
            }
            names.sort(String.CASE_INSENSITIVE_ORDER);
        }

        private boolean samePlace(Draft current) {
            return key.equals(current.key) && value != null && value.equals(current.value)
                    && note.equals(current.note) && hits.equals(current.hits);
        }

        boolean canRemove(Draft current) {
            return samePlace(current) && selected.equals(current.selected);
        }

        /** Apply only the checkboxes the user changed. A renamed or deleted target is a conflict. */
        Set<String> reconcile(Draft current, Set<String> checked) {
            if (!samePlace(current)) return null;
            Set<String> merged = new HashSet<>(current.selected);
            for (String name : names) {
                if (checked.contains(name) == selected.contains(name)) continue;
                if (!current.names.contains(name)) return null;
                if (checked.contains(name)) merged.add(name); else merged.remove(name);
            }
            return merged;
        }
    }

    static synchronized Draft draft(Context context, Bookmark mark) {
        return new Draft(mark.key(), prefs(context).getAll());
    }

    static synchronized boolean update(Context context, Bookmark mark, String note, Set<String> selected,
                                       String create, Set<String> removedHighlights) {
        return save(context, draft(context, mark), note, selected, create, removedHighlights) == Change.SAVED;
    }

    static synchronized Change save(Context context, Draft draft, String note, Set<String> selected,
                                    String create, Set<String> removedHighlights) {
        SharedPreferences saved = prefs(context);
        String key = draft.key;
        Map<String, ?> current = saved.getAll();
        Set<String> merged = draft.reconcile(new Draft(key, current), selected);
        if (merged == null) return Change.CHANGED;
        if (!PortableData.validText(note, MAX_NOTE, true)) return Change.INVALID_TEXT;
        Map<String, Object> changes = new HashMap<>();
        if (!create.isEmpty()) {
            if (!validName(create) || hasList(current, create)) return Change.INVALID;
            changes.put(LIST + create, Collections.singleton(key));
        }
        changes.put(NOTE + key, note.trim().isEmpty() ? null : note);
        if (!removedHighlights.isEmpty()) {
            Set<String> hits = new HashSet<>(draft.hits);
            hits.removeAll(removedHighlights);
            changes.put(HIGHLIGHTS + key, hits.isEmpty() ? null : hits);
        }
        memberships(changes, current, key, merged);
        return apply(context, saved, current, changes);
    }

    private static void memberships(Map<String, Object> changes, Map<String, ?> current, String key,
                                    Set<String> selected) {
        for (String row : current.keySet()) {
            if (!row.startsWith(LIST)) continue;
            boolean checked = selected.contains(row.substring(LIST.length()));
            if (checked == ((Set<?>) current.get(row)).contains(key)) continue;
            Set<String> members = strings(current.get(row));
            if (checked) members.add(key); else members.remove(key);
            changes.put(row, members);
        }
    }

    static synchronized void remove(Context context, Bookmark mark) {
        remove(context, draft(context, mark));
    }

    private static synchronized void remove(Context context, Draft draft) {
        String key = draft.key;
        SharedPreferences saved = prefs(context);
        Map<String, ?> current = saved.getAll();
        if (!draft.canRemove(new Draft(key, current))) {
            Toast.makeText(context, R.string.bookmark_changed, Toast.LENGTH_LONG).show();
            return;
        }
        Map<String, Object> changes = new HashMap<>();
        changes.put(key, null);
        changes.put(NOTE + key, null);
        changes.put(HIGHLIGHTS + key, null);
        memberships(changes, current, key, Collections.emptySet());
        write(saved, changes);
        BookmarkCapacity.invalidate(context);
        Toast.makeText(context, R.string.bookmark_removed, Toast.LENGTH_SHORT).show();
    }

    static AlertDialog confirmRemoval(Context context, Bookmark mark, Runnable removed) {
        Draft draft = draft(context, mark);
        Runnable action = () -> { remove(context, draft); removed.run(); };
        if (draft.note.isEmpty() && draft.hits.isEmpty()) {
            action.run();
            return null;
        }
        return new AlertDialog.Builder(context).setTitle(mark.title).setMessage(R.string.bookmark_delete_details)
                .setNegativeButton(R.string.keep, null)
                .setPositiveButton(R.string.remove, (d, w) -> action.run()).show();
    }

    /** Same outlined/filled ribbon and 48 dp touch target in both readers. */
    @android.annotation.SuppressLint("ViewConstructor") // Constructed programmatically with the reader's theme.
    static final class Toggle extends View {
        private final Path ribbon = new Path();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Bookmark target;
        private AlertDialog confirmation;

        Toggle(ArkUi ui) { this(ui, null); }

        Toggle(ArkUi ui, Runnable beforeToggle) {
            super(ui.context);
            setLayoutParams(new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
            paint.setColor(ui.blue);
            paint.setStrokeWidth(ui.dp(1.6f));
            paint.setStrokeJoin(Paint.Join.ROUND);
            ribbon.moveTo(ui.dp(17), ui.dp(15));
            ribbon.lineTo(ui.dp(31), ui.dp(15));
            ribbon.lineTo(ui.dp(31), ui.dp(33));
            ribbon.lineTo(ui.dp(24), ui.dp(28));
            ribbon.lineTo(ui.dp(17), ui.dp(33));
            ribbon.close();
            ui.clickable(this, ui.card, 24, v -> {
                if (beforeToggle != null) beforeToggle.run();
                toggle();
            });
            setVisibility(GONE);
        }

        boolean showsPage(int page) { return target != null && target.page == page; }
        Bookmark target() { return target; }

        void show(Bookmark mark) {
            target = mark;
            setVisibility(mark == null ? GONE : VISIBLE);
            refresh();
            if (mark != null) post(() -> BookmarkCapacity.prepare(getContext()));
        }

        @Override public void onWindowFocusChanged(boolean focused) {
            super.onWindowFocusChanged(focused);
            if (focused) refresh();
        }

        @Override protected void onDetachedFromWindow() {
            if (confirmation != null) confirmation.dismiss();
            super.onDetachedFromWindow();
        }

        private void toggle() {
            if (target == null) return;
            synchronized (Bookmarks.class) {
                SharedPreferences saved = prefs(getContext());
                if (saved.contains(target.key()) != isSelected()) {
                    Toast.makeText(getContext(), R.string.bookmark_changed, Toast.LENGTH_LONG).show();
                } else if (isSelected()) {
                    confirmation = confirmRemoval(getContext(), target, this::refresh);
                    return;
                } else {
                    Change result = add(getContext(), saved, target, null);
                    if (result == Change.SAVED)
                        Toast.makeText(getContext(), R.string.bookmark_added, Toast.LENGTH_SHORT).show();
                    else Toast.makeText(getContext(), result.message, Toast.LENGTH_LONG).show();
                }
            }
            refresh();
        }

        void refresh() {
            if (target == null) return;
            boolean on = prefs(getContext()).contains(target.key());
            setSelected(on);
            String label = target.page == Bookmark.ARTICLE
                    ? getContext().getString(on ? R.string.bookmark_remove_article : R.string.bookmark_article)
                    : getContext().getString(on ? R.string.bookmark_remove_page : R.string.bookmark_page, target.page + 1);
            setContentDescription(label);
            setTooltipText(label);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            paint.setStyle(isSelected() ? Paint.Style.FILL_AND_STROKE : Paint.Style.STROKE);
            canvas.drawPath(ribbon, paint);
        }
    }
}
