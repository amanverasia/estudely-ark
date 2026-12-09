package cc.esdy.ark;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Window;
import android.view.WindowManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.kiwix.libkiwix.JNIKiwix;

/** Bookshelf, subject catalogue and live downloads. LibraryEngine remains the source of truth. */
public class MainActivity extends ArkActivity {
    private enum Screen { LIBRARY, SUBJECTS, DOWNLOADS }
    private LibraryEngine engine;
    private ArkUi style;
    private SharedPreferences presentation;
    private Screen screen = Screen.LIBRARY;
    private boolean savedOnly, alive, storageBusy;
    private final Set<String> pending = new HashSet<>();
    private final Map<Screen, Integer> scrollPositions = new HashMap<>();
    private LinearLayout root, body, footer, navigation;
    private ScrollView scroll;
    private Dialog sheetDialog, moveDialog;
    private Snapshot snapshot;
    private String renderedKey = "";
    /** Newest reading-history stamp, so returning from the reader can add a "Continue reading" row. */
    private String historyKey;
    private final List<Consumer<Snapshot>> bindings = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private final Consumer<String> listener = message -> ui.post(this::requestSnapshot);

    private static final class Snapshot {
        final List<ModuleCatalog.Module> ready = new ArrayList<>(), incomplete = new ArrayList<>();
        final Set<String> selected = new HashSet<>();
        final Map<String, LibraryEngine.State> states = new LinkedHashMap<>();
        final Map<String, Long> done = new HashMap<>();
        LibraryEngine.Metrics metrics = new LibraryEngine.Metrics();
        long free, uploaded;
        boolean running, paused, limited, wifi, mobile, sharing, storageAvailable, moving, recovering, moveRecoveryPending;
        String checking, message, storageName, recoveryMessage;
        long bytes(ModuleCatalog.Module m) {
            return states.get(m.id) == LibraryEngine.State.READY ? m.bytes : Math.min(m.bytes, Math.max(0, done.getOrDefault(m.id, 0L)));
        }
    }

    static void edgeToEdge(Activity a, View root) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            }
            // Android 8-10: the same system-bar insets through the older API.
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
    }

    static String gb(long bytes) {
        return bytes >= 1e9 ? String.format(Locale.getDefault(), "%.1f GB", bytes / 1e9)
                : String.format(Locale.getDefault(), "%.0f MB", bytes / 1e6);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        new JNIKiwix(this);
        engine = LibraryEngine.get(this);
        style = new ArkUi(this);
        style.applyWindow(this);
        Uri orphanTree = ImportService.savedTree(this);
        if (orphanTree != null && !ImportService.isRunning()) ImportService.releaseOrphan(this, orphanTree);
        presentation = getPreferences(MODE_PRIVATE);
        pending.addAll(presentation.getStringSet("subjectDraft", new HashSet<>()));
        pending.removeIf(id -> engine.catalog.find(id) == null);
        if (state != null) {
            try { screen = Screen.valueOf(state.getString("screen", "LIBRARY")); } catch (IllegalArgumentException ignored) {}
            savedOnly = state.getBoolean("savedOnly");
            for (Screen s : Screen.values()) scrollPositions.put(s, state.getInt("scroll:" + s.name()));
        }
        snapshot = readSnapshot();
        buildShell();
        render(true);
        BackCompat.register(this, this::handleBack);
        if (engine.sharingOn()) SeedJob.schedule(this, true);
        if (BuildConfig.DEBUG) handleTestIntent(getIntent());
    }

    private void buildShell() {
        root = style.column();
        root.setBackgroundColor(style.paper);
        edgeToEdge(this, root);
        LinearLayout header = style.row();
        header.setPadding(dp(22), dp(3), dp(12), dp(3));
        TextView brand = style.text("ark.", 25, style.ink, true);
        brand.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        SpannableString wordmark = new SpannableString("ark.");
        wordmark.setSpan(new ForegroundColorSpan(style.blue), 3, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        brand.setText(wordmark);
        header.addView(brand);
        TextView by = style.text("Estudely", 11, style.muted, false);
        by.setPadding(dp(10), dp(5), 0, 0);
        header.addView(by, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        header.addView(style.iconButton("settings", "Library settings", v -> showSettings()));
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(58)));
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        body = style.column();
        body.setPadding(dp(22), dp(12), dp(22), dp(18));
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        footer = style.column();
        footer.setPadding(dp(22), dp(8), dp(22), dp(12));
        root.addView(footer);
        navigation = style.row();
        navigation.setPadding(dp(5), dp(6), dp(5), dp(6));
        navigation.setBackground(style.bg(style.card, 20, style.line));
        LinearLayout.LayoutParams navParams = new LinearLayout.LayoutParams(-1, -2);
        navParams.setMargins(dp(13), dp(3), dp(13), dp(11));
        root.addView(navigation, navParams);
        setContentView(root);
    }

    private Snapshot readSnapshot() {
        Snapshot s = new Snapshot();
        s.selected.addAll(engine.selected());
        long[] done = engine.moduleDone(engine.catalog.modules);
        for (int i = 0; i < engine.catalog.modules.size(); i++) {
            ModuleCatalog.Module m = engine.catalog.modules.get(i);
            LibraryEngine.State state = engine.state(m);
            s.states.put(m.id, state);
            s.done.put(m.id, done[i]);
            if (state == LibraryEngine.State.READY) s.ready.add(m);
            else if (s.selected.contains(m.id)) s.incomplete.add(m);
        }
        s.running = DownloadService.isRunning(); s.paused = engine.pausedByUser(); s.limited = engine.pausedByLimit();
        s.wifi = LibraryEngine.unmetered(this); s.mobile = engine.mobileDataAllowed();
        s.sharing = engine.sharingOn(); s.uploaded = engine.uploaded();
        s.storageAvailable = engine.storageAvailable(); s.moving = engine.isMoving() || LibraryMoveService.isRunning();
        s.recovering = engine.isRecovering(); s.moveRecoveryPending = engine.moveNeedsRecovery();
        s.storageName = engine.storageName(); s.recoveryMessage = engine.recoveryMessage();
        s.free = s.storageAvailable ? engine.allocatableBytes() : 0;
        s.checking = engine.checkingModule(); s.message = engine.latestMessage();
        s.metrics = engine.metrics();
        if (s.checking == null && s.states.containsValue(LibraryEngine.State.CHECKING)) s.checking = "torrent";
        return s;
    }

    private void requestSnapshot() {
        if (!alive || isDestroyed() || !refreshing.compareAndSet(false, true)) return;
        background.execute(() -> {
            try {
                Snapshot next = readSnapshot();
                ui.post(() -> {
                    refreshing.set(false);
                    if (isDestroyed()) return;
                    snapshot = next;
                    if (pending.removeAll(next.selected)) saveDraft();
                    render(false);
                });
            } catch (RuntimeException e) { ui.post(() -> refreshing.set(false)); }
        });
    }

    private String layoutKey() {
        return screen + ":" + savedOnly + ":" + snapshot.states + ":" + snapshot.running + ":" + snapshot.paused
                + ":" + snapshot.wifi + ":" + snapshot.mobile + ":" + snapshot.checking + ":" + pending + ":" + storageBusy
                + ":" + snapshot.storageName + ":" + snapshot.storageAvailable + ":" + snapshot.moving
                + ":" + snapshot.moveRecoveryPending + ":" + snapshot.recoveryMessage
                + ":" + ImportService.isRunning();
    }

    private void render(boolean force) {
        if (body == null || isDestroyed()) return;
        String key = layoutKey();
        if (!force && key.equals(renderedKey)) { updateBindings(); return; }
        int y = scrollPositions.getOrDefault(screen, scroll.getScrollY());
        if (!renderedKey.isEmpty()) y = scroll.getScrollY();
        renderedKey = key;
        bindings.clear(); body.removeAllViews(); footer.removeAllViews(); navigation.removeAllViews();
        footer.setVisibility(screen == Screen.SUBJECTS && !savedOnly ? View.VISIBLE : View.GONE);
        if (screen == Screen.LIBRARY) buildLibrary();
        else if (screen == Screen.SUBJECTS) buildSubjects();
        else buildDownloads();
        buildNavigation();
        updateBindings();
        final int restore = y;
        scroll.post(() -> scroll.scrollTo(0, restore));
    }

    private void updateBindings() { for (Consumer<Snapshot> binding : bindings) binding.accept(snapshot); }

    private void show(Screen next) {
        scrollPositions.put(screen, scroll.getScrollY());
        screen = next;
        renderedKey = "";
        render(true);
        scroll.post(() -> scroll.scrollTo(0, scrollPositions.getOrDefault(next, 0)));
    }

    private void heading(String text, String description) {
        TextView title = style.text(text, 32, style.ink, true);
        title.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        title.setLetterSpacing(-.035f);
        body.addView(title);
        if (description != null) {
            TextView intro = style.text(description, 12, style.muted, false);
            add(body, intro, 9);
        }
    }

    private void buildLibrary() {
        heading("Your bookshelf.", null);
        if (!snapshot.storageAvailable || snapshot.moving) {
            LinearLayout notice = style.column();
            notice.setPadding(dp(15), dp(14), dp(15), dp(14));
            notice.setBackground(style.bg(style.soft, 14));
            String title = snapshot.recovering ? "Finishing interrupted move…"
                    : snapshot.moving ? "Moving your library…"
                    : snapshot.moveRecoveryPending ? "Library move needs attention" : snapshot.storageName + " unavailable";
            notice.addView(style.text(title, 15, style.ink, true));
            String explanation = snapshot.moving
                    ? "Keep your storage connected. Reading, downloads and sharing resume when the move finishes."
                    : snapshot.moveRecoveryPending ? snapshot.recoveryMessage
                    : "Reinsert the card to read or download. Your saved subjects have not been deleted or replaced.";
            TextView detail = style.text(explanation, 12, style.muted, false);
            add(notice, detail, 6);
            add(body, notice, 18);
        }
        if (ImportService.isRunning()) {
            LinearLayout card = style.column();
            card.setPadding(dp(15), dp(14), dp(15), dp(13));
            card.setBackground(style.bg(style.soft, 14));
            card.addView(style.text("Importing from your drive", 15, style.ink, true));
            ProgressBar bar = progressBar();
            add(card, bar, 10);
            TextView detail = style.text("", 12, style.muted, false);
            add(card, detail, 8);
            TextView cancel = style.button("Cancel import", false, v -> ImportService.cancel(this));
            add(card, cancel, 10);
            bindings.add(s -> {
                int pct = ImportService.progressPercent();
                bar.setProgress(pct < 0 ? 0 : pct);
                detail.setText(ImportService.progressText());
                cancel.setEnabled(!ImportService.isCancelRequested());
            });
            add(body, card, 16);
        }
        long stored = 0; for (ModuleCatalog.Module m : snapshot.ready) stored += m.bytes;
        TextView meta = style.text(snapshot.ready.size() + " " + plural(snapshot.ready.size(), "subject") + " ready"
                + (snapshot.ready.isEmpty() ? "" : " · " + gb(stored) + " saved"), 12, style.muted, false);
        add(body, meta, 10);
        if (!snapshot.ready.isEmpty()) {
            add(body, librarySearchBar(), 14);
            addRecentReading(body);
        }
        if (snapshot.ready.isEmpty()) {
            LinearLayout empty = style.column();
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(24), dp(34), dp(24), dp(30));
            empty.setBackground(style.bg(style.soft, 18));
            empty.addView(style.icon("book", style.blue, 54));
            TextView welcome = style.text("A little room for knowledge.", 20, style.ink, true);
            welcome.setGravity(Gravity.CENTER); add(empty, welcome, 18);
            TextView copy = style.text("Choose a subject, download it once, and keep reading without internet.", 14, style.muted, false);
            copy.setGravity(Gravity.CENTER); add(empty, copy, 11);
            add(empty, style.button("Choose your first subject", true, v -> openSubjects()), 22);
            if (snapshot.storageAvailable) add(empty, style.button("Import from USB or SD card", false, v -> startImportPicker()), 10);
            add(body, empty, 28);
        } else {
            section("Ready when you are", "All subjects", this::openSubjects);
            int columns = getResources().getConfiguration().fontScale > 1.25f
                    || getResources().getConfiguration().screenWidthDp < 340 ? 1 : 2;
            for (int i = 0; i < snapshot.ready.size(); i += columns) {
                LinearLayout row = style.row(); row.setGravity(Gravity.TOP);
                for (int j = 0; j < columns; j++) {
                    if (i + j >= snapshot.ready.size()) { row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1)); continue; }
                    ModuleCatalog.Module m = snapshot.ready.get(i + j);
                    LinearLayout tile = style.column();
                    View cover = style.cover(m, v -> openModule(m));
                    tile.addView(cover, new LinearLayout.LayoutParams(-1, -2));
                    TextView info = style.text(gb(m.bytes) + " · saved and checked", 11, style.muted, false);
                    add(tile, info, 10);
                    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
                    if (j > 0) p.leftMargin = dp(13);
                    row.addView(tile, p);
                }
                add(body, row, i == 0 ? 0 : 20);
            }
        }
        if (!snapshot.incomplete.isEmpty()) buildCompactDownload();
        add(body, style.button(snapshot.ready.isEmpty() ? "Browse all subjects" : "Find your next subject", false, v -> openSubjects()), 21);
        TextView note = style.text("Saved subjects work without internet.", 11, style.muted, false);
        note.setGravity(Gravity.CENTER); add(body, note, 12);
    }

    /** The entry point for searching every saved archive at once. */
    private View librarySearchBar() {
        LinearLayout bar = style.row();
        bar.setPadding(dp(13), dp(11), dp(13), dp(11));
        bar.setBackground(style.bg(style.card, 13, style.line));
        bar.addView(style.icon("search", style.muted, 19));
        TextView hint = style.text("Search every saved subject", 14, style.muted, false);
        hint.setPadding(dp(10), 0, 0, 0);
        bar.addView(hint, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(style.icon("next", style.blue, 17));
        style.clickable(bar, style.card, 13, v -> startActivity(new Intent(this, LibrarySearchActivity.class)));
        bar.setContentDescription("Search every saved subject");
        return bar;
    }

    /** The three most recent articles, so reopening a book lands where the reader left off. */
    private void addRecentReading(LinearLayout body) {
        List<ReadingHistory.Entry> recent = ReadingHistory.recent(this, 3);
        if (recent.isEmpty()) return;
        section("Continue reading", null, null);
        LinearLayout panel = panel();
        for (int i = 0; i < recent.size(); i++) {
            if (i > 0) panel.addView(style.divider());
            ReadingHistory.Entry entry = recent.get(i);
            LinearLayout row = style.row();
            row.setPadding(dp(13), dp(12), dp(11), dp(12));
            row.setMinimumHeight(dp(64));
            FrameLayout icon = new FrameLayout(this);
            icon.setBackground(style.bg(style.soft, 10));
            icon.addView(style.icon("book", style.blue, 19), new FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER));
            row.addView(icon, new LinearLayout.LayoutParams(dp(34), dp(38)));
            LinearLayout copy = style.column();
            copy.setPadding(dp(11), 0, dp(8), 0);
            TextView title = style.text(entry.title, 14, style.ink, true);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            copy.addView(title);
            TextView detail = style.text(entry.archiveTitle + " · continue reading", 11, style.muted, false);
            detail.setPadding(0, dp(4), 0, 0);
            copy.addView(detail);
            row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(style.icon("next", style.muted, 17));
            style.clickable(row, style.card, 12, v -> startActivity(new Intent(this, ZimActivity.class)
                    .putExtra("path", entry.archivePath)
                    .putExtra("entry", entry.entryPath)));
            row.setContentDescription("Continue reading " + entry.title + " in " + entry.archiveTitle);
            panel.addView(row);
        }
        add(body, panel, 10);
    }

    private void buildCompactDownload() {
        LinearLayout card = style.column(); card.setPadding(dp(13), dp(10), dp(7), dp(13));
        card.setBackground(style.bg(style.soft, 15));
        LinearLayout row = style.row();
        row.addView(style.icon(snapshot.incomplete.size() == 1 ? style.iconName(snapshot.incomplete.get(0)) : "download", style.blue, 24));
        LinearLayout copy = style.column(); copy.setPadding(dp(11), 0, 0, 0);
        copy.addView(style.text(downloadTitle(), 13, style.ink, true));
        TextView detail = style.text("", 11, style.muted, false); add(copy, detail, 4);
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(style.iconButton("next", "View downloads", v -> show(Screen.DOWNLOADS)));
        card.addView(row);
        ProgressBar progress = progressBar(); add(card, progress, 10);
        bindings.add(s -> { detail.setText(downloadStatus() + " · " + gb(totalDone()) + " of " + gb(totalWanted())); progress.setProgress(percent()); });
        add(body, card, 27);
    }

    private void buildSubjects() {
        heading("More to explore.", "Choose the parts you want to keep.\nEverything else can wait.");
        LinearLayout filters = style.row(); filters.setPadding(dp(4), dp(4), dp(4), dp(4));
        filters.setBackground(style.bg(style.soft, 12));
        filter(filters, "Available · " + (engine.catalog.modules.size() - snapshot.ready.size()), !savedOnly, false);
        filter(filters, "On this phone · " + snapshot.ready.size(), savedOnly, true);
        add(body, filters, 19);
        LinearLayout catalogue = panel();
        int count = 0;
        for (ModuleCatalog.Module m : engine.catalog.modules) {
            boolean ready = snapshot.states.get(m.id) == LibraryEngine.State.READY;
            if (savedOnly != ready) continue;
            if (count++ > 0) catalogue.addView(style.divider());
            catalogue.addView(subjectRow(m, ready));
        }
        if (count == 0) {
            TextView empty = style.text("Your downloaded subjects will appear here.", 14, style.muted, false);
            empty.setPadding(dp(16), dp(24), dp(16), dp(24)); catalogue.addView(empty);
        }
        add(body, catalogue, 15);
        if (!savedOnly) {
            LinearLayout total = style.row();
            TextView chosen = style.text(pending.size() + " " + plural(pending.size(), "subject") + " selected", 12, style.ink, true);
            total.addView(chosen, new LinearLayout.LayoutParams(0, -2, 1));
            long bytes = 0; for (String id : pending) { ModuleCatalog.Module m = engine.catalog.find(id); if (m != null) bytes += m.bytes; }
            total.addView(style.text(gb(bytes), 12, style.muted, false)); footer.addView(total);
            TextView download = style.button("Add to downloads", true, v -> addDownloads());
            download.setEnabled(!pending.isEmpty() && !storageBusy && snapshot.storageAvailable && !snapshot.moving);
            download.setAlpha(download.isEnabled() ? 1f : .45f);
            add(footer, download, 10);
            TextView note = style.text((snapshot.mobile ? "Mobile data allowed. " : "Wi-Fi only. ") + gb(snapshot.free) + " available.", 11, style.muted, false);
            note.setGravity(Gravity.CENTER); add(footer, note, 8);
        }
    }

    private View subjectRow(ModuleCatalog.Module m, boolean ready) {
        boolean active = snapshot.selected.contains(m.id) && !ready;
        boolean selected = pending.contains(m.id);
        LinearLayout row = style.row(); row.setPadding(dp(13), dp(13), dp(13), dp(13)); row.setMinimumHeight(dp(70));
        if (selected) row.setBackgroundColor(style.soft);
        FrameLayout icon = new FrameLayout(this); icon.setBackground(style.bg(subjectTint(m), 10));
        icon.addView(style.icon(style.iconName(m), subjectInk(m), 21), new FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER));
        row.addView(icon, new LinearLayout.LayoutParams(dp(36), dp(38)));
        LinearLayout words = style.column(); words.setPadding(dp(11), 0, dp(7), 0);
        words.addView(style.text(style.shortTitle(m), 13, style.ink, true));
        TextView subtitle = style.text("", 11, style.muted, false); add(words, subtitle, 4);
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        if (ready) {
            subtitle.setText(gb(m.bytes) + " · saved and checked");
            row.addView(style.icon("next", style.blue, 19));
            row.setOnClickListener(v -> openModule(m));
            row.setContentDescription(m.title + ", saved and checked, open subject");
        } else if (active) {
            subtitle.setText(gb(m.bytes));
            TextView status = style.text("", 11, style.blue, true); row.addView(status);
            bindings.add(s -> { subtitle.setText(gb(m.bytes) + " · " + moduleStatus(m)); status.setText(s.states.get(m.id) == LibraryEngine.State.CHECKING ? "Checking" : modulePercent(m) + "%"); });
            row.setOnClickListener(v -> show(Screen.DOWNLOADS));
            row.setContentDescription(m.title + ", in downloads, view progress");
        } else {
            subtitle.setText(gb(m.bytes) + (m.optional ? " · optional" : "") + " · " + conciseDescription(m));
            FrameLayout check = new FrameLayout(this);
            check.setBackground(style.bg(selected ? style.blue : style.card, 10, selected ? style.blue : style.line));
            if (selected) check.addView(style.icon("check", style.dark ? style.paper : android.graphics.Color.WHITE, 14), new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER));
            row.addView(check, new LinearLayout.LayoutParams(dp(20), dp(20)));
            row.setOnClickListener(v -> { if (pending.contains(m.id)) pending.remove(m.id); else pending.add(m.id); saveDraft(); render(true); });
            row.setSelected(selected);
            row.setContentDescription(m.title + ", " + gb(m.bytes) + ", " + (selected ? "selected, tap to deselect" : "tap to select"));
        }
        row.setFocusable(true);
        return row;
    }

    private String conciseDescription(ModuleCatalog.Module m) {
        switch (style.iconName(m)) {
            case "leaf": return "Food and gardening guides";
            case "code": return "Programming and computer manuals";
            case "health": return "Health books and nursing guides";
            case "map": return "Offline streets and place search";
            case "repair": return "Repair manuals and practical skills";
            default: return m.description;
        }
    }

    private void filter(LinearLayout filters, String title, boolean on, boolean saved) {
        TextView control = style.text(title, 12, on ? style.blue : style.muted, on);
        control.setGravity(Gravity.CENTER); control.setPadding(dp(5), dp(10), dp(5), dp(10)); control.setMinHeight(dp(44));
        if (on) control.setBackground(style.bg(style.card, 9));
        control.setOnClickListener(v -> { savedOnly = saved; scrollPositions.put(Screen.SUBJECTS, 0); scroll.scrollTo(0, 0); render(true); });
        control.setFocusable(true); control.setSelected(on);
        filters.addView(control, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void buildDownloads() {
        heading("Downloads.", snapshot.incomplete.isEmpty() ? "Your library, ready when you are." : "A little more knowledge, coming your way.");
        if (!snapshot.incomplete.isEmpty()) {
            LinearLayout card = panel(); card.setPadding(dp(16), dp(18), dp(16), dp(15));
            LinearLayout top = style.row();
            ArkUi.Dial dial = style.progressDial(percent()); top.addView(dial);
            LinearLayout copy = style.column(); copy.setPadding(dp(16), 0, 0, 0);
            copy.addView(style.text(downloadTitle(), 16, style.ink, true));
            TextView amount = style.text("", 13, style.muted, false); add(copy, amount, 7);
            TextView state = style.text("", 11, style.muted, false); add(copy, state, 6);
            top.addView(copy, new LinearLayout.LayoutParams(0, -2, 1)); card.addView(top);
            LinearLayout controls = style.row();
            TextView hint = style.text(snapshot.mobile ? "Mobile data allowed" : "Wi-Fi only", 11, style.muted, false);
            controls.addView(hint, new LinearLayout.LayoutParams(0, -2, 1));
            boolean pausing = snapshot.running && !snapshot.paused;
            boolean several = snapshot.incomplete.size() > 1;
            boolean anyPaused = snapshot.states.containsValue(LibraryEngine.State.PAUSED);
            // Subjects paused one by one stay paused unless nothing else is left to download.
            boolean onlyPaused = anyPaused && counted().isEmpty();
            String label = pausing ? (several ? "Pause all" : "Pause")
                    : onlyPaused ? (several ? "Resume all" : "Resume")
                    : snapshot.paused || snapshot.limited || anyPaused || totalDone() > 0 ? "Resume" : "Start download";
            TextView action = style.button(label, false, v -> {
                if (DownloadService.isRunning() && !engine.pausedByUser()) DownloadService.pause(this);
                else { if (engine.waiting().isEmpty()) engine.clearPausedModules(); resumeDownloads(); }
                requestSnapshot();
            });
            action.setBackground(style.bg(style.soft, 10)); controls.addView(action);
            add(card, controls, 17); add(body, card, 22);
            bindings.add(s -> { dial.setProgress(s.checking != null ? -1 : percent()); amount.setText(gb(totalDone()) + " of " + gb(totalWanted())); state.setText(downloadStatus()); });
            if (snapshot.running) add(body, transferPanel(), 12);
            section("In this download", "Add subjects", this::openSubjects);
            LinearLayout tasks = panel(); int n = 0;
            for (ModuleCatalog.Module m : snapshot.incomplete) {
                if (n++ > 0) tasks.addView(style.divider());
                tasks.addView(downloadRow(m));
            }
            body.addView(tasks);
        } else {
            LinearLayout empty = style.column(); empty.setGravity(Gravity.CENTER); empty.setPadding(dp(20), dp(26), dp(20), dp(26));
            empty.addView(style.icon(snapshot.ready.isEmpty() ? "download" : "check", style.blue, 46));
            TextView message = style.text(snapshot.ready.isEmpty() ? "No downloads yet." : "Everything is ready.", 20, style.ink, true);
            message.setGravity(Gravity.CENTER); add(empty, message, 16);
            add(empty, style.button("Choose subjects", false, v -> openSubjects()), 19); add(body, empty, 20);
        }
        if (!snapshot.ready.isEmpty()) {
            section("Saved and checked", snapshot.ready.size() + " " + plural(snapshot.ready.size(), "subject"), null);
            LinearLayout ready = panel(); int n = 0;
            for (ModuleCatalog.Module m : snapshot.ready) {
                if (n++ > 0) ready.addView(style.divider());
                LinearLayout row = simpleRow(style.iconName(m), style.shortTitle(m), gb(m.bytes) + " · ready offline");
                row.addView(style.icon("check", style.blue, 18));
                row.setOnClickListener(v -> openModule(m)); row.setFocusable(true); ready.addView(row);
            }
            body.addView(ready);
        }
        TextView trust = style.text("Every downloaded file is checked against the library's signed file list.", 12, style.muted, false);
        add(body, trust, 20);
        TextView status = style.text("", 12, style.muted, false); add(body, status, 12);
        bindings.add(s -> { String copy = friendlyMessage(); status.setText(copy); status.setVisibility(copy.isEmpty() ? View.GONE : View.VISIBLE); });
        add(body, style.button("Manage library storage", false, v -> showStorage()), 17);
    }

    private View downloadRow(ModuleCatalog.Module m) {
        LinearLayout column = style.column(); column.setPadding(dp(13), dp(4), dp(2), dp(12));
        LinearLayout row = simpleRow(style.iconName(m), style.shortTitle(m), gb(m.bytes)); row.setPadding(0, 0, 0, dp(5));
        TextView status = style.text("", 11, style.blue, true); row.addView(status);
        boolean paused = snapshot.states.get(m.id) == LibraryEngine.State.PAUSED;
        boolean checking = snapshot.states.get(m.id) == LibraryEngine.State.CHECKING;
        if (!checking && snapshot.storageAvailable && !snapshot.moving) {
            row.addView(style.iconButton(paused ? "play" : "pause",
                    (paused ? "Resume " : "Pause ") + m.title, v -> toggleSubject(m, !paused)));
        } else {
            row.addView(style.space(11));
        }
        column.addView(row);
        ProgressBar progress = progressBar();
        LinearLayout.LayoutParams bar = new LinearLayout.LayoutParams(-1, -2); bar.rightMargin = dp(11);
        column.addView(progress, bar);
        bindings.add(s -> { status.setText(moduleStatus(m)); progress.setProgress(modulePercent(m)); });
        return column;
    }

    /** Pauses or resumes one subject; the others carry on as they were. */
    private void toggleSubject(ModuleCatalog.Module m, boolean pause) {
        if (pause) {
            engine.setModulePaused(m.id, true);
            // Nothing left to fetch: stop the service the same way the Pause button does.
            if (DownloadService.isRunning() && engine.waiting().isEmpty()) DownloadService.pause(this);
        } else {
            boolean running = DownloadService.isRunning() && !engine.pausedByUser();
            if (engine.pausedByUser()) engine.resumeOnly(m.id); else engine.setModulePaused(m.id, false);
            if (!running) resumeDownloads();
        }
        requestSnapshot();
    }

    /** Live transfer numbers: speeds, peers, time left, and where the data is coming from. */
    private View transferPanel() {
        LinearLayout card = panel(); card.setPadding(dp(14), dp(14), dp(14), dp(14));
        card.addView(style.text("Connection", 13, style.ink, true));
        LinearLayout grid1 = style.row(), grid2 = style.row();
        TextView down = statTile(grid1, "Download"), up = statTile(grid1, "Upload");
        TextView peers = statTile(grid2, "Peers"), eta = statTile(grid2, "Time left");
        add(card, grid1, 10); add(card, grid2, 8);
        TextView detail = style.text("", 11, style.muted, false); add(card, detail, 11);
        TextView source = style.text("", 11, style.blue, true); add(card, source, 6);
        bindings.add(s -> {
            LibraryEngine.Metrics x = s.metrics;
            boolean web = x.webFile != null;
            long rate = web ? x.webRate : x.downRate;
            down.setText(x.torrent || web ? DownloadService.speed(rate) : "–");
            up.setText(x.torrent ? DownloadService.speed(x.upRate) : "–");
            peers.setText(x.torrent ? x.peers + (x.seeds > 0 ? " · " + x.seeds + " full" : "") : "–");
            eta.setText(timeLeft(rate));
            if (x.torrent) {
                detail.setText(x.peers + " connected (" + x.connections + " " + plural(x.connections, "link") + ") · "
                        + x.knownPeers + " found · " + x.seeds + " with the full library\n"
                        + "DHT network: " + x.dhtNodes + " " + plural((int) Math.min(x.dhtNodes, 2), "node")
                        + " · this session " + gb(x.sessionDown) + " received, " + gb(x.sessionUp) + " shared");
            } else {
                detail.setText(web ? "Peers are paused while files come from the backup copy." : "Not connected yet.");
            }
            source.setText(web ? "From the Internet Archive · " + x.webFile : x.torrent && x.peers > 0 ? "From other copies of the library" : x.torrent ? "Looking for other copies of the library" : "");
            source.setVisibility(source.getText().length() == 0 ? View.GONE : View.VISIBLE);
        });
        return card;
    }

    private TextView statTile(LinearLayout row, String label) {
        LinearLayout tile = style.column(); tile.setPadding(dp(11), dp(9), dp(11), dp(10));
        tile.setBackground(style.bg(style.soft, 11));
        tile.addView(style.text(label, 11, style.muted, false));
        TextView value = style.text("–", 15, style.ink, true); add(tile, value, 3);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() > 0) p.leftMargin = dp(8);
        row.addView(tile, p);
        return value;
    }

    /** Remaining bytes of the subjects still downloading, at the current speed. */
    private String timeLeft(long rate) {
        long left = 0;
        for (ModuleCatalog.Module m : snapshot.incomplete)
            if (snapshot.states.get(m.id) != LibraryEngine.State.PAUSED) left += m.bytes - snapshot.bytes(m);
        if (left <= 0) return "–";
        if (rate < 1024) return "Waiting";
        long sec = left / rate;
        if (sec < 60) return "< 1 min";
        if (sec < 3600) return (sec / 60) + " min";
        if (sec < 48 * 3600) return (sec / 3600) + " h " + (sec % 3600 / 60) + " min";
        return (sec / 86400) + " days";
    }

    private LinearLayout simpleRow(String icon, String title, String detail) {
        LinearLayout row = style.row(); row.setPadding(dp(13), dp(13), dp(13), dp(13));
        row.addView(style.icon(icon, style.blue, 22));
        LinearLayout copy = style.column(); copy.setPadding(dp(11), 0, dp(8), 0);
        copy.addView(style.text(title, 13, style.ink, true)); add(copy, style.text(detail, 11, style.muted, false), 5);
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1)); return row;
    }

    private void buildNavigation() {
        for (Screen target : Screen.values()) {
            boolean on = target == screen;
            LinearLayout tab = style.column(); tab.setGravity(Gravity.CENTER); tab.setPadding(dp(3), dp(3), dp(3), dp(3)); tab.setMinimumHeight(dp(52));
            FrameLayout pill = new FrameLayout(this); if (on) pill.setBackground(style.bg(style.soft, 16));
            pill.addView(style.icon(target == Screen.LIBRARY ? "book" : target == Screen.SUBJECTS ? "grid" : "download", on ? style.blue : style.muted, 21), new FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER));
            tab.addView(pill, new LinearLayout.LayoutParams(dp(51), dp(29)));
            String label = target == Screen.LIBRARY ? "Library" : target == Screen.SUBJECTS ? "Subjects" : "Downloads";
            TextView text = style.text(label, 11, on ? style.blue : style.muted, on); text.setGravity(Gravity.CENTER); add(tab, text, 3);
            tab.setOnClickListener(v -> show(target)); tab.setFocusable(true); tab.setSelected(on); tab.setContentDescription(label + (on ? ", selected" : ""));
            navigation.addView(tab, new LinearLayout.LayoutParams(0, -2, 1));
        }
    }

    private void section(String title, String action, Runnable click) {
        LinearLayout row = style.row();
        row.addView(style.text(title, 15, style.ink, true), new LinearLayout.LayoutParams(0, -2, 1));
        if (action != null) {
            TextView label = style.text(action, 11, click == null ? style.muted : style.blue, false);
            label.setPadding(dp(8), dp(10), 0, dp(10)); label.setMinHeight(dp(40)); label.setGravity(Gravity.CENTER_VERTICAL);
            if (click != null) { label.setOnClickListener(v -> click.run()); label.setFocusable(true); }
            row.addView(label);
        }
        add(body, row, 18); body.addView(style.space(5));
    }

    private void showSettings() {
        LinearLayout content = style.column(); content.setPadding(dp(21), dp(8), dp(21), dp(18));
        TextView intro = style.text("Downloads and sharing stay under your control.", 13, style.muted, false); add(content, intro, 6);
        Switch wifi = switchRow(content, "Download on Wi-Fi only", "Wait for Wi-Fi to avoid using mobile data.", !engine.mobileDataAllowed());
        wifi.setOnCheckedChangeListener((b, checked) -> { engine.setMobileDataAllowed(!checked); requestSnapshot(); });
        Switch share = switchRow(content, "Share your downloaded library", "Only on Wi-Fi while this phone is charging. Sharing waits while downloads are manually paused.", engine.sharingOn());
        share.setOnCheckedChangeListener((b, checked) -> { engine.setSharing(checked); SeedJob.schedule(this, checked); requestSnapshot(); });
        TextView shared = style.text("Shared so far: " + gb(engine.uploaded()), 12, style.muted, false); add(content, shared, 12);
        add(content, style.button("Manage library storage", false, v -> showStorage()), 18);

        add(content, style.text("Appearance", 15, style.ink, true), 26);
        add(content, style.text("Theme", 13, style.ink, true), 12);
        String theme = AppSettings.theme(this);
        LinearLayout themes = segmented(new String[]{"System", "Light", "Dark"},
                new boolean[]{AppSettings.SYSTEM.equals(theme), AppSettings.LIGHT.equals(theme), AppSettings.DARK.equals(theme)}, i -> {
                    String chosen = i == 0 ? AppSettings.SYSTEM : i == 1 ? AppSettings.LIGHT : AppSettings.DARK;
                    if (chosen.equals(AppSettings.theme(this))) return;
                    AppSettings.setTheme(this, chosen);
                    if (sheetDialog != null) sheetDialog.dismiss();
                    recreate(); // applies the new theme right away
                });
        add(content, themes, 8);
        add(content, style.text("Reading text size", 13, style.ink, true), 16);
        int zoom = AppSettings.textZoom(this);
        boolean[] zoomOn = new boolean[AppSettings.TEXT_ZOOMS.length];
        for (int i = 0; i < zoomOn.length; i++) zoomOn[i] = AppSettings.TEXT_ZOOMS[i] == zoom;
        add(content, segmented(AppSettings.TEXT_ZOOM_NAMES, zoomOn, i -> { AppSettings.setTextZoom(this, AppSettings.TEXT_ZOOMS[i]); showSettings(); }), 8);
        add(content, style.text("For books and articles. Opens at this size next time you read.", 11, style.muted, false), 6);

        add(content, style.text("Library", 15, style.ink, true), 26);
        add(content, style.text("Storage location", 13, style.ink, true), 8);
        TextView location = style.text(snapshot.storageName + (snapshot.storageAvailable ? " · " + gb(snapshot.free) + " available" : " · unavailable"), 12, style.muted, false);
        add(content, location, 5);
        add(content, style.button(snapshot.moving ? "View library move" : "Choose storage or move the library", false, v -> showStorageLocation()), 10);
        add(content, style.text("Check every saved subject again against the library's signed file list, for example after copying the phone or if something looks wrong.", 12, style.muted, false), 18);
        TextView recheck = style.button("Check my library again", false, v -> recheckLibrary());
        boolean idle = !snapshot.running && !SeedJob.isActive() && !storageBusy && snapshot.storageAvailable && !snapshot.moving && !snapshot.ready.isEmpty();
        recheck.setEnabled(idle); recheck.setAlpha(idle ? 1f : .45f);
        add(content, recheck, 10);
        if (!idle && !snapshot.ready.isEmpty()) add(content, style.text(
                snapshot.moving ? "Wait for the library move to finish."
                        : !snapshot.storageAvailable ? "Make " + snapshot.storageName.toLowerCase(Locale.ROOT) + " available first."
                        : "Pause downloads and sharing first.", 11, style.muted, false), 6);

        add(content, style.text("Import from a drive", 13, style.ink, true), 22);
        add(content, style.text("Copy subjects from a signed Estudely Ark pack on a USB drive or SD card. The drive is only read, never changed.", 12, style.muted, false), 6);
        TextView importButton = style.button("Import from USB or SD card", false, v -> startImportPicker());
        boolean canImport = snapshot.storageAvailable && !snapshot.moving && !snapshot.running && !ImportService.isRunning();
        importButton.setEnabled(canImport); importButton.setAlpha(canImport ? 1f : .45f);
        add(content, importButton, 10);

        add(content, style.text("Share with another phone", 13, style.ink, true), 22);
        add(content, style.text("Copy saved subjects to another phone on the same Wi-Fi, or let a laptop on it download them. Nothing leaves your network.", 12, style.muted, false), 6);
        add(content, style.button(PackServerService.isRunning() ? "Sharing is on · view or stop" : "Share with another phone", false, v -> showShareSheet()), 10);
        TextView receiveButton = style.button("Copy from another phone", false, v -> showReceiveSheet());
        boolean canReceive = snapshot.storageAvailable && !snapshot.moving && !ImportService.isRunning() && !PackServerService.isRunning();
        receiveButton.setEnabled(canReceive); receiveButton.setAlpha(canReceive ? 1f : .45f);
        add(content, receiveButton, 8);

        add(content, style.button("About Estudely Ark", false, v -> startActivity(new Intent(this, AboutActivity.class))), 26);
        TextView privacy = style.text("No account, ads or analytics. Your library stays on this phone. BitTorrent peers can see your IP address while downloading or sharing.", 12, style.muted, false); add(content, privacy, 18);
        if (BuildConfig.DEBUG) add(content, style.button("Diagnostics", false, v -> new AlertDialog.Builder(this).setTitle("Latest download message").setMessage(engine.latestMessage()).setPositiveButton("Close", null).show()), 14);
        showSheet("Library settings", content);
    }

    /** A row of equal-width choices, the chosen one highlighted. */
    private LinearLayout segmented(String[] labels, boolean[] on, java.util.function.IntConsumer pick) {
        LinearLayout row = style.row(); row.setPadding(dp(4), dp(4), dp(4), dp(4));
        row.setBackground(style.bg(style.soft, 12));
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView option = style.text(labels[i], 12, on[i] ? style.blue : style.muted, on[i]);
            option.setGravity(Gravity.CENTER); option.setPadding(dp(4), dp(10), dp(4), dp(10)); option.setMinHeight(dp(44));
            if (on[i]) option.setBackground(style.bg(style.card, 9));
            option.setFocusable(true); option.setSelected(on[i]);
            option.setContentDescription(labels[i] + (on[i] ? ", selected" : ""));
            option.setOnClickListener(v -> pick.accept(index));
            row.addView(option, new LinearLayout.LayoutParams(0, -2, 1));
        }
        return row;
    }

    private void recheckLibrary() {
        if (engine.isMoving() || LibraryMoveService.isRunning()) { toast("Wait for the library move to finish."); return; }
        if (!engine.storageAvailable()) { toast("Make " + engine.storageName().toLowerCase(Locale.ROOT) + " available first."); return; }
        if (DownloadService.isRunning() || SeedJob.isActive() || engine.isRunning()) { toast("Pause downloads and sharing first."); return; }
        if (sheetDialog != null) sheetDialog.dismiss();
        storageBusy = true; render(true);
        toast("Checking your library. This can take a few minutes.");
        background.execute(() -> {
            int[] result = engine.recheckLibrary();
            ui.post(() -> {
                storageBusy = false; requestSnapshot();
                if (isDestroyed()) return;
                new AlertDialog.Builder(this).setTitle(result[1] == 0 ? "Everything checks out" : "Some subjects need repair")
                        .setMessage(result[1] == 0
                                ? result[0] + " " + plural(result[0], "subject") + " checked against the signed file list. All good."
                                : result[1] + " " + plural(result[1], "subject") + " had damaged or missing files. Open Downloads and tap Resume to repair "
                                    + (result[1] == 1 ? "it" : "them") + "; only the damaged parts are downloaded again.")
                        .setPositiveButton("OK", null).show();
            });
        });
    }

    private int subjectTint(ModuleCatalog.Module module) {
        if (style.dark) return style.soft;
        switch (style.iconName(module)) {
            case "health": return 0xfff1e5ec;
            case "repair": return 0xfff4ead7;
            case "leaf": return 0xffe5eee4;
            default: return style.soft;
        }
    }
    private int subjectInk(ModuleCatalog.Module module) {
        if (style.dark) return style.blue;
        switch (style.iconName(module)) {
            case "health": return 0xff925b76;
            case "repair": return 0xff8d7140;
            case "leaf": return 0xff51704d;
            default: return style.blue;
        }
    }

    /** A native, scrollable bottom sheet, with controls reachable at large text sizes. */
    private void showSheet(String title, View content) {
        if (sheetDialog != null) sheetDialog.dismiss();
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout sheet = style.column();
        sheet.setBackground(style.bg(style.card, 24));
        sheet.setPadding(0, dp(9), 0, dp(20));
        View handle = new View(this); handle.setBackground(style.bg(style.line, 3));
        LinearLayout.LayoutParams grip = new LinearLayout.LayoutParams(dp(36), dp(4));
        grip.gravity = Gravity.CENTER_HORIZONTAL; grip.topMargin = dp(2); sheet.addView(handle, grip);
        LinearLayout header = style.row(); header.setPadding(dp(22), dp(7), dp(12), 0);
        header.addView(style.text(title, 24, style.ink, true), new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(style.iconButton("close", "Close " + title.toLowerCase(Locale.ROOT), v -> dialog.dismiss()));
        sheet.addView(header);
        final int maxContent = (int) (getResources().getDisplayMetrics().heightPixels * .74f) - dp(76);
        ScrollView scroller = new ScrollView(this) {
            @Override protected void onMeasure(int w, int h) {
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxContent, MeasureSpec.AT_MOST));
            }
        };
        scroller.setVerticalScrollBarEnabled(false); scroller.addView(content); sheet.addView(scroller);
        dialog.setContentView(sheet);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams params = window.getAttributes(); params.gravity = Gravity.BOTTOM; params.dimAmount = .35f;
            window.setAttributes(params);
        }
        dialog.show();
        if (window != null) window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sheetDialog = dialog;
    }

    private Switch switchRow(LinearLayout content, String title, String detail, boolean checked) {
        LinearLayout row = style.row(); row.setPadding(0, dp(18), 0, dp(15));
        LinearLayout words = style.column(); words.addView(style.text(title, 14, style.ink, true)); add(words, style.text(detail, 12, style.muted, false), 6);
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        Switch toggle = new Switch(this); toggle.setChecked(checked); toggle.setContentDescription(title); toggle.setMinWidth(dp(52)); toggle.setMinHeight(dp(48));
        toggle.setThumbTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}}, new int[]{style.blue, style.muted}));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2); p.leftMargin = dp(15); row.addView(toggle, p);
        row.setOnClickListener(v -> toggle.setChecked(!toggle.isChecked())); content.addView(row); content.addView(style.divider()); return toggle;
    }

    private void showStorage() {
        LinearLayout content = style.column(); content.setPadding(dp(20), dp(8), dp(20), dp(18));
        content.addView(style.text(gb(snapshot.free) + " available · " + snapshot.storageName, 14, style.muted, false));
        add(content, style.button(snapshot.moving ? "View library move" : "Choose storage or move the library", false, v -> showStorageLocation()), 12);
        boolean any = false;
        for (ModuleCatalog.Module m : engine.catalog.modules) {
            long bytes = snapshot.bytes(m);
            if (bytes == 0 && !snapshot.selected.contains(m.id)) continue;
            any = true;
            LinearLayout row = simpleRow(style.iconName(m), style.shortTitle(m), gb(bytes) + (snapshot.states.get(m.id) == LibraryEngine.State.READY ? " · checked" : " · partial download"));
            row.setPadding(0, dp(14), 0, dp(14));
            TextView remove = style.text("Remove", 12, style.blue, true); remove.setPadding(dp(8), dp(14), 0, dp(14)); remove.setMinHeight(dp(48));
            remove.setEnabled(canChangeStorage()); remove.setAlpha(remove.isEnabled() ? 1f : .4f);
            remove.setContentDescription("Remove " + m.title + " from this phone"); remove.setOnClickListener(v -> confirmRemove(m)); row.addView(remove); content.addView(row); content.addView(style.divider());
        }
        if (!any) add(content, style.text("No downloaded subjects to remove yet.", 14, style.muted, false), 22);
        add(content, style.text("Pause downloads and sharing before removing a subject. Removed subjects can be downloaded again later.", 12, style.muted, false), 18);
        showSheet("Library storage", content);
    }

    private boolean canChangeStorage() {
        return !snapshot.running && !SeedJob.isActive() && !engine.isRunning() && !storageBusy
                && !engine.isMoving() && !LibraryMoveService.isRunning()
                && engine.storageAvailable() && snapshot.storageAvailable && !snapshot.moving;
    }

    private void showStorageLocation() {
        if (engine.moveNeedsRecovery() || engine.isRecovering()) {
            engine.recoverInBackground();
            toast("Finishing the interrupted move. Keep the current storage connected.");
            requestSnapshot();
            return;
        }
        if (engine.isMoving() || LibraryMoveService.isRunning()) { showMoveProgress(); return; }
        LinearLayout content = style.column(); content.setPadding(dp(20), dp(8), dp(20), dp(18));
        add(content, style.text("Your library stays together in one place. Moving copies and checks every file before removing the original.", 13, style.muted, false), 5);
        List<LibraryStorage.Location> locations = LibraryStorage.locations(this);
        String active = engine.storageRoot().getAbsolutePath();
        boolean listed = false, sdFound = false;
        for (LibraryStorage.Location location : locations) {
            if (location.removable) sdFound = true;
            if (location.root.getAbsolutePath().equals(active)) listed = true;
            addLocationRow(content, location, canChangeStorage());
        }
        if (!listed) addLocationRow(content, LibraryStorage.current(this, engine.storageRoot()), false);
        if (!sdFound) add(content, style.text("No SD card was found. Insert and mount a card, then open this screen again. No storage permission is needed.", 12, style.muted, false), 18);
        add(content, style.text("On an SD card, Ark uses its own app folder. Android removes that folder if you uninstall Ark, so keep another copy of anything you cannot download again.", 11, style.muted, false), 18);
        showSheet("Storage location", content);
    }

    private void addLocationRow(LinearLayout content, LibraryStorage.Location location, boolean idle) {
        boolean active = location.root.getAbsolutePath().equals(engine.storageRoot().getAbsolutePath());
        String detail = !location.available ? "Unavailable · reinsert the card"
                : gb(location.root.getUsableSpace()) + " available" + (active ? " · in use" : "");
        LinearLayout row = simpleRow("download", location.name, detail);
        row.setPadding(0, dp(15), 0, dp(15));
        if (!active) {
            TextView move = style.text("Move here", 12, style.blue, true);
            move.setPadding(dp(8), dp(14), 0, dp(14)); move.setMinHeight(dp(48));
            move.setEnabled(idle && location.available); move.setAlpha(move.isEnabled() ? 1f : .4f);
            move.setOnClickListener(v -> confirmMove(location));
            row.addView(move);
        }
        content.addView(row); content.addView(style.divider());
    }

    private void confirmMove(LibraryStorage.Location target) {
        if (!canChangeStorage()) { toast("Pause downloads and sharing, and make the current storage available first."); return; }
        new AlertDialog.Builder(this).setTitle("Move library to " + target.name.toLowerCase(Locale.ROOT) + "?")
                .setMessage("Ark will copy the whole library, read back and check every copied file, then switch location and remove the old copy. Keep the storage connected until this finishes. You can cancel during the copy.")
                .setNegativeButton("Not now", null).setPositiveButton("Move library", (dialog, which) -> {
                    try {
                        requestNotifications();
                        LibraryMoveService.start(this, target.root);
                        showMoveProgress();
                    } catch (RuntimeException e) {
                        toast("Could not start the move: " + e.getMessage());
                    }
                }).show();
    }

    private void showMoveProgress() {
        if (sheetDialog != null) sheetDialog.dismiss();
        if (moveDialog != null) moveDialog.dismiss();
        LinearLayout content = style.column(); content.setPadding(dp(24), dp(12), dp(24), dp(8));
        TextView status = style.text("Starting the move…", 14, style.ink, true); content.addView(status);
        TextView amount = style.text("Keep your storage connected.", 12, style.muted, false); add(content, amount, 8);
        ProgressBar progress = progressBar(); add(content, progress, 18);
        long started = System.currentTimeMillis();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Moving your library")
                .setView(content).setNegativeButton("Cancel", null).create();
        dialog.setCancelable(false);
        moveDialog = dialog;
        dialog.setOnDismissListener(d -> { if (moveDialog == dialog) moveDialog = null; });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            LibraryMoveService.requestCancel();
            status.setText("Cancelling safely…");
            v.setEnabled(false);
        });
        Runnable update = new Runnable() {
            @Override public void run() {
                if (isDestroyed() || moveDialog != dialog) return;
                String phase = LibraryMoveService.phase();
                long done = LibraryMoveService.done(), total = LibraryMoveService.total();
                int percent = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
                status.setText(phase == null || phase.isEmpty() ? "Preparing" : phase);
                amount.setText(total > 0 ? gb(done) + " of " + gb(total) + " · " + percent + "%" : "Keep your storage connected.");
                progress.setProgress(percent);
                if (!LibraryMoveService.isRunning() && !engine.isMoving() && System.currentTimeMillis() - started > 3000) {
                    dialog.dismiss();
                    String result = LibraryMoveService.result();
                    toast(result == null || result.isEmpty() ? "The move did not start. Please try again." : result);
                    requestSnapshot();
                    return;
                }
                ui.postDelayed(this, 500);
            }
        };
        ui.postDelayed(update, 300);
    }

    private void confirmRemove(ModuleCatalog.Module m) {
        new AlertDialog.Builder(this).setTitle("Remove " + style.shortTitle(m) + "?")
                .setMessage("This deletes only this subject's downloaded files from this phone. You can download it again later.")
                .setNegativeButton("Keep", null).setPositiveButton("Remove", (dialog, which) -> {
                    if (!canChangeStorage()) { toast("Pause downloads and sharing, and make the current storage available first."); return; }
                    storageBusy = true; render(true);
                    background.execute(() -> {
                        try { engine.removeModule(m); ui.post(() -> { pending.remove(m.id); saveDraft(); toast("Subject removed."); }); }
                        catch (Exception e) { ui.post(() -> toast("Could not remove this subject. Pause downloads and sharing, then try again.")); }
                        finally { ui.post(() -> { storageBusy = false; requestSnapshot(); }); }
                    });
                }).show();
    }

    private void addDownloads() {
        if (pending.isEmpty()) return;
        if (engine.isMoving() || LibraryMoveService.isRunning()) { toast("Wait for the library move to finish."); return; }
        if (!engine.storageAvailable()) { toast("Make " + engine.storageName().toLowerCase(Locale.ROOT) + " available first."); return; }
        final Set<String> additions = new HashSet<>(pending);
        storageBusy = true; render(true);
        background.execute(() -> {
            long need = engine.bytesStillNeeded(additions), free = engine.allocatableBytes();
            ui.post(() -> {
                storageBusy = false;
                if (isDestroyed()) return;
                if (need > free) {
                    new AlertDialog.Builder(this).setTitle("Not enough space").setMessage("These subjects need " + gb(need) + " more, but this phone has " + gb(free) + " available. Choose fewer subjects or remove a saved one.").setPositiveButton("OK", null).show(); render(true); return;
                }
                engine.addSelected(additions); pending.removeAll(additions); saveDraft();
                show(Screen.DOWNLOADS); resumeDownloads(); requestSnapshot();
            });
        });
    }

    private void requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    private void resumeDownloads() {
        if (engine.selected().isEmpty()) { openSubjects(); return; }
        if (engine.isMoving() || LibraryMoveService.isRunning()) { toast("Wait for the library move to finish."); return; }
        if (!engine.storageAvailable()) { toast(storageBlockMessage()); return; }
        requestNotifications();
        startForegroundService(new Intent(this, DownloadService.class).setAction(DownloadService.ACTION_RESUME));
    }

    private String downloadTitle() { List<ModuleCatalog.Module> h = headline(); return h.size() == 1 ? style.shortTitle(h.get(0)) : h.size() + " subjects"; }
    /** Incomplete subjects that are not paused. */
    private List<ModuleCatalog.Module> counted() {
        List<ModuleCatalog.Module> out = new ArrayList<>();
        for (ModuleCatalog.Module m : snapshot.incomplete) if (snapshot.states.get(m.id) != LibraryEngine.State.PAUSED) out.add(m);
        return out;
    }
    /** What the headline shows: the subjects still downloading, or all incomplete ones when every one is paused. */
    private List<ModuleCatalog.Module> headline() { List<ModuleCatalog.Module> c = counted(); return c.isEmpty() ? snapshot.incomplete : c; }
    private long totalWanted() { long n = 0; for (ModuleCatalog.Module m : headline()) n += m.bytes; return n; }
    private long totalDone() { long n = 0; for (ModuleCatalog.Module m : headline()) n += snapshot.bytes(m); return n; }
    private int percent() { return (int) Math.max(0, Math.min(100, totalWanted() > 0 ? totalDone() * 100 / totalWanted() : 0)); }
    private int modulePercent(ModuleCatalog.Module m) { return (int) Math.min(100, m.bytes > 0 ? snapshot.bytes(m) * 100 / m.bytes : 0); }
    private String downloadStatus() {
        if (snapshot.moving) return snapshot.recovering ? "Finishing interrupted move" : "Moving the library";
        if (snapshot.moveRecoveryPending) return "Library move needs attention";
        if (!snapshot.storageAvailable) return "Reinsert " + snapshot.storageName.toLowerCase(Locale.ROOT);
        if (snapshot.paused) return "Paused by you";
        if (snapshot.checking != null) return "Checking downloaded files";
        if (snapshot.running && !snapshot.mobile && !snapshot.wifi) return "Waiting for Wi-Fi";
        if (snapshot.running) return snapshot.wifi ? "Downloading on Wi-Fi" : "Downloading";
        if (snapshot.limited) return "Paused by Android";
        return totalDone() > 0 ? "Ready to resume" : "Ready to download";
    }
    private String moduleStatus(ModuleCatalog.Module m) {
        if (snapshot.moving) return snapshot.recovering ? "Finishing move" : "Moving library";
        if (snapshot.moveRecoveryPending) return "Move needs attention";
        if (!snapshot.storageAvailable) return snapshot.storageName + " unavailable";
        LibraryEngine.State s = snapshot.states.get(m.id);
        if (s == LibraryEngine.State.CHECKING) return "Checking files";
        if (s == LibraryEngine.State.PAUSED) return "Paused by you";
        if (s == LibraryEngine.State.FAILED) return "Check failed · try again";
        if (snapshot.paused) return "Paused";
        if (!snapshot.running) return snapshot.bytes(m) > 0 ? "Ready to resume" : "Not downloaded yet";
        if (!snapshot.mobile && !snapshot.wifi) return "Waiting for Wi-Fi";
        return gb(snapshot.bytes(m)) + " downloaded";
    }
    private String friendlyMessage() {
        String m = snapshot.message == null ? "" : snapshot.message;
        if (m.contains("Internet Archive copy not available")) return "The backup copy is unavailable. Still looking for other copies of the library.";
        if (m.startsWith("Download stopped:")) return "Download stopped. Tap Resume to try again.";
        if (m.contains("could not be checked")) return "A subject could not be verified. Download it again to try another check.";
        return "";
    }

    private String storageBlockMessage() {
        if (engine.moveNeedsRecovery() && engine.recoveryMessage() != null && !engine.recoveryMessage().isEmpty())
            return engine.recoveryMessage();
        return engine.storageName() + " is unavailable. Reinsert it to continue; no files were deleted.";
    }

    private void openSubjects() { savedOnly = false; show(Screen.SUBJECTS); }
    private void openModule(ModuleCatalog.Module m) {
        if (engine.isMoving() || LibraryMoveService.isRunning()) { toast("Wait for the library move to finish."); return; }
        if (!engine.storageAvailable()) { toast(storageBlockMessage()); return; }
        if (engine.state(m) != LibraryEngine.State.READY) { toast("This subject is still downloading or being checked."); return; }
        startActivity(new Intent(this, ModuleActivity.class).putExtra("module", m.id));
    }

    // ---- import from a drive ----

    private static final int REQUEST_IMPORT_TREE = 41;
    /** The picked drive folder; its grant is released if the import never starts. */
    private Uri importTree;
    /** The verified pack folder inside {@link #importTree} (may equal it or be a direct child). */
    private Uri importRoot;
    /** When copying from another phone: its session URL; null for a USB/SD import. */
    private String importHttpBase;
    /** Plans from the verified drive, by subject id, for the space check when importing. */
    private final Map<String, PackImport.SubjectPlan> importPlans = new HashMap<>();

    private void startImportPicker() {
        if (ImportService.isRunning()) { toast("An import is already running."); return; }
        if (!engine.importAllowed()) {
            toast(snapshot.moving ? "Wait for the library move to finish."
                    : !snapshot.storageAvailable ? "Make " + snapshot.storageName.toLowerCase(Locale.ROOT) + " available first."
                    : "Pause downloads and sharing first.");
            return;
        }
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(pick, REQUEST_IMPORT_TREE);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQUEST_IMPORT_TREE || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // Some providers hand out a one-time grant only; reading still works while the process lives.
        }
        importTree = tree;
        importRoot = null;
        if (sheetDialog != null) sheetDialog.dismiss();
        if (!SafPackSource.isLocal(tree)) toast("This folder is on a cloud provider, so files will be read over the network.");
        background.execute(() -> {
            List<Uri> roots;
            try {
                roots = SafPackSource.packRoots(this, tree);
            } catch (RuntimeException e) {
                android.util.Log.w("EstudelyArk", "import: could not inspect the drive", e);
                roots = java.util.Collections.emptyList();
            }
            List<Uri> found = roots;
            ui.post(() -> {
                if (isDestroyed()) return;
                if (found.isEmpty()) {
                    releaseImportTree();
                    new AlertDialog.Builder(this).setTitle("No pack found")
                            .setMessage("Choose the folder that contains MANIFEST.tsv and MANIFEST.tsv.sig.")
                            .setPositiveButton("OK", null).show();
                } else if (found.size() == 1) {
                    inspectPack(found.get(0));
                } else {
                    String[] names = new String[found.size()];
                    for (int i = 0; i < names.length; i++) names[i] = SafPackSource.displayName(this, found.get(i));
                    new AlertDialog.Builder(this).setTitle("Which folder holds the pack?")
                            .setItems(names, (d, which) -> inspectPack(found.get(which)))
                            .setNegativeButton("Cancel", (d, w) -> releaseImportTree())
                            .show();
                }
            });
        });
    }

    /** Verifies the drive's manifest against the built-in key before listing subjects. */
    private void inspectPack(Uri root) {
        background.execute(() -> {
            PackImport.Manifest manifest = null;
            List<PackImport.SubjectPlan> plans = java.util.Collections.emptyList();
            String error = null;
            try {
                SafPackSource source = new SafPackSource(this, root);
                manifest = PackImport.readAndVerify(source, SshSig.releaseKey());
                PackImport.checkCompatible(manifest, engine.torrentIndex());
                plans = PackImport.plan(manifest, engine.catalog, engine.packDir(), source, engine.verified());
            } catch (Exception e) {
                error = e.getMessage();
            }
            PackImport.Manifest m = manifest;
            List<PackImport.SubjectPlan> p = plans;
            String failure = error;
            ui.post(() -> {
                if (isDestroyed()) return;
                if (m == null || failure != null) {
                    releaseImportTree();
                    new AlertDialog.Builder(this).setTitle("This folder is not a verified Ark pack")
                            .setMessage("The signature does not match the key built into this app, or the pack is incomplete. Nothing was copied."
                                    + (failure == null ? "" : "\n\n" + failure))
                            .setPositiveButton("OK", null).show();
                    return;
                }
                importRoot = root;
                showImportSheet(m, p);
            });
        });
    }

    private String importStatus(PackImport.Status status) {
        switch (status) {
            case NEW: return "new";
            case PARTIAL: return "partly on this phone";
            case PRESENT: return "on this phone, not checked yet";
            case ALREADY_SAVED: return "already saved";
            default: return "missing on this drive";
        }
    }

    private void showImportSheet(PackImport.Manifest manifest, List<PackImport.SubjectPlan> plans) {
        importPlans.clear();
        LinearLayout list = style.column();
        List<CheckBox> boxes = new ArrayList<>();
        List<PackImport.SubjectPlan> usable = new ArrayList<>();
        for (PackImport.SubjectPlan plan : plans) {
            if (plan.status == PackImport.Status.MISSING_ON_SOURCE) continue;
            importPlans.put(plan.module.id, plan);
            CheckBox box = new CheckBox(this);
            box.setText(plan.module.title + " · " + gb(plan.sourceBytes) + " · " + importStatus(plan.status));
            box.setTextSize(14);
            box.setTextColor(style.ink);
            box.setButtonTintList(ColorStateList.valueOf(style.blue));
            box.setPadding(dp(11), dp(3), dp(9), dp(3));
            box.setEnabled(plan.status != PackImport.Status.ALREADY_SAVED);
            list.addView(box);
            boxes.add(box);
            usable.add(plan);
        }
        if (usable.isEmpty()) {
            // Saved subjects stay in the list (disabled), so an empty list means no subject is whole on the source.
            String where = importHttpBase != null ? "the other phone" : "this drive";
            releaseImportTree();
            importHttpBase = null;
            new AlertDialog.Builder(this).setTitle("Nothing to import")
                    .setMessage(plans.isEmpty()
                            ? "No Estudely Ark subjects were found on " + where + "."
                            : "No subject is complete on " + where + ". Only whole subjects can be copied, "
                                    + "so finish or check them there first.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        TextView all = style.button("Select all new", false, v -> {
            for (int i = 0; i < boxes.size(); i++) if (usable.get(i).status == PackImport.Status.NEW) boxes.get(i).setChecked(true);
        });
        LinearLayout listBox = style.column();
        listBox.setPadding(dp(8), 0, dp(8), 0);
        listBox.addView(all);
        listBox.addView(list);
        ScrollView scroller = new ScrollView(this);
        scroller.addView(listBox);
        int height = Math.min(dp(340), dp(64) * (boxes.size() + 2));
        scroller.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));
        TextView footer = style.text("", 12, style.muted, false);
        footer.setPadding(dp(19), dp(4), dp(19), 0);
        LinearLayout container = style.column();
        container.addView(scroller);
        container.addView(footer);
        Runnable update = () -> {
            long missing = 0;
            int count = 0;
            for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).isChecked()) { count++; missing += usable.get(i).missingBytes; }
            footer.setText(count + (count == 1 ? " subject · " : " subjects · ") + gb(missing) + " to copy · " + gb(snapshot.free) + " free");
        };
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Import from " + (importHttpBase != null
                        ? importHttpBase.replaceFirst("^https?://([^/]+)/.*$", "$1")
                        : SafPackSource.displayName(this, importRoot != null ? importRoot : importTree)))
                .setView(container)
                .setPositiveButton("Import", null)
                .setNegativeButton("Cancel", (d, w) -> {
                    releaseImportTree();
                    importHttpBase = null;
                })
                .setOnCancelListener(d -> {
                    releaseImportTree();
                    importHttpBase = null;
                })
                .create();
        dialog.setOnShowListener(d -> {
            update.run();
            for (CheckBox b : boxes) b.setOnCheckedChangeListener((v, checked) -> update.run());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                List<String> ids = new ArrayList<>();
                for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).isChecked()) ids.add(usable.get(i).module.id);
                if (ids.isEmpty()) { toast("Choose at least one subject."); return; }
                dialog.dismiss();
                startImport(ids);
            });
        });
        dialog.show();
    }

    private void startImport(List<String> ids) {
        long need = 0;
        for (String id : ids) {
            PackImport.SubjectPlan plan = importPlans.get(id);
            if (plan != null) need += plan.missingBytes;
        }
        long free = engine.allocatableBytes();
        if (need + LibraryMover.MARGIN_BYTES > free) {
            new AlertDialog.Builder(this).setTitle("Not enough space")
                    .setMessage("These subjects need " + gb(need) + ", but this phone has " + gb(free) + " available. Choose fewer subjects or free some space.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        if (importHttpBase != null) {
            requestNotifications();
            ImportService.startHttp(this, importHttpBase, new ArrayList<>(ids));
            importHttpBase = null;
            requestSnapshot();
            return;
        }
        if (importTree == null) return;
        requestNotifications();
        Uri root = importRoot != null ? importRoot : importTree;
        ImportService.saveTree(this, importTree);
        ImportService.start(this, importTree, root, new ArrayList<>(ids));
        importTree = null; // the service releases the grant when it ends
        importRoot = null;
        requestSnapshot();
    }

    private void releaseImportTree() {
        importRoot = null;
        if (importTree == null) return;
        ImportService.releaseOrphan(this, importTree);
        importTree = null;
    }

    // ---- share with another phone ----

    private static final String SHARE_DRAFT = "shareDraft";

    /** Sender: choose subjects, start the local server, show its address and code. */
    private void showShareSheet() {
        if (PackServerService.isRunning()) { showSharingStatus(); return; }
        if (ImportService.isRunning()) { toast("Wait for the import to finish."); return; }
        if (!engine.importAllowed()) {
            toast(snapshot.moving ? "Wait for the library move to finish."
                    : !snapshot.storageAvailable ? "Make " + snapshot.storageName.toLowerCase(Locale.ROOT) + " available first."
                    : "Pause downloads and sharing first.");
            return;
        }
        List<ModuleCatalog.Module> ready = new ArrayList<>();
        for (ModuleCatalog.Module m : engine.catalog.modules)
            if (engine.state(m) == LibraryEngine.State.READY) ready.add(m);
        if (ready.isEmpty()) { toast("Save a subject first."); return; }
        Set<String> draft = new HashSet<>(presentation.getStringSet(SHARE_DRAFT, new HashSet<>()));
        LinearLayout content = style.column();
        content.setPadding(dp(21), dp(6), dp(21), dp(6));
        List<CheckBox> boxes = new ArrayList<>();
        for (ModuleCatalog.Module m : ready) {
            CheckBox box = new CheckBox(this);
            box.setText(m.title);
            box.setTextSize(14);
            box.setTextColor(style.ink);
            box.setButtonTintList(ColorStateList.valueOf(style.blue));
            box.setChecked(draft.contains(m.id));
            content.addView(box);
            boxes.add(box);
        }
        ScrollView scroller = new ScrollView(this);
        scroller.addView(content);
        scroller.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.min(dp(360), dp(40) * ready.size() + dp(20))));
        new AlertDialog.Builder(this)
                .setTitle("Share with another phone")
                .setMessage("Only saved subjects are shared, and only while this runs.")
                .setView(scroller)
                .setPositiveButton("Start sharing", (d, w) -> {
                    List<String> ids = new ArrayList<>();
                    for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).isChecked()) ids.add(ready.get(i).id);
                    if (ids.isEmpty()) { toast("Choose at least one subject."); return; }
                    presentation.edit().putStringSet(SHARE_DRAFT, new HashSet<>(ids)).apply();
                    requestNotifications();
                    PackServerService.start(this, new ArrayList<>(ids), PackServer.newCode());
                    ui.postDelayed(this::showSharingStatus, 800);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Sender: the live code and address, with Stop. */
    private void showSharingStatus() {
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Sharing your library")
                .setMessage("")
                .setPositiveButton("Stop sharing", (d, w) -> PackServerService.stop(this))
                .setNegativeButton("Close", null)
                .create();
        dialog.show();
        final int[] attempts = {0};
        Runnable update = new Runnable() {
            @Override public void run() {
                if (!dialog.isShowing()) return;
                if (!PackServerService.isRunning()) {
                    dialog.setMessage("Sharing stopped. Check that Wi-Fi is on and a subject is saved.");
                    return;
                }
                List<LocalAddress.Candidate> found = PackServerService.addresses(MainActivity.this);
                StringBuilder where = new StringBuilder();
                if (found.isEmpty()) where.append("No Wi-Fi found. Connect both phones to the same Wi-Fi, or turn on this phone's hotspot and join it from the other phone.");
                else {
                    where.append("Address: ").append(PackServerService.url(found.get(0)).substring(7)).append(" (").append(found.get(0).kind.label).append(")");
                    for (int i = 1; i < found.size(); i++)
                        where.append("\nor ").append(PackServerService.url(found.get(i)).substring(7)).append(" (").append(found.get(i).kind.label).append(")");
                }
                dialog.setMessage("On the other phone choose Copy from another phone, then enter this code:\n\n"
                        + PackServerService.code() + "\n\n" + where
                        + "\n\nAnyone on this Wi-Fi with the code can copy the shared subjects.");
                // Keep the addresses live while the sheet is open: Wi-Fi or the hotspot may come up after sharing starts.
                attempts[0]++;
                ui.postDelayed(this, attempts[0] < 8 ? 500 : 3000);
            }
        };
        update.run();
    }

    /** Receiver: find a sharing phone (or type its address), pair with its code, verify and plan. */
    private void showReceiveSheet() {
        if (PackServerService.isRunning()) { toast("Stop sharing on this phone first."); return; }
        if (ImportService.isRunning()) { toast("Wait for the import to finish."); return; }
        if (!snapshot.storageAvailable || snapshot.moving) { toast("Make your library storage available first."); return; }
        NsdDiscovery nsd = new NsdDiscovery(this);
        List<String> found = new ArrayList<>();
        nsd.discover(services -> runOnUiThread(() -> {
            found.clear();
            for (NsdDiscovery.Service s : services) found.add(s.name);
        }));
        ui.postDelayed(() -> {
            nsd.stopDiscovery();
            int count = found.size();
            if (count == 0) {
                new AlertDialog.Builder(this)
                        .setTitle("Copy from another phone")
                        .setMessage("No sharing phone was found. Enter its address instead.")
                        .setPositiveButton("Enter address", (d, w) -> askAddress())
                        .setNegativeButton("Cancel", null)
                        .show();
                return;
            }
            List<String> items = new ArrayList<>(found);
            items.add("Enter address instead");
            new AlertDialog.Builder(this)
                    .setTitle("Copy from another phone")
                    .setItems(items.toArray(new String[0]), (d, which) -> {
                        if (which >= count) { askAddress(); return; }
                        nsd.resolve(found.get(which), (host, port) -> runOnUiThread(() -> {
                            if (host == null || port < 0) { toast("Could not reach that phone."); return; }
                            askCode(host, port);
                        }));
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        }, 3500);
    }

    private void askAddress() {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setHint("192.168.1.5:8080");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this)
                .setTitle("Sharing phone's address")
                .setMessage("Shown on the other phone under Share with another phone.")
                .setView(input)
                .setPositiveButton("Next", (d, w) -> {
                    String text = input.getText().toString().trim()
                            .replaceFirst("^https?://", "");
                    int slash = text.indexOf('/');
                    if (slash >= 0) text = text.substring(0, slash);
                    int colon = text.lastIndexOf(':');
                    if (colon <= 0) { toast("Enter an address like 192.168.1.5:8080."); return; }
                    try {
                        askCode(text.substring(0, colon), Integer.parseInt(text.substring(colon + 1)));
                    } catch (NumberFormatException e) {
                        toast("Enter an address like 192.168.1.5:8080.");
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void askCode(String host, int port) {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setHint("6-character code");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        new AlertDialog.Builder(this)
                .setTitle("Code from " + host)
                .setMessage("Shown on the sharing phone.")
                .setView(input)
                .setPositiveButton("Connect", (d, w) -> {
                    String code = input.getText().toString().trim().toUpperCase(Locale.ROOT);
                    if (!code.isEmpty()) connectAndInspect(host, port, code);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Pairs, verifies the other phone's manifest with the built-in key, then shows the subject sheet. */
    private void connectAndInspect(String host, int port, String code) {
        toast("Connecting…");
        background.execute(() -> {
            String error = null, base = null;
            PackImport.Manifest manifest = null;
            List<PackImport.SubjectPlan> plans = java.util.Collections.emptyList();
            try {
                String token = pair(host, port, code);
                base = "http://" + host + ":" + port + "/s/" + token + "/";
                HttpPackSource source = new HttpPackSource(base);
                manifest = PackImport.readAndVerify(source, SshSig.releaseKey());
                PackImport.checkCompatible(manifest, engine.torrentIndex());
                plans = PackImport.plan(manifest, engine.catalog, engine.packDir(), source, engine.verified());
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String failure = error, url = base;
            final PackImport.Manifest verified = manifest;
            final List<PackImport.SubjectPlan> planned = plans;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (failure != null || verified == null) {
                    new AlertDialog.Builder(this).setTitle("Could not copy from that phone")
                            .setMessage(failure == null ? "Unknown error" : failure)
                            .setPositiveButton("OK", null).show();
                    return;
                }
                importHttpBase = url;
                showImportSheet(verified, planned);
            });
        });
    }

    /** Posts the pairing code and returns the session token. */
    private static String pair(String host, int port, String code) throws java.io.IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://" + host + ":" + port + "/pair").openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(15_000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.getOutputStream().write(code.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        int status = c.getResponseCode();
        try (java.io.InputStream in = status == 200 ? c.getInputStream() : c.getErrorStream()) {
            String body = in == null ? "" : new String(LibraryEngine.readAll(in), java.nio.charset.StandardCharsets.UTF_8).trim();
            if (status != 200) throw new java.io.IOException(body.isEmpty() ? "Wrong code" : body);
            return body;
        } finally {
            c.disconnect();
        }
    }

    /** Shows the finished import's summary once, then refreshes the library. */
    private void maybeShowImportResult() {
        PackImport.Summary s = ImportService.takeSummary();
        if (s == null || isFinishing() || isDestroyed()) return;
        String message;
        if (s.cancelled)
            message = "Import cancelled. " + s.imported + (s.imported == 1 ? " subject was" : " subjects were") + " imported; the drive was not changed.";
        else
            message = s.imported + (s.imported == 1 ? " subject imported" : " subjects imported")
                    + (s.alreadySaved > 0 ? ", " + s.alreadySaved + " already saved" : "")
                    + (s.failed > 0 ? ", " + s.failed + " failed" : "") + ".";
        new AlertDialog.Builder(this).setTitle("Import finished").setMessage(message)
                .setPositiveButton("OK", null).show();
        requestSnapshot();
    }

    private void saveDraft() { presentation.edit().putStringSet("subjectDraft", new HashSet<>(pending)).apply(); }
    private int dp(float value) { return style.dp(value); }
    private String plural(int count, String singular) { return count == 1 ? singular : singular + "s"; }
    private LinearLayout panel() { LinearLayout p = style.column(); p.setBackground(style.bg(style.card, 15, style.line)); p.setClipToOutline(true); return p; }
    private ProgressBar progressBar() {
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); bar.setMax(100); bar.setProgressTintList(ColorStateList.valueOf(style.blue)); bar.setProgressBackgroundTintList(ColorStateList.valueOf(style.line));
        bar.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(5))); return bar;
    }
    private void add(LinearLayout parent, View child, float top) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.topMargin = dp(top); parent.addView(child, p); }
    private ScrollView scrollable(View child) { ScrollView s = new ScrollView(this); s.addView(child); return s; }
    private void toast(String message) { if (!isDestroyed()) android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show(); }

    private final Runnable ticker = new Runnable() { @Override public void run() { requestSnapshot(); maybeShowImportResult(); if (alive) ui.postDelayed(this, 2000); } };
    @Override protected void onResume() {
        super.onResume(); alive = true; engine.addListener(listener);
        maybeShowImportResult();
        String history = ReadingHistory.key(this);
        if (historyKey == null) historyKey = history;
        else if (!history.equals(historyKey)) {
            historyKey = history;
            renderedKey = "";
            render(false);
        }
        engine.recoverInBackground();
        if (engine.pausedByLimit() && !engine.pausedByUser() && !DownloadService.isRunning()) {
            engine.setPausedByLimit(false); getSystemService(android.app.NotificationManager.class).cancel(2); resumeDownloads();
        }
        ui.post(ticker);
    }
    @Override protected void onPause() { alive = false; engine.removeListener(listener); ui.removeCallbacks(ticker); super.onPause(); }
    @Override protected void onDestroy() {
        if (sheetDialog != null) sheetDialog.dismiss();
        if (moveDialog != null) moveDialog.dismiss();
        ui.removeCallbacksAndMessages(null); background.shutdownNow(); super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        scrollPositions.put(screen, scroll.getScrollY()); state.putString("screen", screen.name()); state.putBoolean("savedOnly", savedOnly);
        for (Screen s : Screen.values()) state.putInt("scroll:" + s.name(), scrollPositions.getOrDefault(s, 0)); super.onSaveInstanceState(state);
    }
    /** Android 8-12 path; Android 13+ back gestures go through BackCompat (OnBackInvokedCallback). */
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() { handleBack(); }
    private void handleBack() { if (screen != Screen.LIBRARY) show(Screen.LIBRARY); else finish(); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); if (BuildConfig.DEBUG) handleTestIntent(i); }
    private void handleTestIntent(Intent i) {
        String selected = i.getStringExtra("select");
        if (selected != null) { Set<String> ids = new HashSet<>(); for (String id : selected.split(",")) if (engine.catalog.find(id) != null) ids.add(id); engine.setSelected(ids); requestSnapshot(); }
        String map = i.getStringExtra("openMap"), pdf = i.getStringExtra("openPdf"), zim = i.getStringExtra("openZim");
        if (map != null) startActivity(new Intent(this, MapActivity.class).putExtra("folder", map));
        if (pdf != null) startActivity(new Intent(this, PdfActivity.class).putExtra("path", pdf));
        if (zim != null) startActivity(new Intent(this, ZimActivity.class).putExtra("path", zim));
        if (i.getBooleanExtra("openSearch", false)) startActivity(new Intent(this, LibrarySearchActivity.class));
        if (i.getBooleanExtra("download", false)) {
            Intent service = new Intent(this, DownloadService.class).setAction(DownloadService.ACTION_RESUME);
            service.putExtra("webSeedOnly", i.getBooleanExtra("webSeedOnly", false)); service.putExtra("directPeer", i.getStringExtra("directPeer")); startForegroundService(service);
        }
    }
}
