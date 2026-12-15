package cc.esdy.ark;

import cc.esdy.ark.ui.ArkUi;
import cc.esdy.ark.ui.BackCompat;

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
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.kiwix.libkiwix.JNIKiwix;
import org.kiwix.libzim.Archive;

/** Reads one ZIM archive offline, with title suggestions and full-text search. */
public class ZimActivity extends WebReaderActivity {
    private View contents;
    private boolean contentsOpen;
    private LinearLayout results;
    private ScrollView resultsScroll;
    private ZimWebClient client;
    private ArkUi ui;
    private EditText query;
    /** Searches and PDF copies run here, so a large archive can't freeze the screen. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LibrarySearchWork searches = new LibrarySearchWork(worker, callback ->
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) callback.run();
            }));
    private String submittedQuery;
    /** Copies of PDFs taken out of archives are kept this long, then removed. */
    static final long PDF_COPY_MAX_AGE_MS = 24 * 60 * 60 * 1000L;
    private boolean openingPdf;
    /** The archive on disk, used for the "continue reading" history and the toolbar title. */
    private File archiveFile;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        new JNIKiwix(this);
        File f = new File(getIntent().getStringExtra("path"));
        archiveFile = f;
        ui = new ArkUi(this);
        ui.applyWindow(this);
        String title = ModuleActivity.displayName(f);
        setTitle(title);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        root.setFocusableInTouchMode(true);
        ArkUi.edgeToEdge(root);
        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(3), ui.dp(22), ui.dp(3));
        toolbar.addView(ui.iconButton("back", getString(R.string.back), v -> handleBack()));
        TextView heading = ui.heading(title, 15);
        heading.setMaxLines(2);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        heading.setPaddingRelative(ui.dp(4), 0, 0, 0);
        toolbar.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        contents = ui.iconButton("grid", getString(R.string.contents), v -> setContentsOpen(!contentsOpen));
        contents.setVisibility(View.GONE);
        toolbar.addView(contents);
        root.addView(toolbar);

        LinearLayout searchBar = ui.row();
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setPaddingRelative(ui.dp(13), 0, ui.dp(1), 0);
        searchBar.setBackground(ui.bg(ui.card, 13, ui.line));
        searchBar.addView(ui.icon("search", ui.muted, 19));
        query = new EditText(this);
        query.setHint(getString(R.string.search_archive_hint));
        query.setContentDescription(getString(R.string.search_title, title));
        query.setSingleLine(true);
        query.setTextSize(14);
        query.setTextColor(ui.ink);
        query.setHintTextColor(ui.muted);
        query.setBackground(null);
        query.setMinHeight(ui.dp(48));
        query.setPaddingRelative(ui.dp(10), ui.dp(10), ui.dp(4), ui.dp(10));
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchBar.addView(query, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchBar.addView(ui.iconButton("next", getString(R.string.search_archive), v -> search(query.getText().toString())));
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
                setContentsOpen(false);
                web.evaluateJavascript("window.arkHasContents&&window.arkHasContents()",
                        v -> contents.setVisibility("true".equals(v) ? View.VISIBLE : View.GONE));
                rememberReading();
            };
            web.setWebViewClient(client);
            Bundle history = (Bundle) getLastNonConfigurationInstance();
            if (history == null || web.restoreState(history) == null) {
                String url = b == null ? null : b.getString("article");
                if (url != null && ZimWebClient.HOST.equals(Uri.parse(url).getHost())) {
                    web.loadUrl(url);
                } else {
                    String entry = getIntent().getStringExtra("entry");
                    boolean hasEntry = entry != null && !entry.isEmpty()
                            && Boolean.TRUE.equals(client.read(a -> a.hasEntryByPath(entry), false));
                    web.loadUrl(hasEntry ? "https://" + ZimWebClient.HOST + "/" + Uri.encode(entry, "/") : client.mainUrl());
                }
            }
        } catch (Exception e) {
            TextView error = ui.text(getString(R.string.open_error, f.getName(), e.getMessage()), 14, ui.ink, false);
            error.setPadding(ui.dp(22), ui.dp(15), ui.dp(22), ui.dp(18));
            root.addView(error);
        }
        query.setOnEditorActionListener((v, id, ev) -> { search(query.getText().toString()); return true; });
        if (b != null) {
            query.setText(b.getString("draft", ""));
            query.setSelection(query.length());
            String previous = b.getString("search");
            if (previous != null) search(previous, b.getInt("resultScroll"));
        }
        query.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                if (submittedQuery != null && !TextUtils.equals(s, submittedQuery)) hideResults();
            }
        });
        root.requestFocus();
        worker.execute(this::removeOldPdfCopies);
    }

    // Keep the potentially large WebView history out of the activity's Binder transaction.
    @Override public Object onRetainNonConfigurationInstance() {
        Bundle history = new Bundle();
        return web != null && web.saveState(history) != null ? history : null;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("article", web.getUrl());
        state.putString("draft", query.getText().toString());
        if (resultsScroll.getVisibility() == View.VISIBLE) {
            state.putString("search", submittedQuery);
            state.putInt("resultScroll", resultsScroll.getScrollY());
        }
    }

    private void search(String text) { search(text, 0); }

    private void hideResults() {
        searches.cancel();
        submittedQuery = null;
        resultsScroll.setVisibility(View.GONE);
        results.removeAllViews();
    }

    private void search(String text, int scrollY) {
        hideResults();
        if (text.trim().isEmpty() || client == null || worker.isShutdown()) return;
        submittedQuery = text;
        query.clearFocus();
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(query.getWindowToken(), 0);
        addResult(getString(R.string.searching), null, false);
        resultsScroll.setVisibility(View.VISIBLE);
        // Full-text search in a large archive (Wikipedia is 3.5 GB) can take a while on a slow phone. On the main
        // thread the whole screen stopped responding until it finished.
        searches.start(request -> {
            List<ZimSearch.Result> found = new ArrayList<>();
            try {
                client.read(a -> {
                    int limit = AppSettings.Limit.ARCHIVE_RESULTS.get(this);
                    found.addAll(ZimSearch.find(a, text, limit, request::isCancelled));
                    return null;
                }, null);
            } catch (Exception e) {
                android.util.Log.w("EstudelyArk", "search failed", e);
            }
            request.post(() -> {
                results.removeAllViews();
                for (ZimSearch.Result r : found) addResult(r.title, r.path, r.pdf);
                if (found.isEmpty()) addResult(getString(R.string.no_matches), null, false);
                resultsScroll.post(() -> {
                    if (!request.isCancelled()) resultsScroll.scrollTo(0, scrollY);
                });
            });
        });
    }

    /** Saves the article on screen for the Library's getString(R.string.continue_reading) row. */
    private void rememberReading() {
        if (archiveFile == null || web == null) return;
        Uri url = Uri.parse(web.getUrl() == null ? "" : web.getUrl());
        if (!ZimWebClient.HOST.equals(url.getHost())) return;
        String path = url.getPath();
        if (path == null || path.length() < 2) return;
        String entry;
        try {
            entry = url.getEncodedQuery() == null ? path.substring(1) : client.entryPath(url);
        } catch (Exception ignored) { return; }
        if (entry == null) return;
        String title = web.getTitle();
        if (title == null || title.trim().isEmpty()) title = entry;
        ReadingHistory.record(this, archiveFile.getAbsolutePath(), ModuleActivity.displayName(archiveFile), entry, title.trim());
    }

    private void addResult(String title, String path, boolean pdf) {
        if (results.getChildCount() > 0) results.addView(ui.divider());
        TextView result = ui.text(title, 16, path != null ? ui.blue : ui.muted, false);
        result.setMinHeight(ui.dp(52));
        result.setGravity(Gravity.CENTER_VERTICAL);
        result.setPadding(ui.dp(4), ui.dp(14), ui.dp(4), ui.dp(14));
        if (path != null) ui.clickable(result, ui.card, 8, v -> {
            hideResults();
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
                File dir = new File(getCacheDir(), "zim-pdf");
                dir.mkdirs();
                String safeName = path.replaceAll("[^A-Za-z0-9._-]", "_");
                File out = new File(dir, safeName);
                try (InputStream data = client.read(a -> ZimEntryData.open(a.getEntryByPath(path).getItem(true)), null)) {
                    if (data == null) {
                        runOnUiThread(() -> openingPdf = false);
                        return;
                    }
                    tmp = File.createTempFile("zim-pdf-", ".tmp", dir);
                    java.nio.file.Files.copy(data, tmp.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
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
                    if (!isDestroyed()) android.widget.Toast.makeText(this, getString(R.string.pdf_open_error, e.getMessage()), android.widget.Toast.LENGTH_LONG).show();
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
        searches.cancel();
        worker.shutdownNow();
        if (client != null) {
            client.onPageFinished = null;
            client.onPdf = null;
        }
        super.onDestroy();
        // The archive held its file open and its caches in native memory for as long as the app ran. Free it once
        // any search or page request still reading it has finished; that can take a moment, so not on this thread.
        ZimWebClient closing = client;
        if (closing != null) new Thread(closing::close, "zim-close").start();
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
        contents.setContentDescription(open ? getString(R.string.close_contents) : getString(R.string.contents));
    }

    private void handleBack() {
        if (contentsOpen) { setContentsOpen(false); return; }
        if (resultsScroll.getVisibility() == View.VISIBLE) hideResults();
        else if (web.canGoBack()) web.goBack();
        else finish();
    }
}
