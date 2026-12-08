package cc.esdy.ark;

import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.kiwix.libkiwix.JNIKiwix;
import org.kiwix.libzim.Archive;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Searches every saved subject at once. Each ZIM is opened, queried and closed in turn on a worker thread,
 * so a large archive is never kept in memory just to answer a search.
 */
public class LibrarySearchActivity extends ArkActivity {
    private static final int PER_ARCHIVE = 8;
    private static final int MAX_RESULTS = 80;

    private ArkUi ui;
    private EditText query;
    private TextView status;
    private LinearLayout results;
    private ScrollView scroller;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    /** Bumped by every search and by onDestroy; stale background results are dropped. */
    private int generation;
    private final List<Source> sources = new ArrayList<>();
    private int resultCount, archiveCount;

    private static final class Source {
        final File file;
        final ModuleCatalog.Module module;

        Source(File file, ModuleCatalog.Module module) {
            this.file = file;
            this.module = module;
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        new JNIKiwix(this);
        ui = new ArkUi(this);
        ui.applyWindow(this);
        setTitle("Search library");

        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        root.setFocusableInTouchMode(true);
        MainActivity.edgeToEdge(this, root);

        LinearLayout toolbar = ui.row();
        toolbar.setPadding(ui.dp(8), ui.dp(3), ui.dp(22), ui.dp(3));
        toolbar.addView(ui.iconButton("back", "Back", v -> finish()));
        TextView heading = ui.text("Search library", 17, ui.ink, true);
        heading.setPadding(ui.dp(4), 0, 0, 0);
        toolbar.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(toolbar);

        LinearLayout searchBar = ui.row();
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setPadding(ui.dp(13), 0, ui.dp(1), 0);
        searchBar.setBackground(ui.bg(ui.card, 13, ui.line));
        searchBar.addView(ui.icon("search", ui.muted, 19));
        query = new EditText(this);
        query.setHint("Search every saved subject");
        query.setContentDescription("Search every saved subject");
        query.setSingleLine(true);
        query.setTextSize(14);
        query.setTextColor(ui.ink);
        query.setHintTextColor(ui.muted);
        query.setBackground(null);
        query.setMinHeight(ui.dp(48));
        query.setPadding(ui.dp(10), ui.dp(10), ui.dp(4), ui.dp(10));
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchBar.addView(query, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchBar.addView(ui.iconButton("next", "Search", v -> search()));
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchParams.setMargins(ui.dp(20), ui.dp(5), ui.dp(20), ui.dp(8));
        root.addView(searchBar, searchParams);

        status = ui.text("", 12, ui.muted, false);
        status.setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(10));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status);

        results = ui.column();
        results.setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(30));
        scroller = new ScrollView(this);
        scroller.addView(results);
        root.addView(scroller, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        BackCompat.register(this, this::finish);

        query.setOnEditorActionListener((v, id, ev) -> { search(); return true; });
        collectSources();
        if (sources.isEmpty()) {
            status.setText("No saved subjects to search yet. Download a subject first.");
        } else {
            status.setText("Search " + sources.size() + (sources.size() == 1 ? " subject" : " subjects") + ". Everything stays on this phone.");
        }
    }

    /** Finds the ZIM files of every subject marked ready, in catalogue order. */
    private void collectSources() {
        LibraryEngine engine = LibraryEngine.get(this);
        if (!engine.storageAvailable() || engine.isMoving()) return;
        for (ModuleCatalog.Module m : engine.catalog.modules) {
            if (engine.state(m) != LibraryEngine.State.READY) continue;
            File dir = new File(engine.packDir(), m.folder);
            List<File> files = new ArrayList<>();
            walk(dir, files);
            for (File f : files) sources.add(new Source(f, m));
        }
    }

    private static void walk(File dir, List<File> out) {
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files);
        for (File f : files) {
            if (Files.isSymbolicLink(f.toPath())) continue;
            if (f.isDirectory()) walk(f, out);
            else if (f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".zim")) out.add(f);
        }
    }

    private void search() {
        String text = query.getText().toString().trim();
        final int gen = ++generation;
        results.removeAllViews();
        resultCount = 0;
        archiveCount = 0;
        if (text.isEmpty()) {
            status.setText("Type a word to search every saved subject.");
            return;
        }
        if (sources.isEmpty()) {
            status.setText("No saved subjects to search yet. Download a subject first.");
            return;
        }
        query.clearFocus();
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(query.getWindowToken(), 0);
        status.setText("Searching 0 of " + sources.size() + " subjects…");
        final List<Source> snapshot = new ArrayList<>(sources);
        worker.execute(() -> {
            int total = 0;
            for (int i = 0; i < snapshot.size(); i++) {
                if (gen != generation) return;
                Source source = snapshot.get(i);
                ModuleActivity.loadTitle(source.file);
                List<ZimSearch.Result> found = new ArrayList<>();
                Archive archive = null;
                try {
                    archive = new Archive(source.file.getAbsolutePath());
                    for (ZimSearch.Result r : ZimSearch.find(archive, text, PER_ARCHIVE)) {
                        if (!r.pdf) found.add(r); // PDFs need extracting before they can open; skip them here
                    }
                } catch (Throwable e) {
                    android.util.Log.w("EstudelyArk", "search skipped " + source.file.getName(), e);
                } finally {
                    if (archive != null) archive.dispose();
                }
                total += found.size();
                final int position = i + 1;
                final List<ZimSearch.Result> rows = found;
                runOnUiThread(() -> {
                    if (gen != generation || isDestroyed()) return;
                    if (!rows.isEmpty()) {
                        addGroup(source, rows);
                        resultCount += rows.size();
                        archiveCount++;
                    }
                    status.setText("Searching " + position + " of " + snapshot.size() + " subjects…");
                });
                if (total >= MAX_RESULTS) break;
            }
            runOnUiThread(() -> {
                if (gen != generation || isDestroyed()) return;
                if (resultCount == 0) {
                    status.setText("Nothing found in " + snapshot.size() + (snapshot.size() == 1 ? " subject" : " subjects") + ". Try another word.");
                } else {
                    status.setText(resultCount + (resultCount == 1 ? " result" : " results") + " in "
                            + archiveCount + (archiveCount == 1 ? " subject" : " subjects") + ".");
                }
            });
        });
    }

    private void addGroup(Source source, List<ZimSearch.Result> rows) {
        TextView title = ui.text(ModuleActivity.displayName(source.file), 15, ui.ink, true);
        title.setPadding(ui.dp(2), ui.dp(18), ui.dp(2), ui.dp(3));
        results.addView(title);
        TextView subject = ui.text(source.module.title, 11, ui.muted, false);
        subject.setPadding(ui.dp(2), 0, ui.dp(2), ui.dp(8));
        results.addView(subject);

        LinearLayout panel = ui.column();
        panel.setBackground(ui.bg(ui.card, 14, ui.line));
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) panel.addView(ui.divider());
            ZimSearch.Result r = rows.get(i);
            LinearLayout row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(ui.dp(13), ui.dp(12), ui.dp(11), ui.dp(12));
            row.setMinimumHeight(ui.dp(56));
            LinearLayout copy = ui.column();
            TextView name = ui.text(r.title, 14, ui.ink, false);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            copy.addView(name);
            row.addView(copy, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(ui.icon("next", ui.muted, 17));
            ui.clickable(row, ui.card, 12, v -> startActivity(new Intent(this, ZimActivity.class)
                    .putExtra("path", source.file.getAbsolutePath())
                    .putExtra("entry", r.path)));
            row.setContentDescription(r.title + " in " + ModuleActivity.displayName(source.file) + ", open");
            panel.addView(row);
        }
        results.addView(panel);
    }

    @Override protected void onDestroy() {
        generation++;
        worker.shutdownNow();
        super.onDestroy();
    }
}
