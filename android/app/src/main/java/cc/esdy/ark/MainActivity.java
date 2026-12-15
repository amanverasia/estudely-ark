package cc.esdy.ark;

import static cc.esdy.ark.ui.ArkUi.gb;

import cc.esdy.ark.ui.ArkUi;
import cc.esdy.ark.ui.BackCompat;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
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
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

import org.kiwix.libkiwix.JNIKiwix;

/** Bookshelf, subject catalogue and live downloads. LibraryEngine remains the source of truth. */
public class MainActivity extends ArkActivity {
    private static final int REQUEST_BOOKS = 42, REQUEST_READINESS = 43, REQUEST_BACKUP = 44;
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
    private LibrarySettings settings;
    private final Set<AlertDialog> alerts = new HashSet<>();
    private LibraryTransfers transfers;
    private LibrarySnapshot snapshot;
    private String readinessAction;
    private String renderedKey = "";
    private final List<Consumer<LibrarySnapshot>> bindings = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LibraryWork work = new LibraryWork();
    private boolean refreshing, refreshAgain;
    private final Consumer<String> listener = message -> ui.post(this::requestSnapshot);

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        new JNIKiwix(this);
        engine = LibraryEngine.get(this);
        style = new ArkUi(this);
        style.applyWindow(this);
        presentation = getPreferences(MODE_PRIVATE);
        pending.addAll(presentation.getStringSet("subjectDraft", new HashSet<>()));
        pending.removeIf(id -> engine.catalog.find(id) == null);
        if (state != null) {
            try { screen = Screen.valueOf(state.getString("screen", "LIBRARY")); } catch (IllegalArgumentException ignored) {}
            savedOnly = state.getBoolean("savedOnly");
            for (Screen s : Screen.values()) scrollPositions.put(s, state.getInt("scroll:" + s.name()));
        }
        buildShell();
        body.addView(style.text(getString(R.string.opening), 15, style.muted, false));
        BackCompat.register(this, this::handleBack);
        if (engine.sharingOn()) SeedJob.schedule(this, true);
        DownloadService.restorePending(this);
        if (BuildConfig.DEBUG && state == null) handleTestIntent(getIntent());
        transfers = new LibraryTransfers(this, style, engine, work, ui);
        settings = new LibrarySettings(this, style, engine, transfers, work, ui);
        transfers.restore(state);
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        // Re-evaluate the cover column count without discarding the open sheet or starting another job.
        if (screen == Screen.LIBRARY) render(true);
        root.requestApplyInsets();
    }

    private void buildShell() {
        root = style.column();
        root.setBackgroundColor(style.paper);
        ArkUi.edgeToEdge(root);
        LinearLayout header = style.row();
        header.setPaddingRelative(dp(22), dp(3), dp(12), dp(3));
        TextView brand = style.text("ark.", 25, style.ink, true);
        brand.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        SpannableString wordmark = new SpannableString("ark.");
        wordmark.setSpan(new ForegroundColorSpan(style.blue), 3, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        brand.setText(wordmark);
        header.addView(brand);
        TextView by = style.text("Estudely", 11, style.muted, false);
        by.setPaddingRelative(dp(10), dp(5), 0, 0);
        header.addView(by, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        header.addView(style.iconButton("bookmark", getString(R.string.bookmarks),
                v -> startActivity(new Intent(this, BookmarksActivity.class))));
        header.addView(style.iconButton("wifi", getString(R.string.nearby_library), v -> {
            if (snapshot != null) transfers.showNearby();
        }));
        header.addView(style.iconButton("settings", getString(R.string.settings), v -> { if (snapshot != null) settings.showSettings(); }));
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

    void requestSnapshot() {
        if (!alive || isDestroyed()) return;
        if (refreshing) { refreshAgain = true; return; }
        refreshing = true;
        ui.removeCallbacks(ticker);
        work.snapshot(() -> {
            LibrarySnapshot result = null;
            try {
                result = new LibrarySnapshot(getApplicationContext(), engine);
            } catch (RuntimeException ignored) {
                // The next tick can retry a snapshot that failed.
            } finally {
                LibrarySnapshot next = result;
                ui.post(() -> {
                    refreshing = false;
                    if (!alive || isDestroyed()) return;
                    long delay = next == null ? 2_000 : next.refreshMillis();
                    ui.postDelayed(ticker, refreshAgain ? 0 : delay);
                    refreshAgain = false;
                    if (next == null) return;
                    snapshot = next;
                    settings.libraryUpdated(next);
                    transfers.libraryUpdated(next);
                    if (readinessAction != null) handleReadinessAction();
                    else if (alive && next.queuedForNetwork && next.network.allows(next.mobile) && engine.waitingForNetwork())
                        resumePendingDownload();
                    if (pending.removeAll(next.selected)) saveDraft();
                    render(false);
                });
            }
        });
    }

    private String layoutKey() {
        return screen + ":" + savedOnly + ":" + snapshot.states + ":" + snapshot.running + ":" + snapshot.paused
                + ":" + snapshot.network + ":" + snapshot.queuedForNetwork + ":" + snapshot.mobile + ":" + snapshot.checking + ":" + pending + ":" + storageBusy
                + ":" + snapshot.storageName + ":" + snapshot.storageAvailable + ":" + snapshot.moving
                + ":" + snapshot.moveRecoveryPending + ":" + snapshot.recoveryMessage + ":" + engine.isRechecking()
                + ":" + ImportService.isCopying() + ":" + PackServerService.isRunning() + ":" + ReadingHistory.encode(snapshot.recent);
    }

    void render(boolean force) {
        if (body == null || snapshot == null || isDestroyed()) return;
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

    private void updateBindings() { for (Consumer<LibrarySnapshot> binding : bindings) binding.accept(snapshot); }

    private void show(Screen next) {
        scrollPositions.put(screen, scroll.getScrollY());
        screen = next;
        renderedKey = "";
        render(true);
        scroll.post(() -> scroll.scrollTo(0, scrollPositions.getOrDefault(next, 0)));
    }

    private void heading(String text, String description) {
        TextView title = style.heading(text, 32);
        title.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        title.setLetterSpacing(-.035f);
        body.addView(title);
        if (description != null) {
            TextView intro = style.text(description, 12, style.muted, false);
            style.add(body, intro, 9);
        }
    }

    private void buildLibrary() {
        heading(getString(R.string.bookshelf), null);
        if (!snapshot.storageAvailable || snapshot.moving) {
            LinearLayout notice = style.column();
            notice.setPadding(dp(15), dp(14), dp(15), dp(14));
            notice.setBackground(style.bg(style.soft, 14));
            String title = snapshot.recovering ? getString(R.string.move_recovering)
                    : snapshot.moving ? getString(R.string.move_in_progress)
                    : snapshot.moveRecoveryPending ? getString(R.string.move_attention) : getString(R.string.storage_offline, snapshot.storageName);
            notice.addView(style.text(title, 15, style.ink, true));
            String explanation = snapshot.moving
                    ? getString(R.string.move_pending)
                    : snapshot.moveRecoveryPending ? snapshot.recoveryMessage
                    : getString(R.string.move_missing);
            TextView detail = style.text(explanation, 12, style.muted, false);
            style.add(notice, detail, 6);
            style.add(body, notice, 18);
        }
        if (PackServerService.isRunning())
            style.add(body, style.button(getString(R.string.sharing_live), true, v -> transfers.showShareSheet()), 14);
        if (ImportService.isCopying()) {
            LinearLayout card = style.column();
            card.setPadding(dp(15), dp(14), dp(15), dp(13));
            card.setBackground(style.bg(style.soft, 14));
            card.addView(style.text(getString(R.string.importing), 15, style.ink, true));
            ProgressBar bar = style.progressBar(getString(R.string.import_progress));
            style.add(card, bar, 10);
            TextView detail = style.text("", 12, style.muted, false);
            style.add(card, detail, 8);
            TextView cancel = style.button(getString(R.string.cancel_import), false, v -> transfers.cancelImport());
            style.add(card, cancel, 10);
            bindings.add(s -> {
                int pct = ImportService.progressPercent();
                bar.setProgress(pct < 0 ? 0 : pct);
                detail.setText(ImportService.progressText());
                cancel.setEnabled(!ImportService.isCancelRequested());
            });
            style.add(body, card, 16);
        }
        long stored = 0;
        for (ModuleCatalog.Module m : snapshot.ready) stored += m.bytes;
        for (ModuleCatalog.Module m : snapshot.books) stored += m.bytes;
        List<String> summary = new ArrayList<>();
        if (!snapshot.ready.isEmpty() || snapshot.books.isEmpty())
            summary.add(quantity(R.plurals.subjects_ready, snapshot.ready.size()));
        if (!snapshot.books.isEmpty()) summary.add(quantity(R.plurals.individual_books, snapshot.books.size()));
        if (snapshot.hasSaved()) summary.add(getString(R.string.saved_size, gb(stored)));
        TextView meta = style.text(String.join(" · ", summary), 12, style.muted, false);
        style.add(body, meta, 10);
        LinearLayout tools = style.row();
        if (snapshot.hasSaved()) addTool(tools, R.string.shelf_ask, () -> startActivity(new Intent(this, AskActivity.class)));
        addTool(tools, R.string.shelf_study, () -> startActivity(new Intent(this, StudyActivity.class)));
        addTool(tools, R.string.shelf_readiness, () ->
                startActivityForResult(new Intent(this, ReadinessActivity.class), REQUEST_READINESS));
        style.add(body, tools, 12);
        if (snapshot.hasSaved()) {
            style.add(body, librarySearchBar(), 14);
            style.add(body, style.button(getString(R.string.browse_books), false, v -> browseBooks()), 10);
            addRecentReading(body);
            if (!snapshot.books.isEmpty()) savedBooks();
        } else {
            LinearLayout empty = style.column();
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(24), dp(34), dp(24), dp(30));
            empty.setBackground(style.bg(style.soft, 18));
            empty.addView(style.icon("book", style.blue, 54));
            TextView welcome = style.text(getString(R.string.welcome), 20, style.ink, true);
            welcome.setGravity(Gravity.CENTER); style.add(empty, welcome, 18);
            TextView copy = style.text(getString(R.string.welcome_detail), 14, style.muted, false);
            copy.setGravity(Gravity.CENTER); style.add(empty, copy, 11);
            style.add(empty, style.button(getString(R.string.browse_books), true, v -> browseBooks()), 22);
            style.add(empty, style.button(getString(R.string.first_subject), false, v -> openSubjects()), 10);
            if (snapshot.storageAvailable) style.add(empty, style.button(getString(R.string.import_drive), false, v -> transfers.startImportPicker()), 10);
            style.add(body, empty, 28);
        }
        if (!snapshot.ready.isEmpty()) {
            section(getString(R.string.ready_section), getString(R.string.all_subjects), this::openSubjects);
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
                    TextView info = style.text(getString(R.string.checked_size, gb(m.bytes)), 11, style.muted, false);
                    style.add(tile, info, 10);
                    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
                    if (j > 0) p.setMarginStart(dp(13));
                    row.addView(tile, p);
                }
                style.add(body, row, i == 0 ? 0 : 20);
            }
        }
        if (!snapshot.incomplete.isEmpty()) buildCompactDownload();
        if (snapshot.hasSaved()) style.add(body, style.button(getString(snapshot.ready.isEmpty()
                ? R.string.browse_subjects : R.string.next_subject), false, v -> openSubjects()), 21);
        TextView note = style.text(getString(R.string.offline_note), 11, style.muted, false);
        note.setGravity(Gravity.CENTER); style.add(body, note, 12);
    }

    private void addTool(LinearLayout row, int label, Runnable action) {
        TextView button = style.button(getString(label), false, v -> action.run());
        button.setPadding(dp(4), dp(8), dp(4), dp(8));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() > 0) params.setMarginStart(dp(7));
        row.addView(button, params);
    }

    private void savedBooks() {
        List<ModuleCatalog.Module> books = snapshot.books;
        section(getString(R.string.individual_section), books.size() > 5 ? getString(R.string.all_saved_books) : null, () -> {
            String[] titles = new String[books.size()];
            for (int i = 0; i < titles.length; i++) titles[i] = books.get(i).title(this);
            showAlert(new AlertDialog.Builder(this).setTitle(R.string.individual_section)
                    .setItems(titles, (d, i) -> openModule(books.get(i)))
                    .setNegativeButton(android.R.string.cancel, null).create());
        });
        LinearLayout list = panel();
        for (int i = 0; i < Math.min(5, books.size()); i++) {
            ModuleCatalog.Module book = books.get(i);
            if (i > 0) list.addView(style.divider());
            String detail = getString(R.string.checked_size, gb(book.bytes));
            LinearLayout row = style.simpleRow(style.iconName(book), book.title(this), detail);
            row.addView(style.icon("next", style.blue, 18));
            style.clickable(row, style.card, 10, v -> openModule(book));
            ArkUi.group(row, book.title(this) + ", " + detail);
            list.addView(row);
        }
        body.addView(list);
    }

    /** The entry point for searching every saved archive at once. */
    private View librarySearchBar() {
        LinearLayout bar = style.row();
        bar.setPadding(dp(13), dp(11), dp(13), dp(11));
        bar.setBackground(style.bg(style.card, 13, style.line));
        bar.addView(style.icon("search", style.muted, 19));
        TextView hint = style.text(getString(R.string.search_saved), 14, style.muted, false);
        hint.setPaddingRelative(dp(10), 0, 0, 0);
        bar.addView(hint, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(style.icon("next", style.blue, 17));
        style.clickable(bar, style.card, 13, v -> startActivity(new Intent(this, LibrarySearchActivity.class)));
        ArkUi.group(bar, getString(R.string.search_saved));
        return bar;
    }

    /** The three most recent articles, so reopening a book lands where the reader left off. */
    private void addRecentReading(LinearLayout body) {
        List<ReadingHistory.Entry> recent = snapshot.recent;
        if (recent.isEmpty()) return;
        section(getString(R.string.continue_reading), null, null);
        LinearLayout panel = panel();
        for (int i = 0; i < recent.size(); i++) {
            if (i > 0) panel.addView(style.divider());
            ReadingHistory.Entry entry = recent.get(i);
            LinearLayout row = style.row();
            row.setPaddingRelative(dp(13), dp(12), dp(11), dp(12));
            row.setMinimumHeight(dp(64));
            FrameLayout icon = new FrameLayout(this);
            icon.setBackground(style.bg(style.soft, 10));
            icon.addView(style.icon("book", style.blue, 19), new FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER));
            row.addView(icon, new LinearLayout.LayoutParams(dp(34), dp(38)));
            LinearLayout copy = style.column();
            copy.setPaddingRelative(dp(11), 0, dp(8), 0);
            TextView title = style.text(entry.title, 14, style.ink, true);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            copy.addView(title);
            TextView detail = style.text(getString(R.string.continue_in, entry.archiveTitle), 11, style.muted, false);
            detail.setPadding(0, dp(4), 0, 0);
            copy.addView(detail);
            row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(style.icon("next", style.muted, 17));
            style.clickable(row, style.card, 12, v -> startActivity(new Intent(this, ZimActivity.class)
                    .putExtra("path", entry.archivePath)
                    .putExtra("entry", entry.entryPath)));
            ArkUi.group(row, getString(R.string.continue_title, entry.title, entry.archiveTitle));
            panel.addView(row);
        }
        style.add(body, panel, 10);
    }

    private void buildCompactDownload() {
        LinearLayout card = style.column(); card.setPaddingRelative(dp(13), dp(10), dp(7), dp(13));
        card.setBackground(style.bg(style.soft, 15));
        LinearLayout row = style.row();
        row.addView(style.icon(snapshot.incomplete.size() == 1 ? style.iconName(snapshot.incomplete.get(0)) : "download", style.blue, 24));
        LinearLayout copy = style.column(); copy.setPaddingRelative(dp(11), 0, 0, 0);
        copy.addView(style.text(downloadTitle(), 13, style.ink, true));
        TextView detail = style.text("", 11, style.muted, false); style.add(copy, detail, 4);
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(style.iconButton("next", getString(R.string.view_downloads), v -> show(Screen.DOWNLOADS)));
        card.addView(row);
        ProgressBar progress = style.progressBar(getString(R.string.download_progress, downloadTitle())); style.add(card, progress, 10);
        bindings.add(s -> {
            detail.setText(getString(R.string.details, downloadStatus(), getString(R.string.size_of, gb(totalDone()), gb(totalWanted()))));
            progress.setProgress(percent());
        });
        style.add(body, card, 27);
    }

    private void buildSubjects() {
        heading(getString(R.string.explore), getString(R.string.explore_detail));
        style.add(body, style.button(getString(R.string.browse_books), false, v -> browseBooks()), 14);
        LinearLayout filters = style.row(); filters.setPadding(dp(4), dp(4), dp(4), dp(4));
        filters.setBackground(style.bg(style.soft, 12));
        filter(filters, getString(R.string.available_count, engine.catalog.modules.size() - snapshot.ready.size()), !savedOnly, false);
        filter(filters, getString(R.string.on_phone, snapshot.ready.size()), savedOnly, true);
        style.add(body, filters, 19);
        LinearLayout catalogue = panel();
        int count = 0;
        for (ModuleCatalog.Module m : engine.catalog.modules) {
            boolean ready = snapshot.states.get(m.id) == LibraryEngine.State.READY;
            if (savedOnly != ready) continue;
            if (count++ > 0) catalogue.addView(style.divider());
            catalogue.addView(subjectRow(m, ready));
        }
        if (count == 0) {
            TextView empty = style.text(getString(R.string.downloaded_empty), 14, style.muted, false);
            empty.setPadding(dp(16), dp(24), dp(16), dp(24)); catalogue.addView(empty);
        }
        style.add(body, catalogue, 15);
        if (!savedOnly) {
            LinearLayout total = style.row();
            TextView chosen = style.text(quantity(R.plurals.subjects_selected, pending.size()), 12, style.ink, true);
            total.addView(chosen, new LinearLayout.LayoutParams(0, -2, 1));
            long bytes = 0; for (String id : pending) { ModuleCatalog.Module m = engine.catalog.find(id); if (m != null) bytes += snapshot.additionalBytes(m); }
            total.addView(style.text(gb(bytes), 12, style.muted, false)); footer.addView(total);
            TextView download = style.button(getString(R.string.add_downloads), true, v -> addSubjects());
            download.setEnabled(!pending.isEmpty() && !storageBusy && !engine.isRechecking()
                    && snapshot.storageAvailable && !snapshot.moving);
            download.setAlpha(download.isEnabled() ? 1f : .45f);
            style.add(footer, download, 10);
            TextView note = style.text(getString(snapshot.mobile ? R.string.allow_mobile : R.string.wifi_only)
                    + " · " + getString(R.string.available_size, gb(snapshot.free)), 11, style.muted, false);
            note.setGravity(Gravity.CENTER); style.add(footer, note, 8);
        }
    }

    private View subjectRow(ModuleCatalog.Module m, boolean ready) {
        boolean active = snapshot.selected.contains(m.id) && !ready;
        boolean selected = pending.contains(m.id);
        LinearLayout row = style.row(); row.setPadding(dp(13), dp(13), dp(13), dp(13)); row.setMinimumHeight(dp(70));
        FrameLayout icon = new FrameLayout(this); icon.setBackground(style.bg(subjectTint(m), 10));
        icon.addView(style.icon(style.iconName(m), subjectInk(m), 21), new FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER));
        row.addView(icon, new LinearLayout.LayoutParams(dp(36), dp(38)));
        LinearLayout words = style.column(); words.setPaddingRelative(dp(11), 0, dp(7), 0);
        words.addView(style.text(style.shortTitle(m), 13, style.ink, true));
        TextView subtitle = style.text("", 11, style.muted, false); style.add(words, subtitle, 4);
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        if (ready) {
            subtitle.setText(getString(R.string.checked_size, gb(m.bytes)));
            row.addView(style.icon("next", style.blue, 19));
            style.clickable(row, style.card, 10, v -> openModule(m));
            ArkUi.group(row, getString(R.string.ready_open, m.title(this)));
        } else if (active) {
            subtitle.setText(gb(m.bytes));
            TextView status = style.text("", 11, style.blue, true); row.addView(status);
            bindings.add(s -> {
                subtitle.setText(getString(R.string.details, gb(m.bytes), moduleStatus(m)));
                status.setText(s.states.get(m.id) == LibraryEngine.State.CHECKING ? getString(R.string.checking) : modulePercent(m) + "%");
            });
            style.clickable(row, style.card, 10, v -> show(Screen.DOWNLOADS));
            ArkUi.group(row, getString(R.string.progress_open, m.title(this)));
        } else {
            String size = snapshot.additionalBytes(m) == m.bytes ? gb(m.bytes)
                    : getString(R.string.complete_subject, gb(snapshot.additionalBytes(m)));
            subtitle.setText(m.optional
                    ? getString(R.string.details_three, size, getString(R.string.optional), conciseDescription(m))
                    : getString(R.string.details, size, conciseDescription(m)));
            FrameLayout check = new FrameLayout(this);
            check.setBackground(style.bg(selected ? style.blue : style.card, 10, selected ? style.blue : style.line));
            if (selected) check.addView(style.icon("check", style.dark ? style.paper : android.graphics.Color.WHITE, 14), new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER));
            row.addView(check, new LinearLayout.LayoutParams(dp(20), dp(20)));
            style.clickable(row, selected ? style.soft : style.card, 10, v -> {
                if (!pending.add(m.id)) pending.remove(m.id);
                saveDraft();
                render(true);
            });
            row.setSelected(selected);
            ArkUi.group(row, m.title(this) + ", " + subtitle.getText());
        }
        return row;
    }

    private String conciseDescription(ModuleCatalog.Module m) {
        switch (style.iconName(m)) {
            case "leaf": return getString(R.string.desc_food);
            case "code": return getString(R.string.desc_code);
            case "health": return getString(R.string.desc_health);
            case "map": return getString(R.string.desc_map);
            case "repair": return getString(R.string.desc_repair);
            default: return m.description(this);
        }
    }

    private void filter(LinearLayout filters, String title, boolean on, boolean saved) {
        TextView control = style.text(title, 12, on ? style.blue : style.muted, on);
        control.setGravity(Gravity.CENTER); control.setPadding(dp(5), dp(10), dp(5), dp(10));
        style.clickable(control, on ? style.card : style.soft, 9, v -> {
            savedOnly = saved; scrollPositions.put(Screen.SUBJECTS, 0); scroll.scrollTo(0, 0); render(true);
        });
        control.setSelected(on);
        filters.addView(control, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void buildDownloads() {
        heading(getString(R.string.downloads_heading), snapshot.incomplete.isEmpty() ? getString(R.string.downloads_idle) : getString(R.string.downloads_active));
        if (!snapshot.incomplete.isEmpty()) {
            LinearLayout card = panel(); card.setPadding(dp(16), dp(18), dp(16), dp(15));
            LinearLayout top = style.row();
            ArkUi.Dial dial = style.progressDial(percent()); top.addView(dial);
            LinearLayout copy = style.column(); copy.setPaddingRelative(dp(16), 0, 0, 0);
            copy.addView(style.text(downloadTitle(), 16, style.ink, true));
            TextView amount = style.text("", 13, style.muted, false); style.add(copy, amount, 7);
            TextView state = style.text("", 11, style.muted, false); style.add(copy, state, 6);
            top.addView(copy, new LinearLayout.LayoutParams(0, -2, 1)); card.addView(top);
            LinearLayout controls = style.row();
            TextView hint = style.text(snapshot.mobile ? getString(R.string.allow_mobile) : getString(R.string.wifi_only), 11, style.muted, false);
            controls.addView(hint, new LinearLayout.LayoutParams(0, -2, 1));
            boolean pausing = (snapshot.running || snapshot.queuedForNetwork) && !snapshot.paused;
            boolean several = snapshot.incomplete.size() > 1;
            boolean anyPaused = snapshot.states.containsValue(LibraryEngine.State.PAUSED);
            // Subjects paused one by one stay paused unless nothing else is left to download.
            boolean onlyPaused = anyPaused && counted().isEmpty();
            String label = pausing ? (several ? getString(R.string.pause_all) : getString(R.string.pause))
                    : onlyPaused ? (several ? getString(R.string.resume_all) : getString(R.string.resume))
                    : snapshot.paused || snapshot.limited || anyPaused || totalDone() > 0 ? getString(R.string.resume) : getString(R.string.start_download);
            TextView action = style.button(label, false, v -> {
                if ((DownloadService.isRunning() || engine.waitingForNetwork()) && !engine.pausedByUser()) DownloadService.pause(this);
                else { if (engine.waiting().isEmpty()) engine.clearPausedModules(); resumeDownloads(); }
                requestSnapshot();
            });
            action.setBackground(style.ripple(style.soft, 10)); controls.addView(action);
            style.add(card, controls, 17); style.add(body, card, 22);
            bindings.add(s -> {
                dial.setProgress(s.checking != null ? -1 : percent());
                amount.setText(getString(R.string.size_of, gb(totalDone()), gb(totalWanted())));
                state.setText(downloadStatus());
            });
            if (snapshot.running) style.add(body, transferPanel(), 12);
            section(getString(R.string.in_download), getString(R.string.add_subjects), this::openSubjects);
            LinearLayout tasks = panel(); int n = 0;
            for (ModuleCatalog.Module m : snapshot.incomplete) {
                if (n++ > 0) tasks.addView(style.divider());
                tasks.addView(downloadRow(m));
            }
            body.addView(tasks);
        } else {
            LinearLayout empty = style.column(); empty.setGravity(Gravity.CENTER); empty.setPadding(dp(20), dp(26), dp(20), dp(26));
            empty.addView(style.icon(snapshot.hasSaved() ? "check" : "download", style.blue, 46));
            TextView message = style.text(getString(snapshot.hasSaved() ? R.string.everything_ready : R.string.no_downloads), 20, style.ink, true);
            message.setGravity(Gravity.CENTER); style.add(empty, message, 16);
            style.add(empty, style.button(getString(R.string.choose_subjects), false, v -> openSubjects()), 19); style.add(body, empty, 20);
        }
        if (!snapshot.books.isEmpty()) savedBooks();
        if (!snapshot.ready.isEmpty()) {
            section(getString(R.string.saved_checked), quantity(R.plurals.subject_count, snapshot.ready.size()), null);
            LinearLayout ready = panel(); int n = 0;
            for (ModuleCatalog.Module m : snapshot.ready) {
                if (n++ > 0) ready.addView(style.divider());
                LinearLayout row = style.simpleRow(style.iconName(m), style.shortTitle(m), getString(R.string.ready_offline, gb(m.bytes)));
                row.addView(style.icon("check", style.blue, 18));
                style.clickable(row, style.card, 10, v -> openModule(m));
                ArkUi.group(row, getString(R.string.ready_open, m.title(this)));
                ready.addView(row);
            }
            body.addView(ready);
        }
        TextView trust = style.text(getString(R.string.trust_detail), 12, style.muted, false);
        style.add(body, trust, 20);
        TextView status = style.text("", 12, style.muted, false); style.add(body, status, 12);
        bindings.add(s -> { String copy = friendlyMessage(); status.setText(copy); status.setVisibility(copy.isEmpty() ? View.GONE : View.VISIBLE); });
        style.add(body, style.button(getString(R.string.storage_manage), false, v -> settings.showStorage()), 17);
    }

    private View downloadRow(ModuleCatalog.Module m) {
        LinearLayout column = style.column(); column.setPaddingRelative(dp(13), dp(4), dp(2), dp(12));
        LinearLayout row = style.simpleRow(style.iconName(m), style.shortTitle(m), gb(m.bytes)); row.setPadding(0, 0, 0, dp(5));
        TextView status = style.text("", 11, style.blue, true); row.addView(status);
        boolean paused = snapshot.states.get(m.id) == LibraryEngine.State.PAUSED;
        boolean checking = snapshot.states.get(m.id) == LibraryEngine.State.CHECKING;
        boolean failed = snapshot.states.get(m.id) == LibraryEngine.State.FAILED;
        if (failed && !snapshot.running && !snapshot.moving && snapshot.storageAvailable) {
            TextView retry = style.button(getString(R.string.retry), false, v -> retrySubject(m));
            retry.setContentDescription(getString(R.string.retry_subject, m.title(this)));
            row.addView(retry);
        } else if (!checking && snapshot.storageAvailable && !snapshot.moving) {
            row.addView(style.iconButton(paused ? "play" : "pause",
                    getString(paused ? R.string.resume_subject : R.string.pause_subject, m.title(this)), v -> toggleSubject(m, !paused)));
        } else {
            status.setPaddingRelative(0, 0, dp(11), 0);
        }
        column.addView(row);
        ProgressBar progress = style.progressBar(getString(R.string.download_progress, m.title(this)));
        LinearLayout.LayoutParams bar = new LinearLayout.LayoutParams(-1, -2); bar.setMarginEnd(dp(11));
        column.addView(progress, bar);
        bindings.add(s -> { status.setText(moduleStatus(m)); progress.setProgress(modulePercent(m)); });
        return column;
    }

    private void retrySubject(ModuleCatalog.Module m) {
        if (engine.state(m) != LibraryEngine.State.FAILED || DownloadService.isRunning()
                || storageBusy || engine.isRechecking()) { requestSnapshot(); return; }
        // Verification has already marked the resume file stale. Don't resume unrelated subjects.
        engine.addSelected(java.util.Collections.singleton(m.id));
        if (!engine.waitingForNetwork()) engine.resumeOnly(m.id);
        resumeDownloads();
        requestSnapshot();
    }

    /** Pauses or resumes one subject; the others carry on as they were. */
    private void toggleSubject(ModuleCatalog.Module m, boolean pause) {
        if (pause) {
            engine.setModulePaused(m.id, true);
            // Nothing left to fetch: stop the service the same way the Pause button does.
            if ((DownloadService.isRunning() || engine.waitingForNetwork()) && engine.waiting().isEmpty()) DownloadService.pause(this);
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
        card.addView(style.heading(getString(R.string.connection), 13));
        LinearLayout grid1 = style.row(), grid2 = style.row();
        TextView down = statTile(grid1, getString(R.string.download)), up = statTile(grid1, getString(R.string.upload));
        TextView peers = statTile(grid2, getString(R.string.peers)), eta = statTile(grid2, getString(R.string.time_left));
        style.add(card, grid1, 10); style.add(card, grid2, 8);
        TextView detail = style.text("", 11, style.muted, false); style.add(card, detail, 11);
        TextView source = style.text("", 11, style.blue, true); style.add(card, source, 6);
        bindings.add(s -> {
            LibraryEngine.Metrics x = s.metrics;
            boolean web = x.webFile != null;
            long rate = web ? x.webRate : x.downRate;
            down.setText(x.torrent || web ? DownloadService.speed(rate) : "–");
            up.setText(x.torrent ? DownloadService.speed(x.upRate) : "–");
            peers.setText(!x.torrent ? "–" : x.seeds > 0 ? getString(R.string.full_seeds, x.peers, x.seeds) : Integer.toString(x.peers));
            eta.setText(timeLeft(rate));
            if (x.torrent) {
                detail.setText(getString(R.string.connection_detail, x.peers, quantity(R.plurals.links, x.connections),
                        x.knownPeers, x.seeds, quantity(R.plurals.nodes, x.dhtNodes), gb(x.sessionDown), gb(x.sessionUp)));
            } else {
                detail.setText(web ? getString(R.string.peers_paused) : getString(R.string.not_connected));
            }
            source.setText(web ? getString(R.string.archive_source, x.webFile)
                    : x.torrent ? getString(x.peers > 0 ? R.string.from_peers : R.string.looking_peers) : "");
            source.setVisibility(source.getText().length() == 0 ? View.GONE : View.VISIBLE);
        });
        return card;
    }

    private TextView statTile(LinearLayout row, String label) {
        LinearLayout tile = style.column(); tile.setPadding(dp(11), dp(9), dp(11), dp(10));
        tile.setBackground(style.bg(style.soft, 11));
        tile.addView(style.text(label, 11, style.muted, false));
        TextView value = style.text("–", 15, style.ink, true); style.add(tile, value, 3);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() > 0) p.setMarginStart(dp(8));
        if (Build.VERSION.SDK_INT >= 28) tile.setScreenReaderFocusable(true);
        row.addView(tile, p);
        return value;
    }

    /** Remaining bytes of the subjects still downloading, at the current speed. */
    private String timeLeft(long rate) {
        long left = 0;
        for (ModuleCatalog.Module m : snapshot.incomplete)
            if (snapshot.states.get(m.id) != LibraryEngine.State.PAUSED) left += m.bytes - snapshot.bytes(m);
        if (left <= 0) return "–";
        if (rate < 1024) return getString(R.string.waiting);
        long sec = left / rate;
        if (sec < 60) return getString(R.string.less_minute);
        if (sec < 3600) return getString(R.string.minutes_left, sec / 60);
        if (sec < 48 * 3600) return getString(R.string.hours_left, sec / 3600, sec % 3600 / 60);
        return quantity(R.plurals.days_left, sec / 86400);
    }

    private void buildNavigation() {
        for (Screen target : Screen.values()) {
            boolean on = target == screen;
            LinearLayout tab = style.column(); tab.setGravity(Gravity.CENTER); tab.setPadding(dp(3), dp(3), dp(3), dp(3)); tab.setMinimumHeight(dp(52));
            FrameLayout pill = new FrameLayout(this); if (on) pill.setBackground(style.bg(style.soft, 16));
            pill.addView(style.icon(target == Screen.LIBRARY ? "book" : target == Screen.SUBJECTS ? "grid" : "download", on ? style.blue : style.muted, 21), new FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER));
            tab.addView(pill, new LinearLayout.LayoutParams(dp(51), dp(29)));
            String label = target == Screen.LIBRARY ? getString(R.string.library) : target == Screen.SUBJECTS ? getString(R.string.subjects) : getString(R.string.downloads);
            TextView text = style.text(label, 11, on ? style.blue : style.muted, on); text.setGravity(Gravity.CENTER); style.add(tab, text, 3);
            style.clickable(tab, style.card, 14, v -> show(target));
            tab.setSelected(on);
            ArkUi.group(tab, label);
            navigation.addView(tab, new LinearLayout.LayoutParams(0, -2, 1));
        }
    }

    private void section(String title, String action, Runnable click) {
        LinearLayout row = style.row();
        row.addView(style.heading(title, 15), new LinearLayout.LayoutParams(0, -2, 1));
        if (action != null) {
            TextView label = style.text(action, 11, click == null ? style.muted : style.blue, false);
            label.setPaddingRelative(dp(8), dp(10), 0, dp(10)); label.setGravity(Gravity.CENTER_VERTICAL);
            if (click != null) style.clickable(label, style.paper, 10, v -> click.run());
            row.addView(label);
        }
        style.add(body, row, 18); body.addView(style.space(5));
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

    private void addSubjects() {
        Set<String> subjects = new HashSet<>(pending);
        for (ModuleCatalog.Module item : snapshot.incomplete) {
            if (item.isBook() && subjects.contains(item.folder)) {
                showAlert(new AlertDialog.Builder(this).setTitle(R.string.upgrade_subject)
                        .setMessage(R.string.upgrade_subject_detail)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.add_downloads, (d, w) -> addDownloads(subjects, false)).create());
                return;
            }
        }
        addDownloads(subjects, false);
    }

    private void addDownloads(Set<String> additions, boolean fromBooks) {
        if (additions.isEmpty() || storageBusy) return;
        String reason = DownloadService.blocked(this, engine);
        if (reason != null) { toast(reason); return; }
        runStorageJob(() -> {
            Set<String> queue = engine.pausedByUser() ? new HashSet<>() : engine.waiting();
            queue.addAll(additions);
            long need = engine.bytesStillNeeded(queue), free = engine.allocatableBytes();
            return () -> {
                if (need > free) {
                    AlertDialog.Builder alert = new AlertDialog.Builder(this).setTitle(getString(R.string.space_error))
                            .setMessage(getString(R.string.download_space, gb(need), gb(free)))
                            .setPositiveButton(getString(R.string.ok), null);
                    if (fromBooks) alert.setNeutralButton(R.string.catalog_review, (d, w) ->
                            startActivityForResult(new Intent(this, BookCatalogActivity.class)
                                    .putStringArrayListExtra(BookCatalogActivity.EXTRA_BOOKS, new ArrayList<>(additions)), REQUEST_BOOKS));
                    showAlert(alert.create());
                    return;
                }
                engine.addSelected(additions);
                pending.removeAll(additions);
                saveDraft();
                show(Screen.DOWNLOADS);
                resumeDownloads();
            };
        }, getString(R.string.add_error));
    }

    /** Runs storage I/O on the job queue and applies the result on the UI thread. */
    void runStorageJob(Callable<Runnable> operation, String failureMessage) {
        storageBusy = true;
        render(true);
        work.job(() -> {
            Runnable result = null;
            try {
                result = operation.call();
            } catch (Exception e) {
                android.util.Log.w("EstudelyArk", failureMessage, e);
            } finally {
                Runnable complete = result;
                ui.post(() -> {
                    storageBusy = false;
                    if (isDestroyed()) return;
                    try {
                        if (complete == null) toast(failureMessage);
                        else complete.run();
                    } finally {
                        render(false);
                        requestSnapshot();
                    }
                });
            }
        });
    }

    void requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    private void resumeDownloads() {
        if (engine.isRechecking()) { toast(getString(R.string.check_wait)); return; }
        if (engine.selected().isEmpty()) { openSubjects(); return; }
        if (engine.isMoving() || LibraryMoveService.isRunning()) { toast(getString(R.string.move_wait)); return; }
        if (!engine.storageAvailable()) { toast(storageBlockMessage()); return; }
        requestNotifications();
        startForegroundService(new Intent(this, DownloadService.class));
    }

    private String downloadTitle() {
        List<ModuleCatalog.Module> h = headline();
        return h.size() == 1 ? style.shortTitle(h.get(0)) : quantity(R.plurals.download_items, h.size());
    }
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
        if (snapshot.moving) return snapshot.recovering ? getString(R.string.move_finishing) : getString(R.string.move_running);
        if (snapshot.moveRecoveryPending) return getString(R.string.move_attention);
        if (!snapshot.storageAvailable) return getString(R.string.storage_reinsert, snapshot.storageName);
        if (snapshot.paused) return getString(R.string.paused_user);
        if (snapshot.checking != null) return getString(R.string.checking_files);
        if (snapshot.queuedForNetwork) return snapshot.network.allows(snapshot.mobile)
                ? getString(R.string.resume_ready) : getString(snapshot.network.waitingMessage(snapshot.mobile));
        if (snapshot.running) return getString(R.string.downloading);
        if (snapshot.limited) return getString(R.string.paused_android);
        return totalDone() > 0 ? getString(R.string.resume_ready) : getString(R.string.download_ready);
    }
    private String moduleStatus(ModuleCatalog.Module m) {
        if (snapshot.moving) return snapshot.recovering ? getString(R.string.finishing_move) : getString(R.string.moving_library);
        if (snapshot.moveRecoveryPending) return getString(R.string.move_problem);
        if (!snapshot.storageAvailable) return getString(R.string.storage_offline, snapshot.storageName);
        LibraryEngine.State s = snapshot.states.get(m.id);
        if (s == LibraryEngine.State.CHECKING) return getString(R.string.file_check);
        if (s == LibraryEngine.State.PAUSED) return getString(R.string.paused_user);
        if (s == LibraryEngine.State.FAILED) return getString(R.string.check_failed);
        if (snapshot.paused) return getString(R.string.paused);
        if (snapshot.queuedForNetwork) return getString(R.string.queued);
        if (!snapshot.running) return snapshot.bytes(m) > 0 ? getString(R.string.resume_ready) : getString(R.string.not_downloaded);
        return getString(R.string.downloaded_size, gb(snapshot.bytes(m)));
    }
    private String friendlyMessage() {
        String m = snapshot.message == null ? "" : snapshot.message;
        if (m.contains("Internet Archive copy not available")) return getString(R.string.backup_error);
        if (m.startsWith("Download stopped:")) return getString(R.string.download_stopped);
        if (m.contains("could not be checked")) return getString(R.string.verify_failed);
        return "";
    }

    private String storageBlockMessage() {
        if (engine.moveNeedsRecovery() && engine.recoveryMessage() != null && !engine.recoveryMessage().isEmpty())
            return engine.recoveryMessage();
        return getString(R.string.storage_to_continue, engine.storageName());
    }

    private void openSubjects() { savedOnly = false; show(Screen.SUBJECTS); }
    private void browseBooks() {
        if (storageBusy) { toast(getString(R.string.operation_wait)); return; }
        startActivityForResult(new Intent(this, BookCatalogActivity.class), REQUEST_BOOKS);
    }

    private void openModule(ModuleCatalog.Module m) {
        if (engine.isMoving() || LibraryMoveService.isRunning()) { toast(getString(R.string.move_wait)); return; }
        if (!engine.storageAvailable()) { toast(storageBlockMessage()); return; }
        if (engine.state(m) != LibraryEngine.State.READY) { toast(getString(R.string.subject_busy)); return; }
        if (m.isBook()) {
            File file = new File(engine.packDir(), m.id);
            Class<?> reader = m.id.endsWith(".pdf") ? PdfActivity.class : ZimActivity.class;
            startActivity(new Intent(this, reader).putExtra("path", file.getAbsolutePath()));
        } else startActivity(new Intent(this, ModuleActivity.class).putExtra("module", m.id));
    }

    void openBackup() {
        dismissSheet();
        startActivityForResult(new Intent(this, BackupActivity.class), REQUEST_BACKUP);
    }

    private void handleReadinessAction() {
        String action = readinessAction;
        readinessAction = null;
        switch (action) {
            case "verify": settings.recheckLibrary(); break;
            case "downloads": show(Screen.DOWNLOADS); break;
            case "storage": settings.showStorage(); break;
            case "share": transfers.showShareSheet(); break;
            case "books": browseBooks(); break;
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        transfers.onPermissionsResult(request);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQUEST_READINESS) {
            // Wait for a fresh snapshot on resume, including after the OS recreated this Activity.
            if (result == RESULT_OK && data != null) readinessAction = data.getStringExtra("action");
            return;
        }
        if (request == REQUEST_BACKUP) {
            if (result == RESULT_OK) recreate();
            return;
        }
        if (request == REQUEST_BOOKS) {
            if (result != RESULT_OK || data == null) return;
            ArrayList<String> ids = data.getStringArrayListExtra(BookCatalogActivity.EXTRA_BOOKS);
            if (ids == null) return;
            Set<String> existing = engine.selected(), additions = new java.util.LinkedHashSet<>();
            for (String id : ids) {
                ModuleCatalog.Module m = engine.catalog.find(id);
                if (m != null && !existing.contains(id) && !existing.contains(m.folder)) additions.add(id);
            }
            addDownloads(additions, true);
            return;
        }
        transfers.onActivityResult(request, result, data);
    }

    boolean storageBusy() { return storageBusy; }
    boolean isActive() { return alive; }
    void dismissSheet() { settings.dismissSheet(); }
    void forgetDraft(String id) { pending.remove(id); saveDraft(); }

    AlertDialog showAlert(AlertDialog dialog) {
        dialog.setOnDismissListener(d -> alerts.remove(dialog));
        alerts.add(dialog);
        dialog.show();
        return dialog;
    }

    private void saveDraft() { presentation.edit().putStringSet("subjectDraft", new HashSet<>(pending)).apply(); }
    private int dp(float value) { return style.dp(value); }
    private LinearLayout panel() { LinearLayout p = style.column(); p.setBackground(style.bg(style.card, 15, style.line)); p.setClipToOutline(true); return p; }
    private ScrollView scrollable(View child) { ScrollView s = new ScrollView(this); s.addView(child); return s; }
    void toast(String message) { if (!isDestroyed()) android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show(); }

    private final Runnable ticker = () -> { transfers.maybeShowImportResult(); requestSnapshot(); };
    @Override protected void onResume() {
        super.onResume(); alive = true; engine.addListener(listener);
        transfers.maybeShowImportResult();
        engine.recoverInBackground();
        if (engine.pausedByLimit()) resumePendingDownload();
        ui.post(ticker);
    }

    private void resumePendingDownload() {
        // The picker result arrives before onResume. Keep the download paused while its pack is being chosen.
        if (!engine.pausedByUser() && !DownloadService.isRunning() && !storageBusy
                && !transfers.choosingSource() && !ImportService.isRunning()
                && !engine.isRechecking() && !PackServerService.isRunning() && !LibraryMoveService.isRunning()
                && engine.storageAvailable() && !engine.waiting().isEmpty()) {
            // Resume an existing request silently. Only a user action should open the picker or ask for permission.
            startForegroundService(new Intent(this, DownloadService.class));
        }
    }
    @Override protected void onPause() { alive = false; engine.removeListener(listener); ui.removeCallbacks(ticker); super.onPause(); }
    @Override protected void onStop() {
        transfers.stopReceiveDiscovery();
        super.onStop();
    }
    @Override protected void onDestroy() {
        transfers.close();
        // Dismiss without cancelling so the next activity can reuse the drive grant.
        for (AlertDialog dialog : new ArrayList<>(alerts)) dialog.dismiss();
        alerts.clear();
        if (isFinishing()) transfers.releaseImportTree();
        settings.close();
        work.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        transfers.save(state);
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
            Intent service = new Intent(this, DownloadService.class);
            service.putExtra("webSeedOnly", i.getBooleanExtra("webSeedOnly", false)); service.putExtra("directPeer", i.getStringExtra("directPeer")); startForegroundService(service);
        }
    }
}
