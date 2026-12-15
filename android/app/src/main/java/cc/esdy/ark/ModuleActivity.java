package cc.esdy.ark;

import cc.esdy.ark.ui.ArkUi;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** A downloaded subject's books and documents, presented as a native, offline reading shelf. */
public class ModuleActivity extends ArkActivity {
    private ArkUi ui;
    private LinearLayout list;
    private TextView documentCount;
    private Thread scan;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ArkUi(this);
        ui.applyWindow(this);
        LibraryEngine engine = LibraryEngine.get(this);
        if (engine.isMoving() || !engine.storageAvailable()) {
            String message = engine.moveNeedsRecovery() ? engine.recoveryMessage()
                    : engine.isMoving() ? getString(R.string.move_wait)
                    : getString(R.string.storage_to_read, engine.storageName());
            android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        ModuleCatalog.Module module = engine.catalog.find(getIntent().getStringExtra("module"));
        if (module == null) { finish(); return; }
        setTitle(module.title(this));

        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        ArkUi.edgeToEdge(root);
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

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        list = ui.column();
        list.setPadding(ui.dp(22), ui.dp(14), ui.dp(22), ui.dp(32));
        scroll.addView(list, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        TextView heading = ui.heading(ui.shortTitle(module), 30);
        heading.setLetterSpacing(-.035f);
        list.addView(heading);
        TextView description = ui.text(module.description(this), 13, ui.muted, false);
        description.setPadding(0, ui.dp(10), 0, ui.dp(19));
        list.addView(description);

        boolean verified = engine.state(module) == LibraryEngine.State.READY;
        LinearLayout status = ui.row();
        status.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
        status.setBackground(ui.bg(ui.soft, 11));
        status.addView(ui.icon(verified ? "shield" : "download", ui.blue, 18));
        TextView statusText = ui.text(verified ? getString(R.string.saved_checked) + " · " + ArkUi.gb(module.bytes)
                : getString(R.string.check_first), 12, ui.blue, false);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        statusParams.setMarginStart(ui.dp(9));
        status.addView(statusText, statusParams);
        list.addView(status);

        if (!verified) {
            TextView missing = ui.text(getString(R.string.return_subjects), 14, ui.muted, false);
            missing.setPadding(0, ui.dp(22), 0, ui.dp(18));
            list.addView(missing);
            list.addView(ui.button(getString(R.string.to_library), true, v -> finish()));
            return;
        }

        File directory = new File(engine.packDir(), module.folder);
        if (new File(directory, "index.html").isFile() && new File(directory, "maps.json").isFile()) {
            startActivity(new Intent(this, MapActivity.class).putExtra("folder", module.folder));
            finish();
            return;
        }

        documentCount = ui.text(getString(R.string.finding_books), 12, ui.muted, false);
        documentCount.setPadding(0, ui.dp(21), 0, ui.dp(5));
        list.addView(documentCount);
        // A subject can contain hundreds of chapter PDFs. Scan names away from the main thread.
        scan = new Thread(() -> {
            Map<String, List<File>> groups = new TreeMap<>();
            collect(directory, directory, groups);
            if (Thread.currentThread().isInterrupted()) return;
            // Archives carry their own title ("C Docs", "WikiMed Medical Encyclopedia"); read it once, then sort by it.
            try { new org.kiwix.libkiwix.JNIKiwix(getApplicationContext()); } catch (Throwable ignored) {}
            for (List<File> files : groups.values()) {
                for (File file : files) {
                    if (Thread.currentThread().isInterrupted()) return;
                    loadTitle(file);
                }
                files.sort((a, b) -> displayName(a).compareToIgnoreCase(displayName(b)));
            }
            runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) showFiles(groups); });
        }, "subject-books");
        scan.start();
    }

    @Override protected void onDestroy() {
        if (scan != null) scan.interrupt();
        super.onDestroy();
    }

    private void showFiles(Map<String, List<File>> groups) {
        int pdfs = 0, archives = 0;
        for (List<File> files : groups.values()) for (File file : files) {
            if (file.getName().endsWith(".pdf")) pdfs++; else archives++;
        }
        if (pdfs + archives == 0) {
            documentCount.setText(getString(R.string.books_empty));
            TextView empty = ui.text(getString(R.string.books_missing), 14, ui.muted, false);
            empty.setPadding(0, ui.dp(15), 0, ui.dp(18));
            list.addView(empty);
            return;
        }
        List<String> kinds = new ArrayList<>();
        if (archives > 0) kinds.add(quantity(R.plurals.archives, archives));
        if (pdfs > 0) kinds.add(quantity(R.plurals.pdf_count, pdfs));
        documentCount.setText(getString(R.string.ready_offline, String.join(" · ", kinds)));

        for (Map.Entry<String, List<File>> group : groups.entrySet()) {
            String title = group.getKey().isEmpty() ? getString(R.string.reference) : group.getKey().replace('-', ' ').replace('_', ' ');
            TextView groupTitle = ui.heading(title, 16);
            groupTitle.setPadding(0, ui.dp(22), 0, ui.dp(11));
            list.addView(groupTitle);
            LinearLayout panel = ui.column();
            panel.setBackground(ui.bg(ui.card, 14, ui.line));
            for (int i = 0; i < group.getValue().size(); i++) {
                if (i > 0) {
                    View divider = ui.divider();
                    LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1));
                    dp.setMarginStart(ui.dp(62)); dp.setMarginEnd(ui.dp(13));
                    panel.addView(divider, dp);
                }
                panel.addView(fileRow(group.getValue().get(i)));
            }
            list.addView(panel);
        }
    }

    private View fileRow(File file) {
        boolean pdf = file.getName().endsWith(".pdf");
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPaddingRelative(ui.dp(13), ui.dp(13), ui.dp(12), ui.dp(13));
        row.setMinimumHeight(ui.dp(72));
        android.widget.FrameLayout symbol = new android.widget.FrameLayout(this);
        symbol.setBackground(ui.bg(ui.soft, 10));
        View glyph = ui.icon(pdf ? "pdf" : "book", ui.blue, 21);
        symbol.addView(glyph, new android.widget.FrameLayout.LayoutParams(ui.dp(21), ui.dp(21), Gravity.CENTER));
        row.addView(symbol, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(40)));

        LinearLayout copy = ui.column();
        copy.addView(ui.text(displayName(file), 14, ui.ink, true));
        String edition = edition(file);
        TextView detail = ui.text((pdf ? "PDF" : getString(R.string.archive)) + " · " + ArkUi.gb(file.length())
                + (edition.isEmpty() ? "" : " · " + edition), 11, ui.muted, false);
        detail.setPadding(0, ui.dp(5), 0, 0);
        copy.addView(detail);
        LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        copyParams.setMarginStart(ui.dp(12)); copyParams.setMarginEnd(ui.dp(8));
        row.addView(copy, copyParams);
        row.addView(ui.icon("next", ui.muted, 18));
        ui.clickable(row, ui.card, 12, v -> open(file));
        ArkUi.group(row, getString(R.string.open_book, displayName(file), detail.getText()));
        return row;
    }

    private static void collect(File base, File directory, Map<String, List<File>> groups) {
        File[] files = directory.listFiles();
        if (files == null) return;
        java.util.Arrays.sort(files);
        for (File file : files) {
            if (Thread.currentThread().isInterrupted()) return;
            if (file.isDirectory()) collect(base, file, groups);
            else if (file.getName().endsWith(".zim") || file.getName().endsWith(".pdf")) {
                String key = file.getParentFile().equals(base) ? "" : base.toPath().relativize(file.getParentFile().toPath()).toString();
                groups.computeIfAbsent(key, k -> new ArrayList<>()).add(file);
            }
        }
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
            org.kiwix.libzim.Archive archive = new org.kiwix.libzim.Archive(file.getAbsolutePath());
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

    /** The archive's own title if known, otherwise a name made from the file name. */
    static String displayName(File file) {
        String title = TITLES.get(titleKey(file));
        return title != null && !title.isEmpty() ? title : label(file);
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

    private void open(File file) {
        Class<?> reader = file.getName().endsWith(".pdf") ? PdfActivity.class : ZimActivity.class;
        startActivity(new Intent(this, reader).putExtra("path", file.getAbsolutePath()));
    }
}
