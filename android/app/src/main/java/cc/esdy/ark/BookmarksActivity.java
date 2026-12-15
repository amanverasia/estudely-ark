package cc.esdy.ark;

import cc.esdy.ark.ui.ArkUi;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.kiwix.libkiwix.JNIKiwix;
import org.kiwix.libzim.Archive;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Local bookmarks remain visible and removable even when their books are on a disconnected card. */
public class BookmarksActivity extends ArkActivity {
    private ArkUi ui;
    private TextView status, filter, empty;
    private View editList;
    private String currentList;
    private Map<String, Set<String>> lists;
    private AlertDialog dialog;
    private final List<Bookmark> marks = new ArrayList<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LibrarySearchWork opening = new LibrarySearchWork(worker, callback -> runOnUiThread(() -> {
        if (!isFinishing() && !isDestroyed()) callback.run();
    }));
    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return marks.size(); }
        @Override public Bookmark getItem(int i) { return marks.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View recycled, ViewGroup parent) {
            Row row = recycled instanceof Row ? (Row) recycled : new Row();
            row.bind(getItem(i));
            return row;
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ArkUi(this);
        ui.applyWindow(this);
        setTitle(R.string.bookmarks);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        ArkUi.edgeToEdge(root);
        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(3), ui.dp(22), ui.dp(3));
        toolbar.addView(ui.iconButton("back", getString(R.string.to_library), v -> finish()));
        TextView heading = ui.heading(getString(R.string.bookmarks), 17);
        heading.setPaddingRelative(ui.dp(4), 0, 0, 0);
        toolbar.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        toolbar.addView(ui.button(getString(R.string.list_new), false, v -> nameList(null)));
        root.addView(toolbar);

        if (state != null) currentList = state.getString("readingList");
        LinearLayout controls = ui.row();
        controls.setPaddingRelative(ui.dp(18), ui.dp(6), ui.dp(18), 0);
        filter = ui.button("", false, v -> selectList());
        filter.setMaxLines(2);
        filter.setEllipsize(TextUtils.TruncateAt.END);
        controls.addView(filter, new LinearLayout.LayoutParams(0, -2, 1));
        editList = ui.iconButton("edit", getString(R.string.list_edit), v -> nameList(currentList));
        controls.addView(editList);
        LinearLayout.LayoutParams study = new LinearLayout.LayoutParams(-2, -2);
        study.setMarginStart(ui.dp(8));
        controls.addView(ui.button(getString(R.string.study), false, v -> {
            cancelOpen();
            startActivity(new Intent(this, StudyActivity.class));
        }), study);
        root.addView(controls);

        status = ui.text("", 14, ui.ink, false);
        status.setPadding(ui.dp(22), ui.dp(8), ui.dp(22), ui.dp(8));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        root.addView(status);
        empty = ui.text("", 15, ui.muted, false);
        empty.setPadding(ui.dp(22), ui.dp(22), ui.dp(22), ui.dp(22));
        root.addView(empty);
        ListView list = new ListView(this);
        list.setId(android.R.id.list);
        list.setItemsCanFocus(true);
        list.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), ui.dp(28));
        list.setClipToPadding(false);
        list.setDivider(new ColorDrawable(ui.paper));
        list.setDividerHeight(ui.dp(9));
        list.setEmptyView(empty);
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        reload(); // The reader may have added or removed a bookmark.
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("readingList", currentList);
    }

    private void reload() {
        lists = Bookmarks.lists(this);
        if (currentList != null && !lists.containsKey(currentList)) currentList = null;
        String label = currentList == null ? getString(R.string.bookmarks_all) : currentList;
        filter.setText(getString(R.string.catalog_filter_value, label));
        filter.setContentDescription(getString(R.string.setting_value, getString(R.string.reading_lists), label));
        editList.setVisibility(currentList == null ? View.GONE : View.VISIBLE);
        empty.setText(currentList == null ? R.string.bookmarks_empty : R.string.list_empty);
        marks.clear();
        for (Bookmark mark : Bookmarks.all(this)) {
            if (currentList == null || lists.get(currentList).contains(mark.key())) marks.add(mark);
        }
        adapter.notifyDataSetChanged();
    }

    private void selectList() {
        cancelOpen();
        List<String> names = new ArrayList<>(lists.keySet());
        names.add(0, getString(R.string.bookmarks_all));
        dialog = new AlertDialog.Builder(this).setTitle(R.string.reading_lists)
                .setSingleChoiceItems(names.toArray(new String[0]), currentList == null ? 0 : names.lastIndexOf(currentList),
                        (d, i) -> {
                            currentList = i == 0 ? null : names.get(i);
                            d.dismiss();
                            reload();
                        }).setNegativeButton(R.string.cancel, null).show();
    }

    private void nameList(String previous) {
        cancelOpen();
        dialog = BookmarkEditor.nameList(this, ui, previous, name -> {
            currentList = name;
            reload();
        });
    }

    private void cancelOpen() {
        opening.cancel();
        showStatus(null);
    }

    private final class Row extends LinearLayout {
        private final LinearLayout open = ui.column();
        private final TextView title = ui.text("", 15, ui.ink, true);
        private final TextView detail = ui.text("", 13, ui.muted, false);
        private final TextView preview = ui.text("", 13, ui.ink, false);
        private final View edit, remove;
        private Bookmark mark;

        Row() {
            super(BookmarksActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(ui.bg(ui.card, 14, ui.line));
            setPaddingRelative(ui.dp(2), ui.dp(2), ui.dp(5), ui.dp(2));
            open.setPaddingRelative(ui.dp(13), ui.dp(13), ui.dp(8), ui.dp(13));
            title.setMaxLines(3);
            title.setEllipsize(TextUtils.TruncateAt.END);
            detail.setMaxLines(2);
            detail.setEllipsize(TextUtils.TruncateAt.END);
            open.addView(title);
            ui.add(open, detail, 5);
            preview.setMaxLines(2);
            preview.setEllipsize(TextUtils.TruncateAt.END);
            ui.add(open, preview, 5);
            ui.clickable(open, ui.card, 12, v -> openSource(BookmarksActivity.this, mark, opening,
                    BookmarksActivity.this::showStatus));
            addView(open, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            edit = ui.iconButton("edit", "", v -> {
                cancelOpen();
                dialog = BookmarkEditor.edit(BookmarksActivity.this, ui, mark, BookmarksActivity.this::reload);
            });
            addView(edit);
            remove = ui.iconButton("close", "", v -> {
                cancelOpen();
                dialog = Bookmarks.confirmRemoval(getContext(), mark, BookmarksActivity.this::reload);
            });
            addView(remove);
        }

        void bind(Bookmark item) {
            mark = item;
            String subtitle = item.archive;
            if (item.page != Bookmark.ARTICLE) {
                String page = getString(R.string.bookmark_pdf_page, item.page + 1);
                subtitle = item.archive.isEmpty() ? page : getString(R.string.details, page, item.archive);
            }
            title.setText(item.title);
            detail.setText(subtitle);
            String snippet = Bookmarks.note(getContext(), item);
            if (snippet.isEmpty()) {
                List<Highlight> hits = Bookmarks.highlights(getContext(), item);
                if (!hits.isEmpty()) snippet = getString(R.string.highlight_quote, hits.get(0).text);
            }
            preview.setVisibility(snippet.isEmpty() ? GONE : VISIBLE);
            preview.setText(snippet);
            ArkUi.group(open, getString(R.string.open_book, item.title, subtitle)
                    + (snippet.isEmpty() ? "" : "\n" + snippet));
            edit.setContentDescription(getString(R.string.bookmark_edit, item.title, subtitle));
            edit.setTooltipText(getString(R.string.bookmark_details));
            remove.setContentDescription(getString(R.string.bookmark_remove, item.title, subtitle));
            remove.setTooltipText(getString(R.string.remove));
        }
    }

    private void showStatus(String message) {
        status.setVisibility(message == null ? View.GONE : View.VISIBLE);
        status.setText(message);
    }

    /** Both bookmarks and study cards resolve the exact place against the current verified pack, on demand. */
    static void openSource(ArkActivity owner, Bookmark mark, LibrarySearchWork opening, Consumer<String> status) {
        status.accept(mark.page >= 0 && !mark.entry.isEmpty() ? owner.getString(R.string.pdf_loading) : null);
        opening.start(request -> {
            LibraryEngine engine = LibraryEngine.get(owner);
            if (!engine.storageAvailable()) {
                String message = engine.isMoving() ? owner.getString(R.string.move_wait)
                        : engine.moveNeedsRecovery() ? engine.recoveryMessage()
                        : owner.getString(R.string.storage_to_read, engine.storageName());
                request.post(() -> status.accept(message));
                return;
            }
            try {
                File pack = engine.packDir();
                File file = engine.readableBook(mark.path);
                if (request.isCancelled()) return;
                Intent reader = file == null ? null : reader(owner, mark, file);
                if (reader != null && pack.equals(engine.packDir()) && engine.storageAvailable() && engine.isBookVerified(mark.path)) {
                    request.post(() -> {
                        status.accept(null);
                        if (owner instanceof BookmarksActivity && owner.getCallingActivity() != null) {
                            owner.setResult(RESULT_OK, reader);
                            owner.finish();
                        } else owner.openReader(reader);
                    });
                    return;
                }
            } catch (Exception ignored) { /* Storage or an archive entry can disappear during a read. */ }
            request.post(() -> status.accept(owner.getString(R.string.bookmark_unavailable)));
        });
    }

    private static Intent reader(Activity owner, Bookmark mark, File file) throws Exception {
        if (mark.page == Bookmark.ARTICLE) {
            return new Intent(owner, ZimActivity.class).putExtra("path", file.getAbsolutePath())
                    .putExtra("entry", mark.entry).putExtra("bookmark", true);
        }
        if (mark.entry.isEmpty()) {
            return new Intent(owner, PdfActivity.class).putExtra("path", file.getAbsolutePath())
                    .putExtra(PdfActivity.BOOKMARK_PAGE, mark.page);
        }
        new JNIKiwix(owner.getApplicationContext());
        Archive archive = new Archive(file.getAbsolutePath());
        try {
            Intent pdf = ZimActivity.copyPdf(owner, archive, file, mark.entry);
            return pdf == null ? null : pdf.putExtra(PdfActivity.BOOKMARK_PAGE, mark.page);
        } finally {
            archive.dispose();
        }
    }

    @Override protected void onStop() {
        opening.cancel();
        showStatus(null);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (dialog != null) dialog.dismiss();
        worker.shutdownNow();
        super.onDestroy();
    }
}
