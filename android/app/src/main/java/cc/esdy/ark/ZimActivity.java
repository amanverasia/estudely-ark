package cc.esdy.ark;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.kiwix.libkiwix.JNIKiwix;
import org.kiwix.libzim.Archive;
import org.kiwix.libzim.Entry;
import org.kiwix.libzim.Query;
import org.kiwix.libzim.Search;
import org.kiwix.libzim.SearchIterator;
import org.kiwix.libzim.Searcher;
import org.kiwix.libzim.SuggestionItem;
import org.kiwix.libzim.SuggestionIterator;
import org.kiwix.libzim.SuggestionSearch;
import org.kiwix.libzim.SuggestionSearcher;

/** Reads one ZIM archive offline, with title suggestions and full-text search. */
public class ZimActivity extends ArkActivity {
    private WebView web;
    private View contents;
    private boolean contentsOpen;
    private LinearLayout results;
    private ScrollView resultsScroll;
    private ZimWebClient client;
    private ArkUi ui;
    private EditText query;
    /** Searches and PDF copies run here, so a large archive can't freeze the screen. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    /** Bumped by every search; results that arrive for an older search are dropped. */
    private int searchGeneration;
    /** Copies of PDFs taken out of archives are kept this long, then removed. */
    static final long PDF_COPY_MAX_AGE_MS = 24 * 60 * 60 * 1000L;
    private boolean openingPdf;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        new JNIKiwix(this);
        File f = new File(getIntent().getStringExtra("path"));
        ui = new ArkUi(this);
        ui.applyWindow(this);
        String title = ModuleActivity.displayName(f);
        setTitle(title);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        root.setFocusableInTouchMode(true);
        MainActivity.edgeToEdge(this, root);
        LinearLayout toolbar = ui.row();
        toolbar.setPadding(ui.dp(8), ui.dp(3), ui.dp(22), ui.dp(3));
        toolbar.addView(ui.iconButton("back", "Back", v -> handleBack()));
        TextView heading = ui.text(title, 15, ui.ink, true);
        heading.setMaxLines(2);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        heading.setPadding(ui.dp(4), 0, 0, 0);
        toolbar.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        contents = ui.iconButton("grid", "Contents", v -> setContentsOpen(!contentsOpen));
        contents.setVisibility(View.GONE);
        toolbar.addView(contents);
        root.addView(toolbar);

        LinearLayout searchBar = ui.row();
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setPadding(ui.dp(13), 0, ui.dp(1), 0);
        searchBar.setBackground(ui.bg(ui.card, 13, ui.line));
        searchBar.addView(ui.icon("search", ui.muted, 19));
        query = new EditText(this);
        query.setHint("Search this archive");
        query.setContentDescription("Search " + title);
        query.setSingleLine(true);
        query.setTextSize(14);
        query.setTextColor(ui.ink);
        query.setHintTextColor(ui.muted);
        query.setBackground(null);
        query.setMinHeight(ui.dp(48));
        query.setPadding(ui.dp(10), ui.dp(10), ui.dp(4), ui.dp(10));
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchBar.addView(query, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchBar.addView(ui.iconButton("next", "Search archive", v -> search(query.getText().toString())));
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchParams.setMargins(ui.dp(20), ui.dp(5), ui.dp(20), ui.dp(14));
        root.addView(searchBar, searchParams);

        results = ui.column();
        results.setPadding(ui.dp(20), ui.dp(6), ui.dp(20), ui.dp(12));
        results.setBackgroundColor(ui.card);
        resultsScroll = new ScrollView(this);
        resultsScroll.setBackgroundColor(ui.card);
        resultsScroll.addView(results);
        resultsScroll.setVisibility(View.GONE);
        root.addView(resultsScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        web = new WebView(this);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setTextZoom(AppSettings.textZoom(this)); // reading text size from settings
        if (ui.dark) darken(ws); // dark theme: let WebView darken the archive's own (light) pages
        ws.setDomStorageEnabled(true); // some archives are web apps that need localStorage (freeCodeCamp was blank without it)
        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3));
        setContentView(root);
        BackCompat.register(this, this::handleBack);
        try {
            // The client owns the archive from here: every read goes through it, and onDestroy closes it.
            client = new ZimWebClient(new Archive(f.getAbsolutePath()));
            client.onPdf = this::openPdf;
            client.darkPages = ui.dark;
            client.onPageFinished = () -> {
                contentsOpen = false;
                web.evaluateJavascript("window.arkHasContents&&window.arkHasContents()",
                        v -> contents.setVisibility("true".equals(v) ? View.VISIBLE : View.GONE));
            };
            web.setWebViewClient(client);
            web.loadUrl(client.mainUrl());
        } catch (Exception e) {
            TextView error = ui.text("Could not open " + f.getName() + ": " + e.getMessage(), 14, ui.ink, false);
            error.setPadding(ui.dp(22), ui.dp(15), ui.dp(22), ui.dp(18));
            root.addView(error);
        }
        query.setOnEditorActionListener((v, id, ev) -> { search(query.getText().toString()); return true; });
        root.requestFocus();
        worker.execute(this::removeOldPdfCopies);
    }

    private void search(String text) {
        results.removeAllViews();
        final int generation = ++searchGeneration;
        if (text.trim().isEmpty() || client == null || worker.isShutdown()) { resultsScroll.setVisibility(View.GONE); return; }
        query.clearFocus();
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(query.getWindowToken(), 0);
        addResult("Searching…", null, false);
        resultsScroll.setVisibility(View.VISIBLE);
        // Full-text search in a large archive (Wikipedia is 3.5 GB) can take a while on a slow phone. On the main
        // thread the whole screen stopped responding until it finished.
        worker.execute(() -> {
            List<Result> found = find(text);
            runOnUiThread(() -> {
                if (generation != searchGeneration || isDestroyed()) return;
                results.removeAllViews();
                for (Result r : found) addResult(r.title, r.path, r.pdf);
                if (found.isEmpty()) addResult("Nothing found. Try another word.", null, false);
            });
        });
    }

    private static final class Result {
        final String title, path;
        final boolean pdf;
        Result(String title, String path, boolean pdf) { this.title = title; this.path = path; this.pdf = pdf; }
    }

    /** Full-text results, or title suggestions when there are none. Runs on the worker thread. */
    private List<Result> find(String text) {
        List<Result> found = new ArrayList<>();
        try {
            client.read(a -> {
                // libzim's Java SearchIterator.next() returns the current Entry and advances to the next one;
                // reading from the iterator itself afterwards would skip the first match and throw on the last one.
                if (a.hasFulltextIndex()) {
                    Searcher searcher = null;
                    Query q = null;
                    Search s = null;
                    SearchIterator it = null;
                    try {
                        searcher = new Searcher(a);
                        q = new Query(text);
                        s = searcher.search(q);
                        it = s.getResults(0, 25);
                        while (it.hasNext()) {
                            try {
                                Entry entry = it.next();
                                if (entry == null) break;
                                String entryPath = entry.getPath();
                                String entryTitle = entry.getTitle();
                                if (entryTitle == null || entryTitle.isEmpty()) entryTitle = entryPath;
                                found.add(new Result(entryTitle, entryPath, ZimWebClient.isPdf(a, entryPath)));
                            } catch (Exception end) {
                                android.util.Log.w("EstudelyArk", "full-text results ended early", end);
                                break;
                            }
                        }
                    } catch (Exception e) {
                        android.util.Log.w("EstudelyArk", "full-text search failed", e);
                    } finally {
                        if (it != null) it.dispose();
                        if (s != null) s.dispose();
                        if (q != null) q.dispose();
                        if (searcher != null) searcher.dispose();
                    }
                }
                if (found.isEmpty()) { // fall back to title suggestions
                    SuggestionSearcher searcher = null;
                    SuggestionSearch s = null;
                    SuggestionIterator it = null;
                    try {
                        searcher = new SuggestionSearcher(a);
                        s = searcher.suggest(text);
                        it = s.getResults(0, 25);
                        while (it.hasNext()) {
                            try {
                                SuggestionItem item = it.next();
                                if (item == null) break;
                                found.add(new Result(item.getTitle(), item.getPath(), ZimWebClient.isPdf(a, item.getPath())));
                            } catch (Exception end) {
                                android.util.Log.w("EstudelyArk", "suggestions ended early", end);
                                break;
                            }
                        }
                    } catch (Exception e) {
                        android.util.Log.w("EstudelyArk", "suggestion search failed", e);
                    } finally {
                        if (it != null) it.dispose();
                        if (s != null) s.dispose();
                        if (searcher != null) searcher.dispose();
                    }
                }
                return null;
            }, null);
        } catch (Exception e) {
            android.util.Log.w("EstudelyArk", "search failed", e);
        }
        return found;
    }

    private void addResult(String title, String path, boolean pdf) {
        if (results.getChildCount() > 0) results.addView(ui.divider());
        TextView result = ui.text(title, 16, path != null ? ui.blue : ui.muted, false);
        result.setMinHeight(ui.dp(52));
        result.setGravity(Gravity.CENTER_VERTICAL);
        result.setPadding(ui.dp(4), ui.dp(14), ui.dp(4), ui.dp(14));
        if (path != null) ui.clickable(result, ui.card, 8, v -> {
            resultsScroll.setVisibility(View.GONE);
            // A result can itself be a PDF (some archives index their attachments). The WebView can't show one,
            // so hand it to the PDF viewer as a tapped link inside a page would be.
            if (pdf) openPdf(path);
            else web.loadUrl("https://" + ZimWebClient.HOST + "/" + Uri.encode(path, "/"));
        });
        results.addView(result);
    }

    /** Copies a PDF out of the archive to the cache (on the worker thread) and opens it in the PDF viewer. */
    private void openPdf(String path) {
        if (client == null || openingPdf || worker.isShutdown()) return;
        openingPdf = true;
        worker.execute(() -> {
            File tmp = null;
            try {
                byte[] data = client.read(a -> a.getEntryByPath(path).getItem(true).getData().getData(), null);
                if (data == null) {
                    runOnUiThread(() -> openingPdf = false);
                    return;
                }
                File dir = new File(getCacheDir(), "zim-pdf");
                dir.mkdirs();
                String safeName = path.replaceAll("[^A-Za-z0-9._-]", "_");
                File out = new File(dir, safeName);
                tmp = new File(dir, safeName + ".tmp");
                java.nio.file.Files.write(tmp.toPath(), data);
                java.nio.file.Files.move(tmp.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                tmp = null;
                runOnUiThread(() -> {
                    openingPdf = false;
                    if (!isDestroyed()) startActivity(new android.content.Intent(this, PdfActivity.class).putExtra("path", out.getAbsolutePath()));
                });
            } catch (Exception e) {
                if (tmp != null) tmp.delete();
                runOnUiThread(() -> {
                    openingPdf = false;
                    if (!isDestroyed()) android.widget.Toast.makeText(this, "Could not open the PDF: " + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    /** Removes PDF copies older than a day, so the cache doesn't keep every PDF ever opened from an archive. */
    private void removeOldPdfCopies() {
        File[] copies = new File(getCacheDir(), "zim-pdf").listFiles();
        if (copies == null) return;
        long cutoff = System.currentTimeMillis() - PDF_COPY_MAX_AGE_MS;
        for (File f : copies) if (f.isFile() && f.lastModified() < cutoff && !f.delete()) android.util.Log.w("EstudelyArk", "could not remove " + f);
    }

    @Override protected void onDestroy() {
        searchGeneration++;
        worker.shutdownNow();
        if (web != null) {
            if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
            web.stopLoading();
            web.destroy();
        }
        // The archive held its file open and its caches in native memory for as long as the app ran. Free it once
        // any search or page request still reading it has finished; that can take a moment, so not on this thread.
        ZimWebClient closing = client;
        if (closing != null) new Thread(closing::close, "zim-close").start();
        super.onDestroy();
    }

    /** Android 8-12 path; Android 13+ back gestures go through BackCompat (OnBackInvokedCallback). */
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() { handleBack(); }
    @SuppressWarnings("deprecation")
    private static void darken(WebSettings ws) {
        if (android.os.Build.VERSION.SDK_INT >= 33) ws.setAlgorithmicDarkeningAllowed(true);
        else if (android.os.Build.VERSION.SDK_INT >= 29) ws.setForceDark(WebSettings.FORCE_DARK_ON);
    }

    private void setContentsOpen(boolean open) {
        contentsOpen = open;
        web.evaluateJavascript("window.arkToggleContents&&window.arkToggleContents(" + open + ")", null);
        contents.setContentDescription(open ? "Close contents" : "Contents");
    }

    private void handleBack() {
        if (contentsOpen) { setContentsOpen(false); return; }
        if (resultsScroll.getVisibility() == View.VISIBLE) resultsScroll.setVisibility(View.GONE);
        else if (web.canGoBack()) web.goBack();
        else finish();
    }
}
