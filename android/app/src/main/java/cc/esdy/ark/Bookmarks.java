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

import java.util.Collections;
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

    static boolean highlight(Context context, Bookmark mark, int start, String text) {
        Highlight hit = Highlight.of(start, text);
        if (hit == null || mark == null) {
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
        SharedPreferences.Editor edit = saved.edit();
        if (!saved.contains(key)) edit.putString(key, mark.value(System.currentTimeMillis()));
        edit.putStringSet(HIGHLIGHTS + key, hits).apply();
        Toast.makeText(context, R.string.highlight_saved, Toast.LENGTH_SHORT).show();
        return true;
    }

    /** Names are unique ignoring case. A list contains references, not copies of the saved places. */
    static Map<String, Set<String>> lists(Context context) {
        Map<String, Set<String>> lists = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        SharedPreferences saved = prefs(context);
        for (String key : saved.getAll().keySet()) {
            if (key.startsWith(LIST)) lists.put(key.substring(LIST.length()),
                    new HashSet<>(saved.getStringSet(key, Collections.emptySet())));
        }
        return lists;
    }

    static boolean changeList(Context context, String oldName, String newName) {
        Map<String, Set<String>> lists = lists(context);
        if (oldName != null && !lists.containsKey(oldName)) return false;
        SharedPreferences.Editor edit = prefs(context).edit();
        if (oldName != null) edit.remove(LIST + oldName);
        if (newName != null) {
            if (!validName(newName) || (lists.containsKey(newName) && !newName.equalsIgnoreCase(oldName))) return false;
            edit.putStringSet(LIST + newName, oldName == null ? Collections.emptySet() : lists.get(oldName));
        }
        edit.apply();
        return true;
    }

    static boolean validName(String name) {
        return !name.trim().isEmpty() && name.length() <= MAX_NAME && !name.matches("(?s).*\\p{Cntrl}.*");
    }

    static boolean update(Context context, Bookmark mark, String note, Set<String> selected,
                          String create, Set<String> removedHighlights) {
        SharedPreferences saved = prefs(context);
        String key = mark.key();
        if (!saved.contains(key) || note.length() > MAX_NOTE) return false;
        Map<String, Set<String>> lists = lists(context);
        SharedPreferences.Editor edit = saved.edit();
        if (!create.isEmpty()) {
            if (!validName(create) || lists.containsKey(create)) return false;
            edit.putStringSet(LIST + create, Collections.singleton(key));
        }
        if (note.trim().isEmpty()) edit.remove(NOTE + key);
        else edit.putString(NOTE + key, note.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", ""));
        if (!removedHighlights.isEmpty()) {
            Set<String> hits = new HashSet<>(saved.getStringSet(HIGHLIGHTS + key, Collections.emptySet()));
            hits.removeAll(removedHighlights);
            if (hits.isEmpty()) edit.remove(HIGHLIGHTS + key);
            else edit.putStringSet(HIGHLIGHTS + key, hits);
        }
        memberships(edit, key, lists, selected);
        edit.apply();
        return true;
    }

    private static void memberships(SharedPreferences.Editor edit, String key,
                                    Map<String, Set<String>> lists, Set<String> selected) {
        for (Map.Entry<String, Set<String>> list : lists.entrySet()) {
            Set<String> members = list.getValue();
            if (selected.contains(list.getKey()) ? members.add(key) : members.remove(key))
                edit.putStringSet(LIST + list.getKey(), members);
        }
    }

    static void remove(Context context, Bookmark mark) {
        String key = mark.key();
        SharedPreferences.Editor edit = prefs(context).edit().remove(key).remove(NOTE + key).remove(HIGHLIGHTS + key);
        memberships(edit, key, lists(context), Collections.emptySet());
        edit.apply();
        Toast.makeText(context, R.string.bookmark_removed, Toast.LENGTH_SHORT).show();
    }

    static AlertDialog confirmRemoval(Context context, Bookmark mark, Runnable removed) {
        Runnable action = () -> { remove(context, mark); removed.run(); };
        if (note(context, mark).isEmpty() && highlights(context, mark).isEmpty()) {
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
            SharedPreferences saved = prefs(getContext());
            if (saved.contains(target.key())) confirmation = confirmRemoval(getContext(), target, this::refresh);
            else {
                saved.edit().putString(target.key(), target.value(System.currentTimeMillis())).apply();
                Toast.makeText(getContext(), R.string.bookmark_added, Toast.LENGTH_SHORT).show();
                refresh();
            }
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
