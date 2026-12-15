package cc.esdy.ark;

import cc.esdy.ark.ui.ArkUi;

import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Shows a PDF with Android's built-in renderer, one page per row. Pages render on a background thread.
 * Zoom: pinch, double-tap (1x / 2x) or the - / + buttons. Zooming widens the page list inside a horizontal
 * scroller, so a zoomed page pans sideways while the list still scrolls down normally.
 * The last page read is remembered per file.
 */
public class PdfActivity extends ArkActivity {
    static final String BOOKMARK_PAGE = "bookmarkPage";
    static final float MIN_ZOOM = 1f, MAX_ZOOM = 3f;
    /** Widest bitmap rendered (px). Beyond this, a zoomed page is scaled up from this size to limit memory. */
    static final int MAX_RENDER_WIDTH = 2048;
    /** Tallest bitmap rendered (px), staying within typical Canvas/GPU texture limits. */
    static final int MAX_RENDER_HEIGHT = 4096;
    /** Maximum pixels per ARGB_8888 page bitmap (~24 MiB) so tall pages cannot OOM-crash the process. */
    static final long MAX_RENDER_PIXELS = 6_291_456L;
    static final long MAX_CACHE_BYTES = 48L * 1024 * 1024;
    /** Assumed page height/width (A4) for a page whose real aspect has not loaded yet. */
    static final float DEFAULT_ASPECT = 1.414f;

    private volatile PdfRenderer renderer;
    private ParcelFileDescriptor fd;
    private ListView pages;
    private ZoomScroller scroller;
    private TextView pageCount;
    private View previous, next, zoomOut, zoomIn;
    private ArkUi ui;
    private PdfTools tools;
    private VoicePlayer voice;
    private int spokenPage = -1;
    private Bookmarks.Toggle bookmark;
    private Bookmark document;
    private String positionKey, packName;
    private float zoom = 1f;
    private int viewportWidth;
    /** Page to jump to once the list has its real width; -1 when there is none to restore. */
    private int restorePage = -1;
    // ListView fills space above short final pages. Remember an explicit jump until the user scrolls.
    private int jumpTarget = -1;
    /** Total pages, read once at open so the UI thread never calls into the renderer. */
    private int totalPages;
    /** Page height/width per page, filled on the render thread. */
    private AspectCache aspects;
    /** Set in onDestroy; queued render work checks it and bails out instead of touching a closing renderer. */
    private volatile boolean destroyed;
    /**
     * Guards PdfRenderer calls, which are confined to the render thread. The UI thread never takes
     * this lock, so a long rasterization can never freeze scrolling or leaving the screen.
     */
    private final Object renderLock = new Object();
    private final ExecutorService renderThread = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(cacheBytes()) {
        @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
    };

    static int cacheBytesForHeap(long maxHeapBytes) {
        if (maxHeapBytes <= 0) return 4 * 1024 * 1024;
        return (int) Math.max(4L * 1024 * 1024, Math.min(maxHeapBytes / 8, MAX_CACHE_BYTES));
    }

    private static int cacheBytes() {
        return cacheBytesForHeap(Runtime.getRuntime().maxMemory());
    }

    /**
     * Page height/width cache. Each method holds the lock only for the array access -- never during a
     * renderer call -- so the UI thread can read a cached (or missing) aspect while a page rasterizes.
     */
    static final class AspectCache {
        private final float[] values; // page height / width, 0 when not loaded yet
        private final boolean[] requested;

        AspectCache(int count) {
            values = new float[Math.max(0, count)];
            requested = new boolean[values.length];
        }

        float get(int i) {
            synchronized (this) { return i >= 0 && i < values.length ? values[i] : 0f; }
        }

        void put(int i, float v) {
            synchronized (this) { if (i >= 0 && i < values.length) values[i] = v; }
        }

        /** Marks page i as fetch-requested; true only for the first caller, so each page is fetched once. */
        boolean claim(int i) {
            synchronized (this) {
                if (i < 0 || i >= values.length || requested[i] || values[i] != 0f) return false;
                requested[i] = true;
                return true;
            }
        }
    }

    static float pageAspect(int pageWidth, int pageHeight) {
        return pageWidth > 0 && pageHeight > 0 ? (float) pageHeight / pageWidth : DEFAULT_ASPECT;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ui = new ArkUi(this);
        ui.applyWindow(this);
        cache.resize(Math.min(cacheBytes(), AppSettings.Limit.PDF_CACHE_MIB.get(this) * 1024 * 1024));
        String path = getIntent().getStringExtra("path");
        LibraryEngine engine = LibraryEngine.get(this);
        File pack = engine.packDir();
        packName = pack.getName();
        positionKey = PdfPositions.key(path, packName);
        if (b != null) zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, b.getFloat("zoom", 1f)));
        File f = new File(path);
        String entry = getIntent().getStringExtra("pdfEntry");
        String source = entry == null ? Bookmark.relative(pack, f) : getIntent().getStringExtra("pdfArchive");
        // A cached attachment is only readable while the parent archive is still saved.
        if ((!BuildConfig.DEBUG || source != null) && engine.readableBook(source) == null) {
            Toast.makeText(this, R.string.catalog_missing, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        File name = entry == null ? f : new File(entry);
        String title = entry == null && source != null ? BookCatalog.title(source) : ModuleActivity.label(name);
        setTitle(name.getName());
        if (entry == null) {
            document = Bookmark.of(source, "", 0, title, "");
        } else if (source != null && f.equals(new File(new File(getCacheDir(), "zim-pdf"), Bookmark.cacheName(source, entry)))) {
            document = Bookmark.of(source, entry, 0, title, getIntent().getStringExtra("pdfArchiveTitle"));
        }
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        ArkUi.edgeToEdge(root);
        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
        toolbar.addView(ui.iconButton("back", getString(R.string.back), v -> finish()));
        TextView heading = ui.heading(title, 14);
        heading.setMaxLines(2);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        heading.setPaddingRelative(ui.dp(4), 0, 0, 0);
        toolbar.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(toolbar);
        setContentView(root);
        try {
            fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new PdfRenderer(fd);
        } catch (Exception e) {
            if (getIntent().hasExtra(BOOKMARK_PAGE)) {
                Toast.makeText(this, R.string.bookmark_unavailable, Toast.LENGTH_LONG).show();
                finish();
                return;
            }
            TextView error = ui.text(getString(R.string.open_error, name.getName(), e.getMessage()), 14, ui.ink, false);
            error.setPadding(ui.dp(22), ui.dp(20), ui.dp(22), ui.dp(20));
            root.addView(error);
            return;
        }
        totalPages = renderer.getPageCount();
        int requested = getIntent().getIntExtra(BOOKMARK_PAGE, -1);
        if (getIntent().hasExtra(BOOKMARK_PAGE) && (requested < 0 || requested >= totalPages)) {
            Toast.makeText(this, R.string.bookmark_place_missing, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        aspects = new AspectCache(totalPages);
        tools = new PdfTools(this, ui, f, totalPages, this::jump, document);
        voice = new VoicePlayer(this, ui, R.string.voice_page, () -> tools.listen(currentPage()));
        toolbar.addView(ui.iconButton("outline", getString(R.string.pdf_outline), v -> {
            voice.pause();
            tools.outline();
        }));
        toolbar.addView(ui.iconButton("text", getString(R.string.pdf_text), v -> {
            voice.pause();
            tools.text(currentPage());
        }));
        if (totalPages > 0) toolbar.addView(voice.button);
        if (document != null && totalPages > 0) {
            bookmark = new Bookmarks.Toggle(ui);
            toolbar.addView(bookmark);
        }

        pages = new ListView(this);
        pages.setDivider(new ColorDrawable(ui.paper));
        pages.setDividerHeight(ui.dp(12));
        pages.setBackgroundColor(ui.paper);
        pages.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        pages.setClipToPadding(false);
        pages.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return totalPages; }
            @Override public Object getItem(int i) { return i; }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View convert, ViewGroup parent) {
                ImageView iv = convert instanceof ImageView ? (ImageView) convert : new ImageView(PdfActivity.this);
                int width = pageWidth();
                iv.setScaleType(ImageView.ScaleType.FIT_XY);
                iv.setBackgroundColor(Color.WHITE);
                iv.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(width * aspect(i)))));
                iv.setContentDescription(getString(R.string.pdf_page, i + 1));
                iv.setTag(i);
                ensureAspect(iv, i);
                int renderWidth = Math.min(width, MAX_RENDER_WIDTH);
                Bitmap cached = cache.get(key(i, renderWidth));
                iv.setImageBitmap(cached);
                if (cached == null) render(iv, i, renderWidth);
                return iv;
            }
        });
        pages.setOnItemLongClickListener((parent, view, position, id) -> {
            voice.pause();
            tools.text(position);
            return true;
        });

        scroller = new ZoomScroller();
        scroller.setFillViewport(true);
        scroller.setHorizontalScrollBarEnabled(true);
        scroller.addView(pages, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scroller.addOnLayoutChangeListener((v, l, t, r, bottom, ol, ot, or, ob) -> {
            if (r - l > 0 && r - l != viewportWidth) resize(r - l);
        });
        root.addView(scroller, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(voice.panel);

        LinearLayout controls = ui.row();
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
        controls.setBackgroundColor(ui.card);
        previous = ui.iconButton("back", getString(R.string.previous_page), v -> movePage(-1));
        previous.setBackground(ui.ripple(ui.soft, 12));
        controls.addView(previous);
        pageCount = ui.text("", 13, ui.ink, true);
        pageCount.setGravity(Gravity.CENTER);
        ui.clickable(pageCount, ui.card, 10, v -> {
            voice.pause();
            tools.goToPage(currentPage());
        });
        pageCount.setEnabled(totalPages > 0);
        controls.addView(pageCount, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        zoomOut = zoomButton("−", getString(R.string.zoom_out), -1);
        controls.addView(zoomOut);
        zoomIn = zoomButton("+", getString(R.string.zoom_in), 1);
        controls.addView(zoomIn);
        next = ui.iconButton("next", getString(R.string.next_page), v -> movePage(1));
        next.setBackground(ui.ripple(ui.soft, 12));
        controls.addView(next);
        root.addView(controls);
        addNavigation(root, ui, QuickNavigation.Item.LIBRARY);
        root.addOnLayoutChangeListener((v, l, t, r, bottom, ol, ot, or, ob) -> {
            // In a short split window the transport row replaces the page buttons.
            // Keep the ListView in place so stopping speech doesn't reset the page.
            int available = bottom - t - v.getPaddingTop() - v.getPaddingBottom();
            boolean listening = voice.panel.getVisibility() == View.VISIBLE;
            controls.setVisibility(listening && available < ui.dp(400) ? View.GONE : View.VISIBLE);
        });
        pages.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int state) {
                if (state == SCROLL_STATE_TOUCH_SCROLL) jumpTarget = -1;
            }
            @Override public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {
                updatePageControls(currentPage());
            }
        });
        // A bookmarked first page is an explicit destination too. A recreation keeps subsequent scrolling.
        int saved = b != null && b.containsKey("page") ? b.getInt("page")
                : requested >= 0 ? requested : positions().getOrDefault(positionKey, -1);
        if (saved >= 0 && saved < totalPages) restorePage = saved;
        // If the width is already known, jump now; otherwise the layout listener does it after applyWidth().
        int startPage = restorePage >= 0 ? restorePage : 0;
        if (restorePage >= 0 && viewportWidth > 0) restorePage();
        updatePageControls(startPage);
        updateZoomControls();
    }

    void speakPage(int page, String language, String text) {
        if (destroyed || isFinishing()) return;
        if (currentPage() != page) jump(page); // A long-press can select a partially visible page.
        VoicePlayer.Request request = voice.begin(R.string.pdf_no_text);
        // Opening the player changes the viewport. Keep the requested page until a real scroll.
        jumpTarget = spokenPage = page;
        request.onStop(() -> spokenPage = -1);
        request.read(language, text);
    }

    private SharedPreferences prefs() { return getSharedPreferences("pdf-positions", MODE_PRIVATE); }

    private Map<String, Integer> positions() {
        Map<String, Integer> pages = PdfPositions.read(prefs().getAll(), packName);
        if (document != null && !document.entry.isEmpty())
            PdfPositions.migrateAttachment(pages, positionKey, document.entry);
        return pages;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putFloat("zoom", zoom);
        if (pages != null) state.putInt("page", currentPage());
    }

    private int currentPage() {
        if (restorePage >= 0) return restorePage;
        int first = pages.getFirstVisiblePosition();
        if (jumpTarget >= first && jumpTarget <= pages.getLastVisiblePosition()) return jumpTarget;
        int best = first, mostVisible = 0;
        for (int i = 0; i < pages.getChildCount(); i++) {
            View row = pages.getChildAt(i);
            int visible = Math.min(pages.getHeight(), row.getBottom()) - Math.max(0, row.getTop());
            if (visible > mostVisible) {
                best = first + i;
                mostVisible = visible;
            }
        }
        return best;
    }

    @Override protected void onPause() {
        if (tools != null) tools.cancelListen();
        if (voice != null) voice.pause();
        super.onPause();
        if (pages != null) {
            SharedPreferences saved = prefs();
            String recent = PdfPositions.remember(positions(), positionKey, currentPage());
            saved.edit().clear().putString(PdfPositions.RECENT, recent).apply();
        }
    }

    private TextView zoomButton(String label, String description, int direction) {
        TextView t = ui.text(label, 22, ui.ink, true);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(ui.dp(48));
        t.setMinHeight(ui.dp(48));
        t.setContentDescription(description);
        ui.clickable(t, ui.card, 12, v -> setZoom(direction > 0 ? nextStep(zoom) : previousStep(zoom), viewportWidth / 2f, scroller.getHeight() / 2f));
        return t;
    }

    private static float nextStep(float z) { return z < 1.5f ? 1.5f : z < 2f ? 2f : MAX_ZOOM; }
    private static float previousStep(float z) { return z > 2f ? 2f : z > 1.5f ? 1.5f : MIN_ZOOM; }

    /** Width of a page image at the current zoom (list width minus its side padding). */
    private int pageWidth() {
        int list = Math.max(1, Math.round(viewportWidth * zoom));
        return Math.max(1, list - pages.getPaddingLeft() - pages.getPaddingRight());
    }

    private static String key(int page, int width) { return page + "@" + width; }

    /**
     * Aspect for page i from the cache only. On a miss this returns the assumed aspect and queues a
     * fetch on the render thread (see ensureAspect); it never opens a page and never takes renderLock,
     * so measuring an unmeasured page cannot block the UI thread behind a rasterization.
     */
    private float aspect(int i) {
        AspectCache c = aspects;
        if (c == null) return DEFAULT_ASPECT;
        float a = c.get(i);
        return a != 0f ? a : DEFAULT_ASPECT;
    }

    /** Queues a one-off aspect fetch for page i on the render thread, deduplicated by AspectCache.claim(). */
    private void ensureAspect(ImageView iv, int i) {
        AspectCache c = aspects;
        if (c == null || destroyed || c.get(i) != 0f || !c.claim(i)) return;
        fetchAspect(iv, i);
    }

    private void fetchAspect(ImageView iv, int i) {
        try {
            renderThread.execute(() -> {
                AspectCache pageAspects = aspects;
                if (destroyed || pageAspects == null || pageAspects.get(i) != 0f) return;
                float a = DEFAULT_ASPECT;
                synchronized (renderLock) {
                    PdfRenderer r = renderer;
                    if (destroyed || r == null) return;
                    try (PdfRenderer.Page p = r.openPage(i)) {
                        a = pageAspect(p.getWidth(), p.getHeight());
                    } catch (RuntimeException e) {
                        a = DEFAULT_ASPECT;
                    }
                }
                pageAspects.put(i, a);
                runOnUiThread(() -> {
                    if (!destroyed && Integer.valueOf(i).equals(iv.getTag())) setPageHeight(iv, i);
                });
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    /** Sets iv's height from the cached aspect of the page it shows; a no-op until that aspect is known. */
    private void setPageHeight(ImageView iv, int i) {
        ViewGroup.LayoutParams lp = iv.getLayoutParams();
        if (lp == null) return;
        int h = Math.max(1, Math.round(pageWidth() * aspect(i)));
        if (lp.height != h) {
            lp.height = h;
            iv.setLayoutParams(lp);
        }
    }

    /** Computes safe ARGB_8888 render dimensions bounded by width, height, and total pixel budget. */
    static int[] renderSize(int requestedWidth, int pageWidth, int pageHeight) {
        if (requestedWidth <= 0 || pageWidth <= 0 || pageHeight <= 0) return null;
        double w = Math.min(requestedWidth, MAX_RENDER_WIDTH);
        double ratio = (double) pageHeight / pageWidth;
        double h = w * ratio;
        if (h > MAX_RENDER_HEIGHT) {
            double scale = MAX_RENDER_HEIGHT / h;
            w *= scale;
            h = MAX_RENDER_HEIGHT;
        }
        if (w * h > MAX_RENDER_PIXELS) {
            double scale = Math.sqrt(MAX_RENDER_PIXELS / (w * h));
            w *= scale;
            h *= scale;
        }
        int rw = Math.max(1, Math.min(MAX_RENDER_WIDTH, (int) Math.floor(w)));
        int rh = Math.max(1, Math.min(MAX_RENDER_HEIGHT, (int) Math.floor(h)));
        while ((long) rw * rh > MAX_RENDER_PIXELS) {
            if (rw >= rh && rw > 1) rw = Math.max(1, rw / 2);
            else if (rh > 1) rh = Math.max(1, rh / 2);
            else break;
        }
        return new int[]{rw, rh};
    }

    /** Renders page i in the background and puts it in iv if iv still shows that page. */
    private void render(ImageView iv, int i, int width) {
        if (destroyed) return;
        try {
            renderThread.execute(() -> {
                if (destroyed || !Integer.valueOf(i).equals(iv.getTag())) return; // row reused, or screen gone
                String k = key(i, width);
                Bitmap bm = cache.get(k);
                if (bm == null) {
                    bm = renderPage(i, width);
                    if (bm == null) return;
                    if (destroyed) { bm.recycle(); return; }
                    cache.put(k, bm);
                }
                Bitmap done = bm;
                runOnUiThread(() -> {
                    if (destroyed || !Integer.valueOf(i).equals(iv.getTag())) return;
                    iv.setImageBitmap(done);
                    setPageHeight(iv, i); // aspect may have loaded after this row was measured
                });
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private static Bitmap renderBitmap(PdfRenderer.Page p, int rw, int rh) {
        // PdfRenderer only supports ARGB_8888; size bounds and OOM retry keep allocations safe.
        Bitmap bm = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888);
        try {
            bm.eraseColor(Color.WHITE);
            p.render(bm, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            return bm;
        } catch (Throwable t) {
            bm.recycle();
            throw t;
        }
    }

    // Only ever called on the render thread; renderLock is belt-and-braces alongside that confinement
    // (and serializes against closeRenderer). The UI thread never takes renderLock.
    private Bitmap renderPage(int i, int width) {
        synchronized (renderLock) {
            if (destroyed) return null;
            PdfRenderer r = renderer;
            if (r == null) return null;
            try (PdfRenderer.Page p = r.openPage(i)) {
                AspectCache c = aspects;
                if (c != null) c.put(i, pageAspect(p.getWidth(), p.getHeight()));
                int[] size = renderSize(width, p.getWidth(), p.getHeight());
                if (size == null) return null;
                try {
                    return renderBitmap(p, size[0], size[1]);
                } catch (OutOfMemoryError e) {
                    cache.evictAll();
                    try {
                        return renderBitmap(p, Math.max(1, size[0] / 2), Math.max(1, size[1] / 2));
                    } catch (OutOfMemoryError | RuntimeException retryErr) {
                        return null;
                    }
                }
            } catch (RuntimeException e) {
                return null;
            }
        }
    }

    /**
     * Jumps to the remembered page after the list has its final width. applyWidth() calls
     * notifyDataSetChanged(), which resets a selection made earlier in onCreate, so this has to run after it.
     */
    private void restorePage() {
        if (restorePage < 0) return;
        final int target = restorePage;
        restorePage = -1;
        pages.post(() -> jump(target));
    }

    private void resize(int width) {
        int oldWidth = viewportWidth;
        int page = currentPage();
        View top = pages.getChildAt(page - pages.getFirstVisiblePosition());
        float ratio = oldWidth > 0 ? (float) width / oldWidth : 1f;
        int offset = top == null ? 0 : Math.round((top.getTop() - pages.getPaddingTop()) * ratio);
        int x = Math.round(scroller.getScrollX() * ratio);
        viewportWidth = width;
        applyWidth();
        if (oldWidth == 0) restorePage();
        else {
            jumpTarget = page;
            pages.setSelectionFromTop(page, Math.min(0, offset));
            scroller.post(() -> scroller.scrollTo(x, 0));
        }
    }

    private void jump(int page) {
        if (page < 0 || page >= totalPages || destroyed) return;
        jumpTarget = page;
        pages.setSelectionFromTop(page, 0);
        scroller.scrollTo(0, 0);
        updatePageControls(page);
    }

    /** Sets the list's width for the current zoom. */
    private void applyWidth() {
        ViewGroup.LayoutParams lp = pages.getLayoutParams();
        lp.width = Math.round(viewportWidth * zoom);
        pages.setLayoutParams(lp);
        ((BaseAdapter) pages.getAdapter()).notifyDataSetChanged();
    }

    /** Changes zoom, keeping the point under (focusX, focusY) of the visible area roughly in place. */
    private void setZoom(float z, float focusX, float focusY) {
        z = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, z));
        if (Math.abs(z - zoom) < 0.01f || viewportWidth == 0) return;
        float ratio = z / zoom;
        int first = pages.getFirstVisiblePosition();
        View top = pages.getChildAt(0);
        int topOffset = top == null ? 0 : top.getTop();
        int newScrollX = Math.max(0, Math.round((scroller.getScrollX() + focusX) * ratio - focusX));
        // Keep the same spot of the first visible page under the focus point vertically.
        int newTop = Math.round(focusY - (focusY - topOffset) * ratio);
        jumpTarget = -1;
        zoom = z;
        applyWidth();
        pages.setSelectionFromTop(first, newTop);
        scroller.post(() -> scroller.scrollTo(newScrollX, 0));
        updateZoomControls();
    }

    private void updateZoomControls() {
        if (zoomOut == null) return;
        zoomOut.setEnabled(zoom > MIN_ZOOM);
        zoomOut.setAlpha(zoom > MIN_ZOOM ? 1f : .4f);
        zoomIn.setEnabled(zoom < MAX_ZOOM);
        zoomIn.setAlpha(zoom < MAX_ZOOM ? 1f : .4f);
    }

    private void movePage(int direction) {
        jump(currentPage() + direction);
    }

    private void updatePageControls(int position) {
        if (pageCount == null) return;
        int total = totalPages;
        int current = Math.max(0, Math.min(position, Math.max(0, total - 1)));
        if (spokenPage >= 0 && current != spokenPage) voice.stop();
        if (bookmark != null && !bookmark.showsPage(current)) {
            bookmark.show(document.atPage(current));
        }
        String positionText = getString(R.string.pdf_position, total == 0 ? 0 : current + 1, total);
        pageCount.setText(positionText);
        pageCount.setContentDescription(getString(R.string.pdf_jump_hint, positionText));
        previous.setEnabled(current > 0);
        previous.setAlpha(current > 0 ? 1f : .4f);
        next.setEnabled(current + 1 < total);
        next.setAlpha(current + 1 < total ? 1f : .4f);
    }

    /**
     * Horizontal scroller around the page list that also handles pinch and double-tap zoom. While two fingers
     * are down, the list is scaled as a live preview; the new zoom is applied when the pinch ends.
     */
    private final class ZoomScroller extends HorizontalScrollView {
        private boolean scaling;
        private float pinch = 1f, focusX, focusY;
        private final ScaleGestureDetector scale = new ScaleGestureDetector(PdfActivity.this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector d) {
                scaling = true;
                pinch = 1f;
                focusX = d.getFocusX();
                focusY = d.getFocusY();
                pages.setPivotX(getScrollX() + focusX);
                pages.setPivotY(focusY);
                return true;
            }
            @Override public boolean onScale(ScaleGestureDetector d) {
                pinch = Math.max(MIN_ZOOM / zoom, Math.min(MAX_ZOOM / zoom, pinch * d.getScaleFactor()));
                pages.setScaleX(pinch);
                pages.setScaleY(pinch);
                return true;
            }
            @Override public void onScaleEnd(ScaleGestureDetector d) {
                pages.setScaleX(1f);
                pages.setScaleY(1f);
                setZoom(zoom * pinch, focusX, focusY);
            }
        });
        private final GestureDetector taps = new GestureDetector(PdfActivity.this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDoubleTap(MotionEvent e) {
                setZoom(zoom > 1.01f ? 1f : 2f, e.getX(), e.getY());
                return true;
            }
        });

        ZoomScroller() { super(PdfActivity.this); }

        // HorizontalScrollView measures its child with an unspecified width; the page list needs exactly
        // (viewport width x zoom), and the full height.
        @Override protected void measureChild(View child, int widthSpec, int heightSpec) { measureExactly(child, widthSpec, heightSpec); }
        @Override protected void measureChildWithMargins(View child, int widthSpec, int widthUsed, int heightSpec, int heightUsed) {
            measureExactly(child, widthSpec, heightSpec);
        }
        private void measureExactly(View child, int widthSpec, int heightSpec) {
            int w = child.getLayoutParams().width > 0 ? child.getLayoutParams().width : MeasureSpec.getSize(widthSpec);
            child.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightSpec), MeasureSpec.EXACTLY));
        }

        @Override public boolean dispatchTouchEvent(MotionEvent ev) {
            scale.onTouchEvent(ev);
            if (!scaling) taps.onTouchEvent(ev);
            if (ev.getPointerCount() > 1 || scaling) {
                if (ev.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
                    // Stop the list's own scroll or fling when the second finger lands.
                    MotionEvent cancel = MotionEvent.obtain(ev);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                }
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) scaling = false;
                return true;
            }
            return super.dispatchTouchEvent(ev);
        }
    }

    /**
     * Marks the activity destroyed and queues the renderer close on the render thread, behind any
     * in-flight render. The UI thread never waits for that render and never closes the renderer
     * underneath it: queued work sees destroyed and bails out, the in-flight page finishes on its
     * own thread, then closeRenderer runs. shutdown() (not shutdownNow) lets that queued close run
     * while rejecting any new work.
     */
    @Override protected void onDestroy() {
        destroyed = true;
        if (voice != null) voice.stop();
        if (tools != null) tools.close();
        try {
            renderThread.execute(this::closeRenderer);
        } catch (RejectedExecutionException ignored) {
            // Already shut down by an earlier onDestroy, which queued the close; nothing to do.
        }
        renderThread.shutdown();
        cache.evictAll();
        super.onDestroy();
    }

    /** Runs on the render thread only, so it can never race a page render on another thread. */
    private void closeRenderer() {
        synchronized (renderLock) {
            PdfRenderer r = renderer;
            renderer = null;
            if (r != null) {
                try { r.close(); } catch (Exception ignored) {}
            }
            ParcelFileDescriptor f = fd;
            fd = null;
            if (f != null) {
                try { f.close(); } catch (Exception ignored) {}
            }
        }
    }
}
