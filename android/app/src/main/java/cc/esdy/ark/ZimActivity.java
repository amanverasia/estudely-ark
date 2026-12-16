package cc.esdy.ark;

import cc.esdy.ark.ui.BackCompat;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.kiwix.libzim.Archive;
import org.kiwix.libzim.Item;

/** Reads one ZIM archive offline, with title suggestions and full-text search. */
public class ZimActivity extends WebReaderActivity {
    private View contents, searchToggle;
    private LinearLayout searchBar;
    private android.app.AlertDialog sizeDialog;
    private boolean contentsOpen;
    private LinearLayout results;
    private ScrollView resultsScroll;
    private ZimWebClient client;
    private ZimWebClient opened; // Worker-owned, including the interval before delivery to the UI.
    private ReaderSource source;
    private Bundle restored, history;
    private boolean pagePending;
    private EditText query;
    /** Serialize open/close with searches and PDF copies. WebView reads use ZimWebClient's lock. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LibrarySearchWork opening = new LibrarySearchWork(worker, this::postIfLive);
    private final LibrarySearchWork searches = new LibrarySearchWork(worker, this::postIfLive);
    private String submittedQuery;
    private final LibrarySearchWork attachments = new LibrarySearchWork(worker, callback ->
            runOnUiThread(() -> {
                if (reading()) callback.run();
            }));
    private Bookmarks.Toggle bookmark;
    private String articleUrl;
    private VoicePlayer voice;
    private String spokenUrl;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        restored = b;
        history = (Bundle) getLastNonConfigurationInstance();
        BackCompat.register(this, this::handleBack);
    }

    private void postIfLive(Runnable action) {
        runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) action.run(); });
    }

    @Override protected void onResume() {
        super.onResume();
        if (isFinishing()) return;
        ReaderSource previous = source;
        String id = previous != null ? previous.id : restored == null ? null : restored.getString("bookId");
        String path = getIntent().getStringExtra("path");
        String entry = getIntent().getStringExtra("entry");
        boolean exact = getIntent().getBooleanExtra("bookmark", false);
        String article = restored == null ? null : restored.getString("article");
        opening.start(request -> {
            try {
                LibraryEngine engine = LibraryEngine.get(this);
                ReaderSource current = ReaderSource.resolve(engine.packDir(), id, path, BuildConfig.DEBUG, engine::readableBook);
                if (request.isCancelled()) return;
                if (current == null) unavailable(request, R.string.catalog_missing);
                else if (previous != null) {
                    request.post(() -> {
                        // Recreate through the normal WebView history/article and search-state restore path.
                        if (!previous.sameFile(current)) { recreate(); return; }
                        resumeWeb();
                        if (pagePending) pageFinished();
                        else refreshHighlights();
                    });
                } else {
                    ZimWebClient archive = new ZimWebClient(ZimArchives.open(current.file));
                    opened = archive;
                    if (request.isCancelled()) return;
                    String url = startUrl(archive, article, entry, exact);
                    if (url == null) {
                        unavailable(request, R.string.bookmark_place_missing);
                        return;
                    }
                    String title = ModuleActivity.displayName(current.file);
                    if (!current.stillCurrent(engine.packDir(), engine::readableBook)) {
                        unavailable(request, R.string.catalog_missing);
                        return;
                    }
                    request.post(() -> {
                        source = current;
                        client = archive;
                        showReader(title, url, restored);
                        restored = null;
                    });
                }
            } catch (Exception | LinkageError e) {
                android.util.Log.w("EstudelyArk", "Cannot open archive", e);
                unavailable(request, R.string.bookmark_unavailable);
            }
        });
    }

    private static String startUrl(ZimWebClient archive, String article, String entry, boolean exact) throws Exception {
        if (article != null) {
            Uri saved = Uri.parse(article);
            if ("https".equals(saved.getScheme()) && ZimWebClient.HOST.equals(saved.getHost())) return article;
        }
        if (entry != null && !entry.isEmpty() && archive.read(a -> a.hasEntryByPath(entry), false))
            return "https://" + ZimWebClient.HOST + "/" + Uri.encode(entry, "/");
        return exact ? null : archive.mainUrl();
    }

    private void unavailable(LibrarySearchWork.Request request, int message) {
        request.post(() -> {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            finish();
        });
    }

    private void showReader(String title, String url, Bundle b) {
        setTitle(title);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        root.setFocusableInTouchMode(true);
        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
        toolbar.addView(ui.iconButton("back", getString(R.string.back), ui.ink, ui.paper, v -> handleBack()));
        TextView heading = ui.heading(title, 15);
        heading.setMaxLines(2);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        heading.setPaddingRelative(ui.dp(4), 0, 0, 0);
        toolbar.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addOnLayoutChangeListener((v, l, t, r, bottom, ol, ot, or, ob) -> {
            // The live WebView handles rotation in place. Measure the space left after cutouts.
            boolean narrow = r - l - v.getPaddingLeft() - v.getPaddingRight() < ui.dp(365);
            if (narrow == (heading.getParent() == root)) return;
            ((ViewGroup) heading.getParent()).removeView(heading);
            heading.setGravity(narrow ? Gravity.CENTER : Gravity.START | Gravity.CENTER_VERTICAL);
            toolbar.setGravity(narrow ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
            if (narrow) {
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
                p.topMargin = ui.dp(6);
                root.addView(heading, 0, p);
            } else toolbar.addView(heading, 1, new LinearLayout.LayoutParams(0, -2, 1));
        });
        contents = ui.iconButton("grid", getString(R.string.contents), ui.ink, ui.paper, v -> setContentsOpen(!contentsOpen));
        contents.setVisibility(View.GONE);
        toolbar.addView(contents);
        searchBar = ui.row();
        searchToggle = ui.iconButton("search", getString(R.string.search_archive), ui.ink, ui.paper, v -> {
            if (searchBar.isShown()) closeSearch();
            else {
                voice.stop();
                setContentsOpen(false);
                setSearchOpen(true);
                query.requestFocus();
                query.post(() -> getSystemService(InputMethodManager.class).showSoftInput(query, 0));
            }
        });
        toolbar.addView(searchToggle);
        voice = new VoicePlayer(this, ui, R.string.voice_article, this::listen);
        voice.button.setBackground(ui.ripple(ui.paper, 24));
        voice.button.setVisibility(View.GONE);
        toolbar.addView(voice.button);
        toolbar.addView(ui.iconButton("text", getString(R.string.text_size), ui.ink, ui.paper, v -> chooseTextSize()));
        // The page can navigate again between onPageFinished and a tap (including via pushState).
        bookmark = new Bookmarks.Toggle(ui, () -> updateArticle(false));
        bookmark.setBackground(ui.ripple(ui.paper, 24));
        toolbar.addView(bookmark);
        root.addView(toolbar);

        setSearchOpen(b != null && b.getBoolean("searchOpen"));
        searchBar.setPaddingRelative(ui.dp(13), ui.dp(3), ui.dp(4), ui.dp(3));
        searchBar.setBackground(ui.bg(ui.paper, 26, ui.blue));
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
        searchBar.addView(ui.iconButton("next", getString(R.string.search_archive), ui.blue, ui.paper, v -> search(query.getText().toString())));
        searchBar.addView(ui.iconButton("close", getString(R.string.close), ui.muted, ui.paper, v -> closeSearch()));
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchParams.setMargins(ui.dp(20), ui.dp(5), ui.dp(20), ui.dp(14));
        root.addView(searchBar, searchParams);
        root.addView(voice.panel);

        results = ui.column();
        results.setPadding(ui.dp(20), ui.dp(6), ui.dp(20), ui.dp(12));
        results.setBackgroundColor(ui.card);
        resultsScroll = new ScrollView(this);
        resultsScroll.setBackgroundColor(ui.card);
        resultsScroll.addView(results);
        resultsScroll.setVisibility(View.GONE);
        root.addView(resultsScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        web = new WebView(this) {
            @Override public ActionMode startActionMode(ActionMode.Callback callback, int type) {
                updateArticle(false);
                Bookmark target = bookmark.target();
                String url = articleUrl;
                if (target == null) return super.startActionMode(callback, type);
                return super.startActionMode(new ZimHighlights(callback,
                        mode -> highlightSelection(mode, url, target)), type);
            }
        };
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setTextZoom(AppSettings.textZoom(this)); // reading text size from settings
        if (ui.dark) darken(ws); // dark theme: let WebView darken the archive's own (light) pages
        ws.setDomStorageEnabled(true); // some archives are web apps that need localStorage (freeCodeCamp was blank without it)
        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3));
        root.addOnLayoutChangeListener((v, l, t, r, bottom, ol, ot, or, ob) -> {
            // On short displays a quarter of the remaining space can be smaller than one line.
            int available = bottom - t - v.getPaddingBottom() - v.getPaddingTop();
            boolean full = resultsScroll.getVisibility() == View.VISIBLE && available < ui.dp(520);
            if (web != null) web.setVisibility(full ? View.GONE : View.VISIBLE);
        });
        addNavigation(root, ui, QuickNavigation.Item.LIBRARY);
        setContentView(root);
        client.onPdf = this::openPdf;
        client.darkPages = ui.dark;
        client.onPageFinished = this::pageFinished;
        web.setWebViewClient(readerClient(client));
        resumeWeb();
        if (history == null || web.restoreState(history) == null) web.loadUrl(url);
        history = null;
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
        worker.execute(() -> {
            try { new AttachmentCache(getCacheDir()).clean(); }
            catch (IOException e) { android.util.Log.w("EstudelyArk", "PDF cache cleanup failed", e); }
        });
    }

    private void pageFinished() {
        pagePending = !reading();
        if (pagePending) return;
        setContentsOpen(false);
        web.evaluateJavascript("window.arkHasContents&&window.arkHasContents()",
                v -> contents.setVisibility("true".equals(v) ? View.VISIBLE : View.GONE));
        updateArticle(true);
    }

    // Observe both ordinary navigation and same-document changes (including history.pushState).
    // The archive client still decides every URL and supplies every response.
    private WebViewClient readerClient(ZimWebClient archive) {
        return new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return archive.shouldInterceptRequest(view, request);
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !reading() || archive.shouldOverrideUrlLoading(view, request);
            }
            @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                return rendererGone(view, R.string.bookmark_unavailable);
            }
            @Override public void onPageStarted(WebView view, String url, Bitmap icon) {
                voice.stop();
                voice.button.setVisibility(View.GONE);
            }
            @Override public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
                if (spokenUrl != null && (reload || !spokenUrl.equals(url))) voice.stop();
            }
            @Override public void onPageFinished(WebView view, String url) {
                archive.onPageFinished(view, url);
            }
        };
    }

    private void chooseTextSize() {
        if (!reading()) return;
        int current = web.getSettings().getTextZoom();
        int selected = -1;
        for (int i = 0; i < AppSettings.TEXT_ZOOMS.length; i++) {
            if (current == AppSettings.TEXT_ZOOMS[i]) selected = i;
        }
        sizeDialog = new android.app.AlertDialog.Builder(this).setTitle(R.string.text_size)
                .setSingleChoiceItems(R.array.text_sizes, selected, (dialog, i) -> {
                    int zoom = AppSettings.TEXT_ZOOMS[i];
                    AppSettings.setTextZoom(this, zoom);
                    if (web != null) web.getSettings().setTextZoom(zoom);
                    dialog.dismiss();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void setSearchOpen(boolean open) {
        searchBar.setVisibility(open ? View.VISIBLE : View.GONE);
        searchToggle.setContentDescription(getString(open ? R.string.close_search : R.string.search_archive));
    }

    private void closeSearch() {
        hideResults();
        query.clearFocus();
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(query.getWindowToken(), 0);
        setSearchOpen(false);
    }

    private void listen() {
        if (!reading()) return;
        updateArticle(false);
        if (articleUrl == null || !voice.button.isShown()) return;
        closeSearch();
        setContentsOpen(false);
        spokenUrl = articleUrl;
        VoicePlayer.Request request = voice.begin(R.string.voice_no_text);
        VoiceArticle article = new VoiceArticle(web, spokenUrl, request);
        request.onStop(() -> {
            if (web != null) article.close();
            spokenUrl = null;
        });
        article.load();
    }

    // Keep the potentially large WebView history out of the activity's Binder transaction.
    @Override public Object onRetainNonConfigurationInstance() {
        if (web == null) return history;
        Bundle state = new Bundle();
        return web.saveState(state) != null ? state : null;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        if (restored != null) state.putAll(restored); // Recreated again while still opening.
        super.onSaveInstanceState(state);
        if (web == null) return;
        state.putString("bookId", source.id);
        state.putString("article", web.getUrl());
        state.putString("draft", query.getText().toString());
        state.putBoolean("searchOpen", searchBar.getVisibility() == View.VISIBLE);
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
        if (text.trim().isEmpty() || !reading() || worker.isShutdown()) return;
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

    /** Resolve the same local entry for both the toolbar and Continue reading, including captured queries. */
    private void updateArticle(boolean remember) {
        if (!reading()) return;
        articleUrl = web.getUrl();
        Uri url = Uri.parse(articleUrl == null ? "" : articleUrl);
        String entry = null;
        if ("https".equals(url.getScheme()) && ZimWebClient.HOST.equals(url.getHost())) {
            try { entry = client.entryPath(url); } catch (Exception ignored) {}
        }
        if (spokenUrl != null && !spokenUrl.equals(articleUrl)) voice.stop();
        voice.button.setVisibility(entry != null && spokenUrl == null ? View.VISIBLE : View.GONE);
        if (entry == null) {
            bookmark.show(null);
            return;
        }
        String title = web.getTitle();
        if (title == null || title.trim().isEmpty()) title = entry;
        String archive = getTitle().toString();
        bookmark.show(Bookmark.of(source.id, entry, Bookmark.ARTICLE, title, archive));
        if (remember) {
            ReadingHistory.record(this, source.file.getAbsolutePath(), archive, entry, title.trim());
            refreshHighlights();
        }
    }

    private boolean stillReading(String url, Bookmark target) {
        return reading() && url != null && url.equals(web.getUrl()) && bookmark.target() == target;
    }

    private void highlightSelection(ActionMode mode, String url, Bookmark target) {
        if (!stillReading(url, target)) {
            mode.finish();
            return;
        }
        // Finishing the native menu clears the DOM selection. Read it first.
        web.evaluateJavascript(ZimHighlights.selection(url), result -> {
            if (web == null) return;
            mode.finish();
            if (stillReading(url, target) && ZimHighlights.save(this, target, result)) {
                bookmark.refresh();
                refreshHighlights();
            }
        });
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) refreshHighlights(); // A saved passage may have been removed in a dialog.
    }

    private void refreshHighlights() {
        if (!reading() || articleUrl == null || !articleUrl.equals(web.getUrl())) return;
        Bookmark target = bookmark.target();
        if (target != null) web.evaluateJavascript(
                ZimHighlights.paint(articleUrl, Bookmarks.highlights(this, target)), null);
    }

    private void addResult(String title, String path, boolean pdf) {
        if (results.getChildCount() > 0) results.addView(ui.divider());
        TextView result = ui.text(title, 16, path != null ? ui.blue : ui.muted, false);
        result.setMinHeight(ui.dp(52));
        result.setGravity(Gravity.CENTER_VERTICAL);
        result.setPadding(ui.dp(4), ui.dp(14), ui.dp(4), ui.dp(14));
        if (path != null) ui.clickable(result, ui.card, 8, v -> {
            if (!reading()) return;
            closeSearch();
            // A result can itself be a PDF (some archives index their attachments). The WebView can't show one,
            // so hand it to the PDF viewer as a tapped link inside a page would be.
            if (pdf) openPdf(path);
            else web.loadUrl("https://" + ZimWebClient.HOST + "/" + Uri.encode(path, "/"));
        });
        results.addView(result);
    }

    private void openPdf(String path) {
        if (!reading() || worker.isShutdown()) return;
        voice.stop();
        attachments.start(request -> {
            try {
                LibraryEngine engine = LibraryEngine.get(this);
                if (!source.stillCurrent(engine.packDir(), engine::readableBook)) {
                    unavailable(request, R.string.catalog_missing);
                    return;
                }
                Intent pdf = client.read(a -> copyPdf(this, a, source.file, path), null);
                if (pdf != null) request.post(() -> openReader(pdf));
            } catch (Exception e) {
                request.post(() -> Toast.makeText(this, getString(R.string.pdf_open_error, e.getMessage()),
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    /** Also used by bookmarks and study cards. Call on a worker while the archive is open. */
    static Intent copyPdf(Context context, Archive archive, File file, String entry) throws Exception {
        LibraryEngine engine = LibraryEngine.get(context);
        String source = Bookmark.relative(engine.packDir(), file);
        if (source == null ? !BuildConfig.DEBUG : !file.equals(engine.readableBook(source))) return null;
        if (!archive.hasEntryByPath(entry)) return null;
        Item item = archive.getEntryByPath(entry).getItem(true);
        if (!item.getMimetype().startsWith("application/pdf")) return null;
        AttachmentCache cache = new AttachmentCache(context.getCacheDir());
        File out = cache.file(source == null ? file.getAbsolutePath() : source, entry);
        byte[] digest = cache.prepare(out, file, item.getSize(), () -> ZimEntryData.open(item));
        Intent pdf = new Intent(context, PdfActivity.class).putExtra("path", out.getAbsolutePath())
                .putExtra("pdfArchive", source).putExtra("pdfEntry", entry)
                .putExtra("pdfDigest", digest)
                .putExtra("pdfArchiveTitle", ModuleActivity.displayName(file));
        if (BuildConfig.DEBUG && source == null) pdf.putExtra("pdfStandalone", file.getAbsolutePath());
        return pdf;
    }

    @Override protected void onPause() {
        opening.cancel();
        if (source == null) worker.execute(this::closeArchive);
        attachments.cancel(); // Invalidate even an already-posted result before a later resume.
        if (voice != null) voice.pause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (sizeDialog != null) sizeDialog.dismiss();
        if (voice != null) voice.stop();
        opening.cancel();
        searches.cancel();
        attachments.cancel();
        if (client != null) {
            client.onPageFinished = null;
            client.onPdf = null;
        }
        super.onDestroy();
        // An immediate Back can race native open. Queue disposal behind it, even if no UI was bound.
        worker.execute(this::closeArchive);
        worker.shutdown();
    }

    private void closeArchive() {
        if (opened != null) opened.close();
        opened = null;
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
        if (!reading()) return;
        if (open) closeSearch();
        contentsOpen = open;
        web.evaluateJavascript("window.arkToggleContents&&window.arkToggleContents(" + open + ")", null);
        contents.setContentDescription(open ? getString(R.string.close_contents) : getString(R.string.contents));
    }

    private void handleBack() {
        if (!reading()) { finish(); return; }
        if (contentsOpen) { setContentsOpen(false); return; }
        if (searchBar.getVisibility() == View.VISIBLE) closeSearch();
        else if (web.canGoBack()) web.goBack();
        else finish();
    }
}
