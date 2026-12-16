package cc.esdy.ark;

import cc.esdy.ark.ui.ArkUi;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** A downloaded subject's books and documents, presented as a native, offline reading shelf. */
public class ModuleActivity extends ArkActivity {
    private ArkUi ui;
    private ListView list;
    private LinearLayout header;
    private TextView documentCount;
    private final BookAdapter adapter = new BookAdapter();
    private Thread scan;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ArkUi(this);
        ui.applyWindow(this);

        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(4), ui.dp(16), ui.dp(4));
        toolbar.addView(ui.iconButton("back", getString(R.string.to_library), v -> finish()));
        TextView library = ui.text(getString(R.string.library), 14, ui.blue, true);
        library.setPaddingRelative(ui.dp(4), 0, 0, 0);
        ui.clickable(library, ui.paper, 10, v -> finish());
        library.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        library.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.addView(library);
        root.addView(toolbar);

        header = ui.column();
        documentCount = ui.text(getString(R.string.finding_books), 12, ui.muted, false);
        documentCount.setPadding(0, ui.dp(21), 0, ui.dp(5));
        documentCount.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        header.addView(documentCount);
        list = new ListView(this);
        list.setId(android.R.id.list);
        list.setPadding(ui.dp(22), ui.dp(14), ui.dp(22), ui.dp(32));
        list.setClipToPadding(false);
        list.setDivider(null);
        list.setSelector(ui.ripple(Color.TRANSPARENT, 12));
        list.setDrawSelectorOnTop(true);
        list.setItemsCanFocus(true); // The unverified subject header includes a return button.
        list.addHeaderView(header, null, false);
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        addNavigation(root, ui, QuickNavigation.Item.LIBRARY);
        setContentView(root);
    }

    private void scanSubject(String subject) {
        LibraryEngine engine = LibraryEngine.get(this);
        if (engine.isMoving() || !engine.storageAvailable()) {
            String message = engine.moveNeedsRecovery() ? engine.recoveryMessage()
                    : engine.isMoving() ? getString(R.string.move_wait)
                    : getString(R.string.storage_to_read, engine.storageName());
            publish(() -> {
                android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
                finish();
            });
            return;
        }
        ModuleCatalog.Module module = engine.catalog.find(subject);
        if (module == null || module.isBook()) { publish(this::finish); return; }
        boolean verified = engine.state(module) == LibraryEngine.State.READY;
        File pack = engine.packDir();
        if (verified && Readiness.MAP.equals(module.id)) {
            java.util.Set<String> ids = Collections.singleton(module.id);
            Readiness files = new Readiness(engine.catalog, engine.torrentIndex(), ids, ids, pack);
            publish(() -> {
                if (files.map != Readiness.MapState.AVAILABLE) showSubject(module, false, true);
                else {
                    startActivity(new Intent(this, MapActivity.class).putExtra("folder", module.folder));
                    finish();
                }
            });
            return;
        }
        if (!verified) { publish(() -> showSubject(module, false, false)); return; }

        // Snapshot each readable book once. Sorting and recycled row binds must not stat the files.
        List<Item> books = new ArrayList<>();
        List<ModuleCatalog.Module> expected = engine.catalog.booksIn(Collections.singleton(module.id));
        for (ModuleCatalog.Module book : expected) {
            if (Thread.currentThread().isInterrupted()) return;
            File file = SubjectFiles.readable(pack, book.id, book.bytes);
            if (file == null) continue;
            boolean pdf = book.id.endsWith(".pdf");
            if (!pdf) loadTitle(file);
            String title = pdf ? BookCatalog.title(book.id) : displayName(file);
            String edition = pdf ? "" : edition(file);
            String detail = (pdf ? "PDF" : getString(R.string.archive)) + " · " + ArkUi.gb(book.bytes)
                    + (edition.isEmpty() ? "" : " · " + edition);
            books.add(new Item(book.id, title, detail));
        }
        if (Thread.currentThread().isInterrupted()) return;
        Shelf shelf = new Shelf(module.folder, getString(R.string.reference), books);
        publish(() -> {
            showSubject(module, true, books.size() != expected.size());
            showFiles(engine, shelf);
        });
    }

    private void publish(Runnable action) {
        Thread owner = Thread.currentThread();
        runOnUiThread(() -> { if (scan == owner && !isFinishing() && !isDestroyed()) action.run(); });
    }

    @Override protected void onResume() {
        super.onResume();
        String subject = getIntent().getStringExtra("module");
        scan = new Thread(() -> scanSubject(subject), "subject-books");
        scan.start();
    }

    @Override protected void onPause() {
        if (scan != null) scan.interrupt();
        scan = null;
        super.onPause();
    }

    private void showSubject(ModuleCatalog.Module module, boolean verified, boolean missing) {
        setTitle(module.title(this));
        header.removeAllViews();
        TextView heading = ui.heading(ui.shortTitle(module), 30);
        heading.setLetterSpacing(-.035f);
        header.addView(heading);
        TextView description = ui.text(module.description(this), 13, ui.muted, false);
        description.setPadding(0, ui.dp(10), 0, ui.dp(19));
        header.addView(description);

        LinearLayout status = ui.row();
        status.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
        status.setBackground(ui.bg(ui.soft, 11));
        status.addView(ui.icon(verified && !missing ? "shield" : "download", ui.blue, 18));
        TextView statusText = ui.text(missing ? getString(R.string.review_unavailable)
                : verified ? getString(R.string.saved_checked) + " · " + ArkUi.gb(module.bytes)
                : getString(R.string.check_first), 12, ui.blue, false);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        statusParams.setMarginStart(ui.dp(9));
        status.addView(statusText, statusParams);
        header.addView(status);
        if (missing) ui.clickable(status, ui.soft, 11, v -> QuickNavigation.launch(this, QuickNavigation.Item.CHECK));

        if (verified) header.addView(documentCount);
        else {
            adapter.rows = Collections.emptyList();
            adapter.notifyDataSetChanged();
            TextView hint = ui.text(getString(R.string.return_subjects), 14, ui.muted, false);
            hint.setPadding(0, ui.dp(22), 0, ui.dp(18));
            header.addView(hint);
            header.addView(ui.button(getString(R.string.to_library), true, v -> finish()));
        }
    }

    static final class Item {
        static final int HEADING = 0, PDF = 1, ARCHIVE = 2;
        final String id, title, detail;
        final int type;

        Item(String id, String title, String detail) {
            this.id = id;
            this.title = title;
            this.detail = detail;
            type = id == null ? HEADING : id.endsWith(".pdf") ? PDF : ARCHIVE;
        }
    }

    /** Sort by the original folder key, then by the title shown to the reader, preserving ties. */
    static final class Shelf {
        final List<Item> rows = new ArrayList<>();
        int pdfs, archives;

        Shelf(String folder, String reference, List<Item> books) {
            Map<String, List<Item>> groups = new TreeMap<>();
            for (Item book : books) {
                String path = book.id.substring(folder.length() + 1);
                int slash = path.lastIndexOf('/');
                String key = slash < 0 ? "" : path.substring(0, slash);
                groups.computeIfAbsent(key, k -> new ArrayList<>()).add(book);
                if (book.type == Item.PDF) pdfs++; else archives++;
            }
            for (Map.Entry<String, List<Item>> group : groups.entrySet()) {
                String key = group.getKey();
                rows.add(new Item(null, key.isEmpty() ? reference : key.replace('-', ' ').replace('_', ' '), ""));
                group.getValue().sort((a, b) -> a.title.compareToIgnoreCase(b.title));
                rows.addAll(group.getValue());
            }
        }
    }

    private void showFiles(LibraryEngine engine, Shelf shelf) {
        adapter.rows = shelf.rows;
        adapter.notifyDataSetChanged();
        if (shelf.rows.isEmpty()) {
            documentCount.setText(getString(R.string.books_empty));
            TextView empty = ui.text(getString(R.string.books_missing), 14, ui.muted, false);
            empty.setPadding(0, ui.dp(15), 0, ui.dp(18));
            header.addView(empty);
            return;
        }
        List<String> kinds = new ArrayList<>();
        if (shelf.archives > 0) kinds.add(quantity(R.plurals.archives, shelf.archives));
        if (shelf.pdfs > 0) kinds.add(quantity(R.plurals.pdf_count, shelf.pdfs));
        documentCount.setText(getString(R.string.ready_offline, String.join(" · ", kinds)));
        list.setOnItemClickListener((parent, view, position, id) -> {
            // The ListView also contains the scrolling subject header. Resolve the bound item, not
            // an adapter offset or a captured File from before a storage move.
            Item item = (Item) parent.getItemAtPosition(position);
            if (item == null || item.type == Item.HEADING) return;
            File file = new File(engine.packDir(), item.id);
            Class<?> reader = item.type == Item.PDF ? PdfActivity.class : ZimActivity.class;
            openReader(new Intent(this, reader).putExtra("path", file.getAbsolutePath()));
        });
    }

    private final class BookAdapter extends BaseAdapter {
        List<Item> rows = Collections.emptyList();
        @Override public int getCount() { return rows.size(); }
        @Override public Item getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public int getViewTypeCount() { return 3; }
        @Override public int getItemViewType(int position) { return getItem(position).type; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int position) { return getItemViewType(position) != Item.HEADING; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Item item = getItem(position);
            if (item.type == Item.HEADING) {
                TextView heading = recycled == null ? ui.heading("", 16) : (TextView) recycled;
                heading.setPadding(0, ui.dp(22), 0, ui.dp(11));
                heading.setText(item.title);
                return heading;
            }
            FileRow row = recycled == null ? new FileRow(item.type == Item.PDF) : (FileRow) recycled;
            boolean first = position == 0 || getItemViewType(position - 1) == Item.HEADING;
            boolean last = position + 1 == getCount() || getItemViewType(position + 1) == Item.HEADING;
            row.bind(item, first, last);
            return row;
        }
    }

    /** Each recycled row draws its slice of the rounded group card, including any inset divider. */
    private final class FileRow extends FrameLayout {
        private final TextView title = ui.text("", 14, ui.ink, true);
        private final TextView detail = ui.text("", 11, ui.muted, false);
        private final View divider = ui.divider();
        private final GradientDrawable border = ui.bg(ui.line, 14), surface = ui.bg(ui.card, 14);

        FileRow(boolean pdf) {
            super(ModuleActivity.this);
            setBackground(border);
            LinearLayout row = ui.row();
            row.setBackground(surface);
            row.setPaddingRelative(ui.dp(13), ui.dp(13), ui.dp(12), ui.dp(13));
            row.setMinimumHeight(ui.dp(72));
            FrameLayout symbol = new FrameLayout(ModuleActivity.this);
            symbol.setBackground(ui.bg(ui.soft, 10));
            symbol.addView(ui.icon(pdf ? "pdf" : "book", ui.blue, 21),
                    new LayoutParams(ui.dp(21), ui.dp(21), Gravity.CENTER));
            row.addView(symbol, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(40)));

            LinearLayout copy = ui.column();
            copy.addView(title);
            detail.setPadding(0, ui.dp(5), 0, 0);
            copy.addView(detail);
            LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            copyParams.setMarginStart(ui.dp(12)); copyParams.setMarginEnd(ui.dp(8));
            row.addView(copy, copyParams);
            row.addView(ui.icon("next", ui.muted, 18));
            addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            LayoutParams line = new LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(1), Gravity.TOP);
            line.setMarginStart(ui.dp(62)); line.setMarginEnd(ui.dp(13));
            addView(divider, line);
            ArkUi.group(this, "");
        }

        void bind(Item item, boolean first, boolean last) {
            float top = first ? ui.dp(14) : 0, bottom = last ? ui.dp(14) : 0;
            float[] corners = {top, top, top, top, bottom, bottom, bottom, bottom};
            border.setCornerRadii(corners);
            surface.setCornerRadii(corners);
            int stroke = ui.dp(1);
            setPadding(stroke, first ? stroke : 0, stroke, last ? stroke : 0);
            divider.setVisibility(first ? GONE : VISIBLE);
            title.setText(item.title);
            detail.setText(item.detail);
            setContentDescription(getString(R.string.open_book, item.title, item.detail));
        }

        @Override public CharSequence getAccessibilityClassName() { return android.widget.Button.class.getName(); }
    }

    /** Titles read from archives, keyed by path and size (a replaced file gets read again). */
    private static final android.util.LruCache<String, String> TITLES = new android.util.LruCache<>(128);
    private static String titleKey(File f) { return f.getAbsolutePath() + ":" + f.length(); }

    /** Reads an archive's own title (its "Title" metadata). Slow-ish: call off the main thread. */
    static void loadTitle(File file) {
        if (!file.getName().endsWith(".zim")) return;
        String key = titleKey(file);
        if (TITLES.get(key) != null) return;
        try {
            org.kiwix.libzim.Archive archive = ZimArchives.open(file);
            try { loadTitle(file, archive); } finally { archive.dispose(); }
        } catch (Exception ignored) {}
    }

    /** Search already has this archive open; don't reopen it just to label a result group. */
    static void loadTitle(File file, org.kiwix.libzim.Archive archive) {
        String key = titleKey(file);
        if (TITLES.get(key) != null) return;
        String title = "";
        try {
            title = archive.getMetadata("Title").trim();
        } catch (Exception ignored) {}
        if (!Thread.currentThread().isInterrupted()) TITLES.put(key, title);
    }

    /** Prefer embedded metadata, then the same title the reader picked in the offline catalogue. */
    static String displayName(File file) {
        String title = TITLES.get(titleKey(file));
        return title != null && !title.isEmpty() ? title : BookCatalog.title(file.getPath());
    }

    /** "devdocs_en_c_2026-10.zim" -> "2026-10"; "" if the name has no date. */
    static String edition(File file) {
        java.util.regex.Matcher match = java.util.regex.Pattern.compile("_(\\d{4}-\\d{2})\\.zim$").matcher(file.getName());
        return match.find() ? match.group(1) : "";
    }

    /** "wikipedia_en_medicine_nopic_2026-10.zim" -> "Wikipedia en medicine nopic (2026-10)"; PDFs keep their name. */
    static String label(File file) {
        String name = file.getName().replaceFirst("\\.(zim|pdf)$", "");
        java.util.regex.Matcher match = java.util.regex.Pattern.compile("^(.*)_(\\d{4}-\\d{2})$").matcher(name);
        String date = "";
        if (match.matches()) { name = match.group(1); date = " (" + match.group(2) + ")"; }
        name = name.replace('_', ' ').replace('-', ' ');
        return name.isEmpty() ? file.getName() : Character.toUpperCase(name.charAt(0)) + name.substring(1) + date;
    }
}
