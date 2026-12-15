package cc.esdy.ark;

import cc.esdy.ark.ui.ArkUi;
import cc.esdy.ark.ui.BackCompat;

import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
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

    private ArkUi ui;
    private EditText query;
    private TextView status;
    private LinearLayout results;
    private ScrollView scroller;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LibrarySearchWork work = new LibrarySearchWork(worker, callback ->
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) callback.run();
            }));
    // A completed scan is reused for this screen. Only the UI thread accesses this field.
    private List<Source> sources;
    private boolean searching, submitted, restoreSearch;
    private int restoreScroll;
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
        setTitle(getString(R.string.search_library));

        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        root.setFocusableInTouchMode(true);
        ArkUi.edgeToEdge(root);

        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(3), ui.dp(22), ui.dp(3));
        toolbar.addView(ui.iconButton("back", getString(R.string.back), v -> finish()));
        TextView heading = ui.heading(getString(R.string.search_library), 17);
        heading.setPaddingRelative(ui.dp(4), 0, 0, 0);
        toolbar.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(toolbar);

        LinearLayout searchBar = ui.row();
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setPaddingRelative(ui.dp(13), 0, ui.dp(1), 0);
        searchBar.setBackground(ui.bg(ui.card, 13, ui.line));
        searchBar.addView(ui.icon("search", ui.muted, 19));
        query = new EditText(this);
        query.setHint(getString(R.string.search_saved));
        query.setContentDescription(getString(R.string.search_saved));
        query.setSingleLine(true);
        query.setTextSize(14);
        query.setTextColor(ui.ink);
        query.setHintTextColor(ui.muted);
        query.setBackground(null);
        query.setMinHeight(ui.dp(48));
        query.setPaddingRelative(ui.dp(10), ui.dp(10), ui.dp(4), ui.dp(10));
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchBar.addView(query, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchBar.addView(ui.iconButton("next", getString(R.string.search), v -> search()));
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

        if (state != null) {
            query.setText(state.getString("query", ""));
            query.setSelection(query.length());
            restoreSearch = state.getBoolean("submitted");
            restoreScroll = state.getInt("scrollY");
        }
        query.setOnEditorActionListener((v, id, ev) -> { search(); return true; });
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { queryChanged(); }
        });
    }

    @Override protected void onStart() {
        super.onStart();
        if (restoreSearch) {
            restoreSearch = false;
            search(restoreScroll);
        } else if (sources == null) loadSources();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("query", query.getText().toString());
        // Re-run only a submitted search. Archive contents may have changed while away.
        state.putBoolean("submitted", submitted);
        state.putInt("scrollY", scroller.getScrollY());
    }

    private void loadSources() {
        status.setText(getString(R.string.search_loading));
        work.start(request -> runSearch(request, "", null, 0));
    }

    private void showAvailableSources() {
        if (sources.isEmpty()) {
            status.setText(getString(R.string.search_empty));
        } else {
            status.setText(getString(R.string.search_available, quantity(R.plurals.archive_count_label, sources.size())));
        }
    }

    /** Finds the ZIM files of every subject marked ready, in catalogue order. */
    private List<Source> collectSources(LibrarySearchWork.Request request) {
        List<Source> found = new ArrayList<>();
        LibraryEngine engine = LibraryEngine.get(this);
        if (request.isCancelled() || !engine.storageAvailable() || engine.isMoving()) return found;
        File packDir = engine.packDir();
        LibraryEngine.Subjects subjects = engine.subjects();
        for (ModuleCatalog.Module m : engine.catalog.modules) {
            if (request.isCancelled()) break;
            if (subjects.state(m) != LibraryEngine.State.READY) continue;
            walk(new File(packDir, m.folder), m, found, request);
        }
        return found;
    }

    private static void walk(File dir, ModuleCatalog.Module module, List<Source> out,
                             LibrarySearchWork.Request request) {
        if (request.isCancelled()) return;
        File[] files = dir.listFiles();
        if (files == null || request.isCancelled()) return;
        Arrays.sort(files);
        for (File f : files) {
            if (request.isCancelled()) return;
            if (Files.isSymbolicLink(f.toPath())) continue;
            if (f.isDirectory()) {
                walk(f, module, out, request);
            } else if (f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".zim")) {
                out.add(new Source(f, module));
            }
        }
    }

    private void clearResults() {
        results.removeAllViews();
        resultCount = 0;
        archiveCount = 0;
    }

    private void queryChanged() {
        submitted = false;
        boolean wasSearching = searching;
        if (wasSearching) work.cancel();
        searching = false;
        clearResults();
        if (sources != null) showAvailableSources();
        else if (wasSearching) loadSources();
    }

    private void search() { search(0); }

    private void search(int scrollY) {
        String text = query.getText().toString().trim();
        if (text.isEmpty()) {
            queryChanged();
            status.setText(getString(R.string.search_prompt));
            return;
        }
        clearResults();
        submitted = true;
        List<Source> snapshot = sources;
        if (snapshot != null && snapshot.isEmpty()) {
            showAvailableSources();
            return;
        }
        query.clearFocus();
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(query.getWindowToken(), 0);
        searching = true;
        if (snapshot == null) status.setText(getString(R.string.search_loading));
        else showProgress(0, snapshot.size());
        work.start(request -> runSearch(request, text, snapshot, scrollY));
    }

    private void runSearch(LibrarySearchWork.Request request, String text, List<Source> snapshot, int scrollY) {
        try {
            List<Source> available = snapshot == null ? collectSources(request) : snapshot;
            if (snapshot == null) {
                request.post(() -> {
                    sources = available;
                    if (text.isEmpty() || available.isEmpty()) {
                        searching = false;
                        showAvailableSources();
                    } else {
                        showProgress(0, available.size());
                    }
                });
            }
            if (!text.isEmpty() && !available.isEmpty()) searchArchives(request, text, available, scrollY);
        } catch (RuntimeException e) {
            android.util.Log.w("EstudelyArk", "library search failed", e);
            request.post(() -> {
                searching = false;
                status.setText(getString(R.string.search_error));
            });
        }
    }

    private void searchArchives(LibrarySearchWork.Request request, String text, List<Source> available, int scrollY) {
        int total = 0;
        int maxResults = AppSettings.Limit.LIBRARY_RESULTS.get(this);
        for (int i = 0; i < available.size(); i++) {
            if (request.isCancelled()) return;
            Source source = available.get(i);
            List<ZimSearch.Result> rows = new ArrayList<>();
            Archive archive = null;
            try {
                archive = new Archive(source.file.getAbsolutePath());
                if (request.isCancelled()) return;
                int limit = Math.min(PER_ARCHIVE, maxResults - total);
                for (ZimSearch.Result r : ZimSearch.find(archive, text, limit, request::isCancelled)) {
                    if (!r.pdf) rows.add(r); // PDFs need extracting before they can open; skip them here
                }
                if (!rows.isEmpty() && !request.isCancelled()) ModuleActivity.loadTitle(source.file, archive);
            } catch (Throwable e) {
                android.util.Log.w("EstudelyArk", "search skipped " + source.file.getName(), e);
            } finally {
                if (archive != null) archive.dispose();
            }
            if (request.isCancelled()) return;
            String title = rows.isEmpty() ? "" : ModuleActivity.displayName(source.file);
            total += rows.size();
            int position = i + 1;
            request.post(() -> {
                if (!rows.isEmpty()) {
                    addGroup(source, title, rows);
                    resultCount += rows.size();
                    archiveCount++;
                }
                showProgress(position, available.size());
            });
            if (total >= maxResults) break;
        }
        request.post(() -> {
            searching = false;
            if (scrollY > 0) scroller.post(() -> {
                if (!request.isCancelled()) scroller.scrollTo(0, scrollY);
            });
            if (resultCount == 0) {
                status.setText(getString(R.string.search_none, quantity(R.plurals.archive_count_label, available.size())));
            } else {
                status.setText(getString(R.string.search_summary, quantity(R.plurals.results, resultCount),
                        quantity(R.plurals.archive_count_label, archiveCount)));
            }
        });
    }

    private void showProgress(int position, int count) {
        status.setText(getString(R.string.search_running, position, count));
    }

    private void addGroup(Source source, String archiveTitle, List<ZimSearch.Result> rows) {
        TextView title = ui.heading(archiveTitle, 15);
        title.setPadding(ui.dp(2), ui.dp(18), ui.dp(2), ui.dp(3));
        results.addView(title);
        TextView subject = ui.text(source.module.title(this), 11, ui.muted, false);
        subject.setPadding(ui.dp(2), 0, ui.dp(2), ui.dp(8));
        results.addView(subject);

        LinearLayout panel = ui.column();
        panel.setBackground(ui.bg(ui.card, 14, ui.line));
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) panel.addView(ui.divider());
            ZimSearch.Result r = rows.get(i);
            LinearLayout row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPaddingRelative(ui.dp(13), ui.dp(12), ui.dp(11), ui.dp(12));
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
            ArkUi.group(row, getString(R.string.open_result, r.title, archiveTitle));
            panel.addView(row);
        }
        results.addView(panel);
    }

    @Override protected void onStop() {
        work.cancel();
        if (searching) {
            searching = false;
            status.setText(getString(R.string.search_stopped));
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        work.cancel();
        worker.shutdownNow();
        super.onDestroy();
    }
}
