package cc.esdy.ark;

import static cc.esdy.ark.ui.ArkUi.gb;

import cc.esdy.ark.ui.ArkUi;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.DateFormat;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Locale;

/** A read-only snapshot. The shelf owns every action that could change the library or start sharing. */
public final class ReadinessActivity extends ArkActivity {
    public static final String EXTRA_ACTION = "action";
    public static final String ACTION_VERIFY = "verify", ACTION_DOWNLOADS = "downloads",
            ACTION_STORAGE = "storage", ACTION_SHARE = "share", ACTION_BOOKS = "books";

    private ArkUi ui;
    private LibraryWork work;
    private LinearLayout body;
    private TextView refresh;
    private Locale locale;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ArkUi(this);
        ui.applyWindow(this);
        locale = getResources().getConfiguration().getLocales().get(0);
        setTitle(R.string.readiness_title);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        ArkUi.edgeToEdge(root);
        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(3), ui.dp(12), ui.dp(3));
        toolbar.addView(ui.iconButton("back", getString(R.string.to_library), v -> finish()));
        TextView heading = ui.heading(getString(R.string.readiness_title), 16);
        heading.setPaddingRelative(ui.dp(6), 0, ui.dp(6), 0);
        toolbar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        refresh = ui.button(getString(R.string.readiness_refresh), false, v -> load());
        toolbar.addView(refresh);
        root.addView(toolbar);
        root.addView(ui.divider());
        ScrollView scroll = new ScrollView(this);
        body = ui.column();
        body.setPadding(ui.dp(18), 0, ui.dp(18), ui.dp(24));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
    }

    @Override protected void onStart() {
        super.onStart();
        work = new LibraryWork();
        load();
    }

    @Override protected void onStop() {
        work.shutdownNow();
        work = null;
        super.onStop();
    }

    private void load() {
        LibraryWork owner = work;
        Context app = getApplicationContext();
        enabled(refresh, false);
        body.removeAllViews();
        ui.add(body, ui.text(getString(R.string.readiness_loading), 15, ui.muted, false), 20);
        owner.snapshot(() -> {
            ReadinessSnapshot result = null;
            try { result = new ReadinessSnapshot(app); }
            catch (RuntimeException unavailable) {
                if (Thread.currentThread().isInterrupted()) return;
            }
            ReadinessSnapshot snapshot = result;
            runOnUiThread(() -> {
                if (work != owner || isFinishing() || isDestroyed()) return;
                enabled(refresh, true);
                body.removeAllViews();
                if (snapshot == null) {
                    line(body, getString(R.string.readiness_error));
                    action(body, R.string.storage_manage, ACTION_STORAGE, true, true);
                    return;
                }
                render(snapshot);
            });
        });
    }

    private void render(ReadinessSnapshot s) {
        Readiness files = s.files;
        Readiness.Space space = Readiness.space(s.library.free, s.remaining);
        if (!s.available || space != Readiness.Space.OK) storage(s, space);
        LinearLayout here = panel("book", R.string.readiness_offline);
        here.setBackground(ui.bg(ui.soft, 16));
        if (s.available) {
            line(here, files.selectedBooks == 0 ? getString(R.string.readiness_no_books)
                    : getString(R.string.readiness_book_count, files.readableBooks(), files.selectedBooks));
            if (files.readableBooks() > 0)
                note(here, getString(R.string.readiness_formats, files.archives, files.pdfs));
            int map = switch (files.map) {
                case AVAILABLE -> R.string.readiness_map_ready;
                case DAMAGED -> R.string.readiness_map_damaged;
                case UNFINISHED -> R.string.readiness_map_unfinished;
                case NOT_SAVED -> R.string.readiness_map_absent;
                case UNAVAILABLE -> R.string.readiness_unavailable;
            };
            line(here, getString(map));
        } else line(here, getString(R.string.readiness_unavailable));
        note(here, getString(R.string.readiness_as_of,
                DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(new Date(s.asOf))));
        action(here, R.string.readiness_browse, ACTION_BOOKS, true, s.available && !s.library.hasSaved());
        verification(s);
        downloads(s);
        if (s.available && space == Readiness.Space.OK) storage(s, space);
        if (files.readableBooks() > 0 || files.map == Readiness.MapState.AVAILABLE) editions(s);
        sharing(s);
        voices();
    }

    private void verification(ReadinessSnapshot s) {
        LinearLayout card = panel("shield", R.string.readiness_verification);
        Readiness.Check age = Readiness.lastCheck(s.lastFullCheck, s.asOf);
        if (age == Readiness.Check.UNKNOWN) line(card, getString(R.string.readiness_no_check));
        else if (age == Readiness.Check.FUTURE) line(card, getString(R.string.readiness_clock));
        else {
            String date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale)
                    .format(new Date(s.lastFullCheck));
            line(card, getString(R.string.readiness_last_check, date));
            if (age == Readiness.Check.STALE)
                note(card, getString(R.string.readiness_stale, Readiness.RECHECK_DAYS));
        }
        if (s.available && s.library.hasSaved()) {
            if (!s.manifestValid) line(card, getString(R.string.readiness_manifest_error));
            if (s.files.missingFiles > 0) line(card, quantity(R.plurals.readiness_missing, s.files.missingFiles));
            note(card, getString(s.manifestValid && s.files.missingFiles == 0
                    ? R.string.readiness_quick_check : R.string.readiness_check_repair));
            if (s.busy) note(card, busyReason(s));
        } else if (!s.library.canRecheck) note(card, getString(R.string.readiness_save_first));
        else if (s.available) note(card, getString(R.string.readiness_check_repair));
        action(card, R.string.readiness_verify, ACTION_VERIFY, s.canVerify(),
                age != Readiness.Check.RECENT || !s.manifestValid || s.files.missingFiles > 0);
    }

    private void downloads(ReadinessSnapshot s) {
        LinearLayout card = panel("download", R.string.readiness_downloads);
        LibrarySnapshot library = s.library;
        if (library.incomplete.isEmpty()) line(card, getString(R.string.readiness_queue_empty));
        else {
            line(card, getString(R.string.readiness_queue, library.incomplete.size(), s.paused, s.failed));
            if (s.available && s.remaining > 0) note(card, getString(R.string.readiness_left, gb(s.remaining)));
            if (s.failed > 0) line(card, getString(R.string.readiness_retry));
            if (library.checking != null) note(card, getString(R.string.checking_files));
            else if (library.limited) note(card, getString(R.string.paused_android));
            else if (library.queuedForNetwork && library.network != DownloadNetwork.OFFLINE
                    && !library.network.allows(library.mobile))
                note(card, getString(library.network.waitingMessage(library.mobile)));
            else if (library.running) note(card, getString(R.string.downloading));
        }
        if (library.network == DownloadNetwork.OFFLINE) note(card, getString(R.string.readiness_no_internet));
        action(card, s.failed > 0 ? R.string.readiness_repair : R.string.readiness_open_downloads,
                ACTION_DOWNLOADS, true, s.failed > 0);
    }

    private void storage(ReadinessSnapshot s, Readiness.Space space) {
        LinearLayout card = panel("storage", R.string.readiness_storage);
        LibrarySnapshot library = s.library;
        if (s.available) {
            line(card, getString(R.string.details, library.storageName,
                    getString(R.string.available_size, gb(library.free))));
            if (library.cleanupDeferred) note(card, library.recoveryMessage);
            if (s.phonePartials > 0) note(card, getString(R.string.readiness_phone_parts, gb(s.phonePartials)));
            if (s.stages > 0) note(card, getString(R.string.stage_size, gb(s.stages)));
            if (space == Readiness.Space.SHORT) note(card, getString(R.string.readiness_short));
            if (space == Readiness.Space.LOW)
                note(card, getString(R.string.readiness_low, gb(LibraryMover.MARGIN_BYTES)));
        } else if (s.missingCard) line(card, getString(R.string.readiness_card_missing));
        else if (library.moving) line(card, getString(R.string.move_wait));
        else if (library.moveRecoveryPending) line(card, getString(R.string.recovery_attention));
        else line(card, getString(R.string.readiness_storage_blocked));
        action(card, R.string.storage_manage, ACTION_STORAGE, true, !s.available || space != Readiness.Space.OK);
    }

    private void editions(ReadinessSnapshot s) {
        LinearLayout card = panel("outline", R.string.readiness_age);
        Readiness f = s.files;
        if (f.oldestArchive != null) {
            DateTimeFormatter format = DateTimeFormatter.ofPattern("MMM uuuu", locale);
            line(card, getString(R.string.readiness_archives,
                    range(format.format(f.oldestArchive), format.format(f.newestArchive))));
            long months = ChronoUnit.MONTHS.between(f.oldestArchive, YearMonth.now());
            if (months > 0) note(card, quantity(R.plurals.readiness_months, months));
        }
        if (f.oldestPdfYear > 0)
            line(card, getString(R.string.readiness_pdfs,
                    range(Integer.toString(f.oldestPdfYear), Integer.toString(f.newestPdfYear))));
        if (f.undated > 0) line(card, quantity(R.plurals.readiness_unknown_dates, f.undated));
        if (f.undated < f.readableBooks()) note(card, getString(R.string.readiness_edition_note));
        if (f.map == Readiness.MapState.AVAILABLE)
            line(card, s.tileBuild == null ? getString(R.string.readiness_tile_unknown)
                    : getString(R.string.readiness_tile_build,
                            s.tileBuild.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))));
    }

    private String range(String first, String last) {
        return first.equals(last) ? first : getString(R.string.readiness_range, first, last);
    }

    private void sharing(ReadinessSnapshot s) {
        LinearLayout card = panel("wifi", R.string.sharing);
        line(card, getString(s.sharing ? R.string.readiness_nearby_on : R.string.readiness_nearby_off));
        if (s.available && !s.sharing) {
            if (s.apkOnly) note(card, getString(R.string.readiness_app_only));
            else if (s.library.hasSaved() && (!s.manifestValid || s.files.missingFiles > 0))
                note(card, getString(R.string.readiness_share_check));
            else if (s.files.shareableItems() == 0) note(card, getString(R.string.readiness_save_first));
            else note(card, quantity(R.plurals.readiness_shareable, s.files.shareableItems()));
            if (s.busy) note(card, busyReason(s));
        }
        note(card, getString(s.seeding ? R.string.readiness_seeding
                : s.library.sharing ? R.string.readiness_seed_on : R.string.readiness_seed_off));
        action(card, s.sharing ? R.string.sharing_live : R.string.readiness_share, ACTION_SHARE, s.canShare(), false);
    }

    private String busyReason(ReadinessSnapshot s) {
        return getString(s.checking ? R.string.check_running : s.importing ? R.string.import_wait
                : s.seeding ? R.string.readiness_wait_seed : R.string.pause_first);
    }

    private void voices() {
        LinearLayout card = panel("text", R.string.readiness_voice_title);
        TextView status = ui.text(getString(R.string.readiness_voice_prompt), 14, ui.ink, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(card, status, 10);
        ui.add(card, ui.button(getString(R.string.readiness_voice_check), false, button -> {
            enabled(button, false);
            status.setText(R.string.readiness_voice_checking);
            LibraryWork owner = work;
            Context app = getApplicationContext();
            owner.job(() -> {
                Readiness.Voices result = ReadinessSnapshot.checkVoices(app);
                runOnUiThread(() -> {
                    if (work != owner || !status.isAttachedToWindow()) return;
                    enabled(button, true);
                    status.setText(result == null ? getString(R.string.readiness_voice_error)
                            : getString(R.string.readiness_voice_result, voiceLabel(result.english), voiceLabel(result.hindi)));
                });
            });
        }), 10);
    }

    private String voiceLabel(boolean available) {
        return getString(available ? R.string.readiness_voice_found : R.string.readiness_voice_absent);
    }

    private LinearLayout panel(String icon, int title) {
        LinearLayout card = ui.column();
        card.setBackground(ui.bg(ui.card, 16, ui.line));
        card.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(12));
        LinearLayout header = ui.row();
        header.addView(ui.icon(icon, ui.blue, 21));
        TextView label = ui.heading(getString(title), 17);
        label.setPaddingRelative(ui.dp(10), 0, 0, 0);
        header.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(header);
        ui.add(body, card, 14);
        return card;
    }

    private void line(LinearLayout card, String text) { ui.add(card, ui.text(text, 14, ui.ink, false), 10); }
    private void note(LinearLayout card, String text) { ui.add(card, ui.text(text, 13, ui.muted, false), 7); }

    private void action(LinearLayout card, int label, String action, boolean allowed, boolean primary) {
        TextView button = ui.button(getString(label), allowed && primary, v -> {
            setResult(RESULT_OK, new Intent().putExtra(EXTRA_ACTION, action));
            finish();
        });
        enabled(button, allowed);
        ui.add(card, button, 10);
    }

    private static void enabled(View button, boolean on) {
        button.setEnabled(on);
        button.setAlpha(on ? 1f : .45f);
    }
}
