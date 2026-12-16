package cc.esdy.ark;

import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import cc.esdy.ark.ui.ArkUi;

/** Shared bottom bar. A modal window leaves the underlying search or reader laid out in place. */
final class QuickNavigation {
    enum Item {
        SEARCH, LIBRARY, DOWNLOADS, CHECK, MAP, NEARBY, IMPORT, BACKUP;

        boolean tab() { return this == SEARCH || this == LIBRARY || this == DOWNLOADS; }
    }

    private static final int LIME = 0xffd2ff78, FOG = 0xffb3c1b9, WHITE = 0xfff6f8f0, INK = 0xff132616;
    private static final Binder INTERNAL = new Binder();
    private final ArkActivity host;
    private final ArkUi ui;
    private final int dock, tile;
    private final LinearLayout bar;
    private Dialog drawer;
    private Runnable refresh;
    private LibrarySearchWork scans;
    private Consumer<Readiness> display;

    QuickNavigation(ArkActivity host, ArkUi ui, LinearLayout root, Item selected) {
        this.host = host;
        this.ui = ui;
        dock = host.getColor(R.color.dock);
        tile = host.getColor(R.color.tile);
        bar = ui.row();
        root.addView(bar);
        select(selected);
        insets(host.getWindow(), root, bar);
    }

    // The dock, rather than the paper behind it, continues under the system gesture handle.
    @SuppressWarnings("deprecation")
    private void insets(Window window, View root, View bottom) {
        window.setNavigationBarColor(dock);
        View decor = window.getDecorView();
        decor.setSystemUiVisibility(decor.getSystemUiVisibility() & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int left, top, right, base, keyboard = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                left = bars.left; top = bars.top; right = bars.right; base = bars.bottom;
                keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom;
            } else {
                left = insets.getSystemWindowInsetLeft(); top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight(); base = insets.getSystemWindowInsetBottom();
                if (base > ui.dp(100)) keyboard = base;
            }
            boolean typing = keyboard > 0 && keyboard >= base;
            v.setPadding(left, top, right, typing ? keyboard : 0);
            bottom.setVisibility(typing ? View.GONE : View.VISIBLE);
            bottom.setPadding(ui.dp(7), ui.dp(4), ui.dp(7), ui.dp(4) + base);
            return Build.VERSION.SDK_INT >= 30 ? WindowInsets.CONSUMED : insets.consumeSystemWindowInsets();
        });
    }

    void select(Item active) { fillBar(bar, active, false); }

    private void fillBar(LinearLayout row, Item active, boolean expanded) {
        int focused = row.indexOfChild(row.getFocusedChild());
        row.removeAllViews();
        row.setBackgroundColor(dock);
        row.setGravity(Gravity.CENTER_VERTICAL);
        tab(row, "search", R.string.search, active == Item.SEARCH, Item.SEARCH);
        tab(row, "library", R.string.library, active == Item.LIBRARY, Item.LIBRARY);
        tab(row, "download", R.string.downloads, active == Item.DOWNLOADS, Item.DOWNLOADS);
        View line = new View(host);
        line.setBackgroundColor(0x28f4fff0);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ui.dp(1), ui.dp(32));
        p.setMargins(ui.dp(4), 0, ui.dp(4), 0);
        row.addView(line, p);
        tab(row, expanded ? "down" : "grid", expanded ? R.string.close : R.string.tools, expanded, null);
        if (focused >= 0) row.getChildAt(focused).requestFocus();
    }

    private void tab(LinearLayout row, String icon, int label, boolean on, Item item) {
        boolean tools = item == null;
        int color = tools ? (on ? INK : WHITE) : (on ? LIME : FOG);
        LinearLayout button = ui.column();
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(ui.dp(57));
        FrameLayout glyph = new FrameLayout(host);
        glyph.addView(ui.icon(icon, color, 22), new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER));
        if (tools && !on) {
            glyph.addView(ui.icon("up", LIME, 12), new FrameLayout.LayoutParams(ui.dp(12), ui.dp(12), Gravity.END));
        }
        button.addView(glyph, new LinearLayout.LayoutParams(ui.dp(52), ui.dp(22)));
        TextView text = ui.text(host.getString(label), 12, color, true);
        text.setMaxLines(1);
        text.setAutoSizeTextTypeUniformWithConfiguration(ui.dp(10), Math.max(ui.dp(11), Math.round(text.getTextSize())),
                1, android.util.TypedValue.COMPLEX_UNIT_PX);
        text.setGravity(Gravity.CENTER);
        ui.add(button, text, 5);
        ui.clickable(button, tools && on ? LIME : dock, 14, v -> {
            if (tools && !on) open();
            else {
                dismiss();
                if (!tools) go(item);
            }
        });
        button.setSelected(on);
        ArkUi.group(button, host.getString(tools && on ? R.string.tools_close : label));
        row.addView(button, new LinearLayout.LayoutParams(0, -2, item == Item.DOWNLOADS ? 1.16f : 1f));
    }

    private void go(Item item) {
        if (host instanceof MainActivity) {
            ((MainActivity) host).navigate(item);
            return;
        }
        if (item == Item.IMPORT) {
            String reason = LibraryTransfers.importBlocked(host);
            if (reason != null) {
                android.widget.Toast.makeText(host, reason, android.widget.Toast.LENGTH_LONG).show();
                return;
            }
        }
        launch(host, item);
    }

    /** A temporary tool or a reader above an editor/cart must have a way back. */
    static void launch(ArkActivity host, Item item) {
        Bundle route = new Bundle();
        route.putBinder("internal", INTERNAL);
        route.putString("destination", item.name());
        Intent intent = new Intent(host, MainActivity.class).putExtras(route).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (item.tab() && !host.keepParent()) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        host.startActivity(intent);
    }

    /** The launcher is exported. Only accept a route issued by this running app. */
    static Item destination(Intent intent) {
        Bundle extras = intent.getExtras();
        if (extras == null || extras.getBinder("internal") != INTERNAL)
            return NotificationIntents.destination(intent.getAction());
        return Item.valueOf(extras.getString("destination"));
    }

    void dismiss() {
        if (drawer != null) drawer.dismiss();
    }

    private void open() {
        if (drawer != null) return;
        Dialog dialog = new Dialog(host, android.R.style.Theme_Material_NoActionBar);
        dialog.setTitle(R.string.tools);
        drawer = dialog;
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setStatusBarColor(Color.TRANSPARENT);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.5f);
        LinearLayout root = ui.column();
        root.setGravity(Gravity.BOTTOM);
        root.setOnClickListener(v -> dismiss());
        root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout sheet = ui.column();
        sheet.setClickable(true);
        float r = ui.dp(27);
        GradientDrawable background = ui.bg(dock, 0);
        background.setCornerRadii(new float[]{r,r, r,r, 0,0, 0,0});
        sheet.setBackground(background);
        sheet.setPadding(ui.dp(19), ui.dp(10), ui.dp(19), 0);
        sheet.addView(grip());
        ScrollView scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = ui.column();
        body.setPadding(0, ui.dp(8), 0, ui.dp(12));
        body.addView(banner(dialog));
        LinearLayout grid = ui.row();
        shortcut(grid, "map", R.string.tools_map, () -> go(Item.MAP));
        shortcut(grid, "cards", R.string.shelf_study, () -> host.startActivity(new Intent(host, StudyActivity.class)));
        shortcut(grid, "nearby", R.string.tools_nearby, () -> go(Item.NEARBY));
        ui.add(body, grid, 13);
        body.addView(ui.space(10));
        link(body, "bookmark", R.string.tools_saved, host::openBookmarks);
        link(body, "storage", R.string.import_drive, () -> go(Item.IMPORT));
        link(body, "backup", R.string.tools_backup, () -> go(Item.BACKUP));
        scroll.addView(body);
        sheet.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));
        LinearLayout bottom = ui.row();
        fillBar(bottom, null, true);
        // Let the sheet shrink on short displays while keeping Close and the bar reachable.
        LinearLayout panel = ui.column();
        panel.addView(sheet, new LinearLayout.LayoutParams(-1, -2, 1));
        panel.addView(bottom);
        root.addView(panel, new LinearLayout.LayoutParams(-1, -2));
        insets(window, root, bottom);
        dialog.setContentView(root);
        dialog.show();
        sheet.setTranslationY(ui.dp(42));
        sheet.animate().translationY(0).setDuration(190).start();
    }

    // A drag is an alternative to the labelled Close button, not a separate click action.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private View grip() {
        LinearLayout grip = ui.column();
        grip.setGravity(Gravity.CENTER_HORIZONTAL);
        View handle = new View(host);
        handle.setBackground(ui.bg(0x45ffffff, 2));
        grip.addView(handle, new LinearLayout.LayoutParams(ui.dp(39), ui.dp(4)));
        LinearLayout title = ui.row();
        TextView label = ui.heading(host.getString(R.string.tools), 27);
        label.setTextColor(WHITE);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setLetterSpacing(-.03f);
        title.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        title.addView(ui.iconButton("close", host.getString(R.string.tools_close), WHITE, tile, v -> dismiss()));
        ui.add(grip, title, 5);
        grip.setOnTouchListener(new View.OnTouchListener() {
            private float start;
            @Override public boolean onTouch(View view, MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) start = e.getRawY();
                if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                    if (e.getRawY() - start > ui.dp(36)) dismiss();
                    else view.performClick();
                }
                return true;
            }
        });
        return grip;
    }

    private View banner(Dialog owner) {
        FrameLayout frame = new FrameLayout(host);
        frame.setClipToOutline(true);
        ImageView beacon = new ImageView(host);
        beacon.setImageResource(R.drawable.offline_beacon);
        beacon.setScaleType(ImageView.ScaleType.FIT_END);
        android.content.res.Configuration config = host.getResources().getConfiguration();
        int artWidth = config.screenWidthDp / config.fontScale < 310 ? 78 : 116;
        frame.addView(beacon, new FrameLayout.LayoutParams(ui.dp(artWidth), -1, Gravity.END | Gravity.BOTTOM));
        LinearLayout copy = ui.column();
        copy.setGravity(Gravity.CENTER_VERTICAL);
        copy.setMinimumHeight(ui.dp(115));
        copy.setPaddingRelative(ui.dp(15), ui.dp(12), ui.dp(artWidth), ui.dp(12));
        LinearLayout tag = ui.row();
        tag.addView(ui.icon("shield", INK, 15));
        TextView caption = ui.text(host.getString(R.string.shelf_readiness), 11, INK, true);
        caption.setAllCaps(true);
        caption.setLetterSpacing(.055f);
        caption.setPaddingRelative(ui.dp(5), 0, ui.dp(5), 0);
        tag.addView(caption, new LinearLayout.LayoutParams(-2, -2, 1));
        tag.addView(ui.icon("out", INK, 13));
        copy.addView(tag);
        TextView title = ui.text(host.getString(R.string.tools_check), 25, INK, true);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLetterSpacing(-.035f);
        ui.add(copy, title, 6);
        TextView detail = ui.text(host.getString(R.string.readiness_loading), 13, INK, false);
        ui.add(copy, detail, 5);
        frame.addView(copy);
        ui.clickable(frame, LIME, 15, v -> { dismiss(); go(Item.CHECK); });
        ArkUi.group(frame, host.getString(R.string.shelf_readiness));

        // Count readable items, including books in whole subjects. A removed card or
        // a missing file must not look ready just because it passed an earlier check.
        display = files -> {
            if (drawer != owner || !owner.isShowing() || host.isDestroyed()) return;
            int heading = R.string.tools_check;
            String summary;
            if (files == null) summary = host.getString(R.string.storage_manage);
            else if (files.missingFiles > 0) summary = host.quantity(R.plurals.readiness_missing, files.missingFiles);
            else {
                int books = files.readableBooks();
                boolean map = files.map == Readiness.MapState.AVAILABLE;
                heading = books > 0 || map ? R.string.tools_ready : R.string.tools_empty;
                summary = books > 0 ? host.quantity(R.plurals.individual_books, books) : "";
                if (map) summary += (books > 0 ? " · " : "") + host.getString(R.string.india);
                if (summary.isEmpty()) summary = host.getString(R.string.tools_empty_detail);
            }
            if (host.getString(heading).contentEquals(title.getText()) && summary.contentEquals(detail.getText())) return;
            title.setText(heading);
            detail.setText(summary);
            ArkUi.group(frame, host.getString(R.string.shelf_readiness) + ", " + title.getText() + ", " + summary);
        };
        // Main already scans for the shelf. Readers only need a worker while their drawer is open.
        ExecutorService worker = host instanceof MainActivity ? null : Executors.newSingleThreadExecutor();
        if (worker == null) ((MainActivity) host).requestSnapshot();
        else {
            scans = new LibrarySearchWork(worker, host::runOnUiThread);
            refresh = () -> scans.start(request -> {
                Readiness files = inventory();
                request.post(() -> {
                    if (drawer != owner || !owner.isShowing()) return;
                    display.accept(files);
                    bar.postDelayed(refresh, 5_000);
                });
            });
            resume();
        }
        owner.setOnDismissListener(d -> {
            if (drawer == owner) {
                pause();
                drawer = null;
                refresh = null;
                scans = null;
                display = null;
            }
            if (worker != null) worker.shutdownNow();
        });
        return frame;
    }

    void libraryUpdated(LibrarySnapshot snapshot) {
        if (display != null) display.accept(snapshot.storageAvailable ? snapshot.files : null);
    }

    boolean isOpen() { return drawer != null && drawer.isShowing(); }

    void resume() {
        if (refresh != null) {
            bar.removeCallbacks(refresh);
            bar.post(refresh);
        }
    }

    void pause() {
        if (refresh != null) {
            bar.removeCallbacks(refresh);
            scans.cancel();
        }
    }

    private Readiness inventory() {
        LibraryEngine engine = LibraryEngine.get(host);
        File pack = engine.packDir();
        try {
            if (!engine.storageAvailable()) return null;
            Readiness files = new Readiness(engine.catalog, engine.torrentIndex(), engine.selected(), engine.verified(), pack);
            return engine.storageAvailable() && pack.equals(engine.packDir()) ? files : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private void shortcut(LinearLayout grid, String icon, int label, Runnable action) {
        LinearLayout button = ui.column();
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(ui.dp(83));
        button.addView(ui.icon(icon, LIME, 25));
        TextView text = ui.text(host.getString(label), 14, WHITE, true);
        text.setGravity(Gravity.CENTER);
        ui.add(button, text, 8);
        ui.clickable(button, tile, 15, v -> { dismiss(); action.run(); });
        ArkUi.group(button, host.getString(label));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        if (grid.getChildCount() > 0) p.setMarginStart(ui.dp(8));
        grid.addView(button, p);
    }

    private void link(LinearLayout body, String icon, int label, Runnable action) {
        View line = ui.divider();
        line.setBackgroundColor(0x18ffffff);
        body.addView(line);
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(51));
        row.addView(ui.icon(icon, LIME, 20));
        TextView text = ui.text(host.getString(label), 15, WHITE, true);
        text.setPaddingRelative(ui.dp(13), ui.dp(6), ui.dp(8), ui.dp(6));
        row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(ui.icon("next", FOG, 17));
        ui.clickable(row, dock, 8, v -> { dismiss(); action.run(); });
        ArkUi.group(row, host.getString(label));
        body.addView(row);
    }
}
