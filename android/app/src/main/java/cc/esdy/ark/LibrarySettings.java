package cc.esdy.ark;

import static cc.esdy.ark.ui.ArkUi.gb;

import cc.esdy.ark.ui.ArkUi;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Owns the settings and storage sheets, including recheck and move progress. */
final class LibrarySettings {
    private final MainActivity activity;
    private final ArkUi style;
    private final LibraryEngine engine;
    private final LibraryTransfers transfers;
    private final LibraryWork work;
    private final Handler ui;
    private LibrarySnapshot snapshot;
    private LibraryRecheck.Job recheckJob;
    private Dialog sheetDialog, moveDialog;

    LibrarySettings(MainActivity activity, ArkUi style, LibraryEngine engine, LibraryTransfers transfers,
                    LibraryWork work, Handler ui) {
        this.activity = activity;
        this.style = style;
        this.engine = engine;
        this.transfers = transfers;
        this.work = work;
        this.ui = ui;
    }

    void libraryUpdated(LibrarySnapshot next) { snapshot = next; }
    void dismissSheet() { if (sheetDialog != null) sheetDialog.dismiss(); }
    void close() {
        if (recheckJob != null) recheckJob.cancel();
        dismissSheet();
        if (moveDialog != null) moveDialog.dismiss();
    }

    private int dp(float value) { return style.dp(value); }

    void showSettings() {
        LinearLayout content = style.column(); content.setPadding(dp(21), dp(8), dp(21), dp(18));
        TextView intro = style.text(activity.getString(R.string.settings_intro), 13, style.muted, false); style.add(content, intro, 6);
        Switch wifi = switchRow(content, activity.getString(R.string.wifi_label), activity.getString(R.string.wifi_detail), !engine.mobileDataAllowed());
        wifi.setOnCheckedChangeListener((b, checked) -> {
            engine.setMobileDataAllowed(!checked);
            DownloadService.policyChanged(activity);
            activity.requestSnapshot();
        });
        Switch share = switchRow(content, activity.getString(R.string.share_library), activity.getString(R.string.share_detail), engine.sharingOn());
        share.setOnCheckedChangeListener((b, checked) -> { engine.setSharing(checked); SeedJob.schedule(activity, checked); activity.requestSnapshot(); });
        TextView shared = style.text(activity.getString(R.string.shared_total, gb(engine.uploaded())), 12, style.muted, false);
        style.add(content, shared, 12);
        style.add(content, style.button(activity.getString(R.string.storage_manage), false, v -> showStorage()), 18);
        style.add(content, style.button(activity.getString(R.string.library_backup), false, v -> activity.openBackup()), 10);
        style.add(content, style.button(activity.getString(R.string.advanced_settings), false, v -> showOptions()), 10);
        style.add(content, style.button(activity.getString(R.string.notification_settings), false, v ->
                activity.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName()))), 10);

        style.add(content, style.heading(activity.getString(R.string.appearance), 15), 26);
        style.add(content, style.text(activity.getString(R.string.theme), 13, style.ink, true), 12);
        String theme = AppSettings.theme(activity);
        LinearLayout themes = segmented(new String[]{activity.getString(R.string.theme_system), activity.getString(R.string.theme_light), activity.getString(R.string.theme_dark)},
                new boolean[]{AppSettings.SYSTEM.equals(theme), AppSettings.LIGHT.equals(theme), AppSettings.DARK.equals(theme)}, i -> {
                    String chosen = i == 0 ? AppSettings.SYSTEM : i == 1 ? AppSettings.LIGHT : AppSettings.DARK;
                    if (chosen.equals(AppSettings.theme(activity))) return;
                    AppSettings.setTheme(activity, chosen);
                    if (sheetDialog != null) sheetDialog.dismiss();
                    activity.recreate(); // applies the new theme right away
                });
        style.add(content, themes, 8);
        style.add(content, style.text(activity.getString(R.string.text_size), 13, style.ink, true), 16);
        int zoom = AppSettings.textZoom(activity);
        boolean[] zoomOn = new boolean[AppSettings.TEXT_ZOOMS.length];
        for (int i = 0; i < zoomOn.length; i++) zoomOn[i] = AppSettings.TEXT_ZOOMS[i] == zoom;
        style.add(content, segmented(activity.getResources().getStringArray(R.array.text_sizes), zoomOn,
                i -> { AppSettings.setTextZoom(activity, AppSettings.TEXT_ZOOMS[i]); showSettings(); }), 8);
        style.add(content, style.text(activity.getString(R.string.text_size_note), 11, style.muted, false), 6);

        style.add(content, style.heading(activity.getString(R.string.library), 15), 26);
        style.add(content, style.text(activity.getString(R.string.storage_location), 13, style.ink, true), 8);
        TextView location = style.text(snapshot.storageAvailable
                ? snapshot.storageName + " · " + activity.getString(R.string.available_size, gb(snapshot.free))
                : activity.getString(R.string.storage_offline, snapshot.storageName), 12, style.muted, false);
        style.add(content, location, 5);
        style.add(content, style.button(snapshot.moving ? activity.getString(R.string.view_move) : activity.getString(R.string.choose_storage), false, v -> showStorageLocation()), 10);
        style.add(content, style.text(activity.getString(R.string.recheck_detail), 12, style.muted, false), 18);
        TextView recheck = style.button(activity.getString(R.string.recheck), false, v -> recheckLibrary());
        boolean idle = !snapshot.running && !SeedJob.isActive() && !engine.isRunning()
                && !PackServerService.isRunning() && !ImportService.isRunning() && !engine.isRechecking()
                && !activity.storageBusy() && snapshot.storageAvailable && !snapshot.moving && snapshot.canRecheck
                && !engine.moveCleanupDeferred();
        recheck.setEnabled(idle); recheck.setAlpha(idle ? 1f : .45f);
        style.add(content, recheck, 10);
        if (!idle && snapshot.canRecheck) style.add(content, style.text(
                engine.moveCleanupDeferred() ? engine.recoveryMessage() : snapshot.moving ? activity.getString(R.string.move_wait)
                        : !snapshot.storageAvailable ? activity.getString(R.string.storage_needed, snapshot.storageName)
                        : engine.isRechecking() ? activity.getString(R.string.check_running)
                        : ImportService.isRunning() ? activity.getString(R.string.import_wait)
                        : activity.getString(R.string.pause_first), 11, style.muted, false), 6);

        style.add(content, style.heading(activity.getString(R.string.from_drive), 13), 22);
        style.add(content, style.text(activity.getString(R.string.drive_detail), 12, style.muted, false), 6);
        TextView importButton = style.button(activity.getString(R.string.import_drive), false, v -> transfers.startImportPicker());
        boolean canImport = snapshot.storageAvailable && !snapshot.moving && !snapshot.running
                && !ImportService.isRunning() && !engine.isRechecking();
        importButton.setEnabled(canImport); importButton.setAlpha(canImport ? 1f : .45f);
        style.add(content, importButton, 10);
        style.add(content, style.text(activity.getString(R.string.edition_summary), 12, style.muted, false), 14);
        style.add(content, style.button(activity.getString(R.string.edition_title), false, v -> {
            dismissSheet();
            activity.startActivity(new Intent(activity, EditionActivity.class));
        }), 10);

        style.add(content, style.heading(activity.getString(R.string.share_phone), 13), 22);
        style.add(content, style.text(activity.getString(R.string.share_phone_detail), 12, style.muted, false), 6);
        style.add(content, style.button(PackServerService.isRunning() ? activity.getString(R.string.sharing_live) : activity.getString(R.string.share_phone), false, v -> transfers.showShareSheet()), 10);
        TextView receiveButton = style.button(activity.getString(R.string.copy_phone), false, v -> transfers.showReceiveSheet());
        boolean canReceive = snapshot.storageAvailable && !snapshot.moving && !ImportService.isRunning()
                && !PackServerService.isRunning() && !engine.isRechecking();
        receiveButton.setEnabled(canReceive); receiveButton.setAlpha(canReceive ? 1f : .45f);
        style.add(content, receiveButton, 8);

        style.add(content, style.button(activity.getString(R.string.about), false, v -> activity.startActivity(new Intent(activity, AboutActivity.class))), 26);
        TextView privacy = style.text(activity.getString(R.string.privacy_note), 12, style.muted, false); style.add(content, privacy, 18);
        if (BuildConfig.DEBUG) style.add(content, style.button(activity.getString(R.string.diagnostics), false, v -> activity.showAlert(new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.latest_message)).setMessage(engine.latestMessage()).setPositiveButton(activity.getString(R.string.close), null).create())), 14);
        showSheet(activity.getString(R.string.settings), content);
    }

    private void showOptions() {
        LinearLayout content = style.column();
        content.setPadding(dp(21), dp(8), dp(21), dp(18));
        Switch dht = switchRow(content, activity.getString(R.string.dht_title),
                activity.getString(R.string.dht_detail), AppSettings.dht(activity));
        dht.setOnCheckedChangeListener((v, on) -> AppSettings.setDht(activity, on));
        choice(content, R.string.seed_hours, AppSettings.Limit.SEED_WINDOW);
        choice(content, R.string.seed_duration, AppSettings.Limit.SEED_MINUTES);
        choice(content, R.string.cache_size, AppSettings.Limit.PDF_CACHE_MIB);
        choice(content, R.string.search_count, AppSettings.Limit.LIBRARY_RESULTS);
        choice(content, R.string.archive_count, AppSettings.Limit.ARCHIVE_RESULTS);
        TextView port = style.button(portLabel(), false, v -> choosePort((TextView) v));
        style.add(content, port, 10);
        style.add(content, style.text(activity.getString(R.string.advanced_detail), 12, style.muted, false), 10);
        style.add(content, style.button(activity.getString(R.string.clear_history), false,
                v -> confirmClear(R.string.clear_history, () -> ReadingHistory.clear(activity))), 18);
        style.add(content, style.button(activity.getString(R.string.clear_positions), false,
                v -> confirmClear(R.string.clear_positions, () -> {
                    synchronized (ReadingHistory.class) {
                        activity.getSharedPreferences("pdf-positions", Activity.MODE_PRIVATE).edit().clear()
                                .putString(PortableStore.PDF_REVISION, java.util.UUID.randomUUID().toString()).apply();
                    }
                })), 8);
        showSheet(activity.getString(R.string.advanced_settings), content);
    }

    private void choice(LinearLayout content, int title, AppSettings.Limit setting) {
        String[] labels = setting == AppSettings.Limit.SEED_WINDOW
                ? activity.getResources().getStringArray(R.array.seed_windows) : new String[setting.choices.length];
        int current = setting.get(activity);
        int selected = 0;
        for (int i = 0; i < labels.length; i++) {
            if (labels[i] == null) labels[i] = activity.getString(R.string.number, setting.choices[i]);
            if (setting.choices[i] == current) selected = i;
        }
        String name = activity.getString(title);
        TextView button = style.button(activity.getString(R.string.setting_value, name, labels[selected]), false, null);
        button.setOnClickListener(v -> {
            int checked = 0;
            int value = setting.get(activity);
            for (int i = 0; i < labels.length; i++) if (setting.choices[i] == value) checked = i;
            activity.showAlert(new AlertDialog.Builder(activity).setTitle(title)
                    .setSingleChoiceItems(labels, checked, (dialog, index) -> {
                        setting.select(activity, index);
                        button.setText(activity.getString(R.string.setting_value, name, labels[index]));
                        dialog.dismiss();
                    }).setNegativeButton(android.R.string.cancel, null).create());
        });
        style.add(content, button, 10);
    }

    private String portLabel() {
        int port = AppSettings.sharingPort(activity);
        return activity.getString(R.string.setting_value, activity.getString(R.string.sharing_port),
                port == 0 ? activity.getString(R.string.automatic) : activity.getString(R.string.number, port));
    }

    private void choosePort(TextView button) {
        EditText input = new EditText(activity);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setText(activity.getString(R.string.number, AppSettings.sharingPort(activity)));
        input.selectAll();
        AlertDialog dialog = activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.sharing_port)
                .setMessage(R.string.port_hint).setView(input).setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null).create());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int port = -1;
            try { port = Integer.parseInt(input.getText().toString().trim()); } catch (NumberFormatException ignored) {}
            if (!AppSettings.validPort(port)) { input.setError(activity.getString(R.string.port_hint)); return; }
            AppSettings.setSharingPort(activity, port);
            button.setText(portLabel());
            dialog.dismiss();
        });
    }

    private void confirmClear(int title, Runnable clear) {
        activity.showAlert(new AlertDialog.Builder(activity).setTitle(title).setMessage(R.string.clear_confirm)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.clear, (dialog, which) -> {
                    clear.run();
                    activity.requestSnapshot();
                    activity.toast(activity.getString(R.string.cleared));
                }).create());
    }

    /** A row of equal-width choices, the chosen one highlighted. */
    private LinearLayout segmented(String[] labels, boolean[] on, java.util.function.IntConsumer pick) {
        LinearLayout row = style.row(); row.setPadding(dp(4), dp(4), dp(4), dp(4));
        row.setBackground(style.bg(style.soft, 12));
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView option = style.text(labels[i], 12, on[i] ? style.blue : style.muted, on[i]);
            option.setGravity(Gravity.CENTER); option.setPadding(dp(4), dp(10), dp(4), dp(10));
            style.clickable(option, on[i] ? style.card : style.soft, 9, v -> pick.accept(index));
            option.setSelected(on[i]);
            row.addView(option, new LinearLayout.LayoutParams(0, -2, 1));
        }
        return row;
    }

    void recheckLibrary() {
        if (engine.moveCleanupDeferred()) { activity.toast(engine.recoveryMessage()); return; }
        if (recheckJob != null || engine.isRechecking()) { activity.toast(activity.getString(R.string.check_running)); return; }
        if (engine.isMoving() || LibraryMoveService.isRunning()) { activity.toast(activity.getString(R.string.move_wait)); return; }
        if (!engine.storageAvailable()) { activity.toast(activity.getString(R.string.storage_needed, engine.storageName())); return; }
        if (ImportService.isRunning()) { activity.toast(activity.getString(R.string.import_wait)); return; }
        if (activity.storageBusy()) { activity.toast(activity.getString(R.string.operation_wait)); return; }
        LibraryRecheck.Job job = engine.beginRecheck();
        if (job == null) { activity.toast(activity.getString(R.string.pause_first)); return; }
        recheckJob = job;
        if (sheetDialog != null) sheetDialog.dismiss();
        activity.render(true);
        activity.toast(activity.getString(R.string.check_started));
        LibraryEngine library = engine;
        Handler handler = ui;
        WeakReference<LibrarySettings> owner = new WeakReference<>(this);
        work.job(() -> runRecheck(library, job, handler, owner));
    }

    private static void runRecheck(LibraryEngine engine, LibraryRecheck.Job job, Handler ui,
                                   WeakReference<LibrarySettings> owner) {
        int[] result = null;
        try {
            result = job.run(() -> engine.recheckLibrary(job));
        } catch (RuntimeException ex) {
            android.util.Log.w("EstudelyArk", "Library check failed", ex);
        } finally {
            int[] checked = result;
            ui.post(() -> {
                if (job.isCancelled()) return;
                LibrarySettings settings = owner.get();
                if (settings != null && !settings.activity.isDestroyed()) settings.finishRecheck(job, checked);
            });
        }
    }

    private void finishRecheck(LibraryRecheck.Job job, int[] result) {
        if (recheckJob != job) return;
        recheckJob = null;
        activity.requestSnapshot();
        if (activity.isFinishing()) return;
        if (result == null) { activity.toast(activity.getString(R.string.check_error)); return; }
        activity.showAlert(new AlertDialog.Builder(activity).setTitle(result[1] == 0 ? activity.getString(R.string.check_ok) : activity.getString(R.string.repair_needed))
                .setMessage(result[1] == 0
                        ? activity.quantity(R.plurals.checked_subjects, result[0])
                        : activity.quantity(R.plurals.damaged_subjects, result[1]))
                .setPositiveButton(activity.getString(R.string.ok), null).create());
    }

    /** A native, scrollable bottom sheet, with controls reachable at large text sizes. */
    private void showSheet(String title, View content) {
        if (sheetDialog != null) sheetDialog.dismiss();
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout sheet = style.column();
        sheet.setBackground(style.bg(style.card, 24));
        sheet.setPadding(0, dp(9), 0, dp(20));
        View handle = new View(activity); handle.setBackground(style.bg(style.line, 3));
        LinearLayout.LayoutParams grip = new LinearLayout.LayoutParams(dp(36), dp(4));
        grip.gravity = Gravity.CENTER_HORIZONTAL; grip.topMargin = dp(2); sheet.addView(handle, grip);
        LinearLayout header = style.row(); header.setPaddingRelative(dp(22), dp(7), dp(12), 0);
        header.addView(style.heading(title, 24), new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(style.iconButton("close", activity.getString(R.string.sheet_close, title), v -> dialog.dismiss()));
        sheet.addView(header);
        ScrollView scroller = new ScrollView(activity) {
            @Override protected void onMeasure(int w, int h) {
                int limit = Math.max(dp(48), (int) (getResources().getDisplayMetrics().heightPixels * .74f) - dp(76));
                if (MeasureSpec.getMode(h) != MeasureSpec.UNSPECIFIED) limit = Math.min(limit, MeasureSpec.getSize(h));
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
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
        LinearLayout words = style.column(); words.addView(style.text(title, 14, style.ink, true)); style.add(words, style.text(detail, 12, style.muted, false), 6);
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        words.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        Switch toggle = new Switch(activity); toggle.setChecked(checked); toggle.setContentDescription(title + ". " + detail); toggle.setMinWidth(dp(52)); toggle.setMinHeight(dp(48));
        toggle.setThumbTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}}, new int[]{style.blue, style.muted}));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2); p.setMarginStart(dp(15)); row.addView(toggle, p);
        row.setBackground(style.ripple(style.card, 10));
        row.setOnClickListener(v -> toggle.performClick());
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.setFocusable(false);
        content.addView(row); content.addView(style.divider()); return toggle;
    }

    void showStorage() {
        if (engine.moveCleanupDeferred()) engine.recoverInBackground();
        if (!canChangeStorage()) {
            showStorage(Collections.emptyMap(), 0, 0);
            return;
        }
        activity.runStorageJob(() -> {
            Map<String, Long> leftovers = engine.leftoverSubjects();
            long partials = PackImport.partialBytes(engine.packDir());
            long stages = engine.stageBytes();
            return () -> showStorage(leftovers, partials, stages);
        }, activity.getString(R.string.storage_error));
    }

    private void showStorage(Map<String, Long> leftovers, long partials, long stages) {
        LinearLayout content = style.column(); content.setPadding(dp(20), dp(8), dp(20), dp(18));
        content.addView(style.text(activity.getString(R.string.available_size, gb(snapshot.free)) + " · " + snapshot.storageName, 14, style.muted, false));
        if (engine.moveCleanupDeferred()) style.add(content, style.text(engine.recoveryMessage(), 14, style.ink, false), 12);
        style.add(content, style.button(snapshot.moving ? activity.getString(R.string.view_move) : activity.getString(R.string.choose_storage), false, v -> showStorageLocation()), 12);
        List<ModuleCatalog.Module> present = new ArrayList<>();
        boolean idle = canChangeStorage();
        // Keep the state used to label these buttons even if a background refresh updates snapshot.
        LibrarySnapshot shown = snapshot;
        if (idle && partials > 0) {
            style.add(content, style.text(activity.getString(R.string.nearby_partial, gb(partials)), 13, style.ink, false), 16);
            style.add(content, style.button(activity.getString(R.string.nearby_discard), false, v ->
                    activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.nearby_discard)
                            .setMessage(R.string.nearby_discard_detail).setNegativeButton(R.string.cancel, null)
                            .setPositiveButton(R.string.remove, (dialog, which) -> {
                                dismissSheet();
                                activity.runStorageJob(() -> {
                                    if (!engine.discardPhonePartials(shown, partials))
                                        return () -> activity.toast(activity.getString(R.string.removal_changed));
                                    return this::showStorage;
                                }, activity.getString(R.string.storage_error));
                            }).create())), 8);
        }
        if (idle && stages > 0) {
            style.add(content, style.text(activity.getString(R.string.stage_size, gb(stages)), 13, style.ink, false), 16);
            style.add(content, style.button(activity.getString(R.string.stage_discard), false, v ->
                    activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.stage_discard)
                            .setMessage(R.string.stage_detail).setNegativeButton(R.string.cancel, null)
                            .setPositiveButton(R.string.remove, (dialog, which) -> {
                                dismissSheet();
                                activity.runStorageJob(() -> {
                                    if (!engine.discardStages(shown, stages))
                                        return () -> activity.toast(activity.getString(R.string.removal_changed));
                                    return this::showStorage;
                                }, activity.getString(R.string.storage_error));
                            }).create())), 8);
        }
        Set<String> visible = new HashSet<>(shown.selected);
        visible.addAll(leftovers.keySet());
        for (ModuleCatalog.Module m : engine.catalog.selection(visible)) {
            // Removing the pending subject cancels the upgrade and retains the existing saved books.
            if (m.isBook() && snapshot.selected.contains(m.folder)) continue;
            boolean upgrade = snapshot.upgrading(m);
            long bytes = leftovers.getOrDefault(m.id, snapshot.bytes(m));
            present.add(m);
            int sizeLabel = upgrade ? R.string.size_upgrade
                    : snapshot.states.get(m.id) == LibraryEngine.State.READY ? R.string.size_verified : R.string.size_partial;
            LinearLayout row = style.simpleRow(style.iconName(m), style.shortTitle(m), activity.getString(sizeLabel, gb(bytes)));
            row.setPadding(0, dp(14), 0, dp(14));
            TextView remove = style.text(activity.getString(upgrade ? R.string.cancel : R.string.remove), 12, style.blue, true);
            remove.setPaddingRelative(dp(8), dp(14), 0, dp(14));
            remove.setEnabled(idle); remove.setAlpha(idle ? 1f : .4f);
            remove.setContentDescription(activity.getString(upgrade ? R.string.cancel_upgrade : R.string.remove_subject, m.title(activity)));
            style.clickable(remove, style.card, 10, v -> confirmRemovals(shown, Collections.singletonList(m)));
            row.addView(remove); content.addView(row); content.addView(style.divider());
        }
        if (present.isEmpty()) style.add(content, style.text(activity.getString(R.string.remove_empty), 14, style.muted, false), 22);
        if (idle && present.size() > 1) style.add(content, style.button(activity.getString(R.string.remove_several),
                false, v -> chooseRemovals(shown, present)), 12);
        style.add(content, style.text(activity.getString(R.string.remove_hint), 12, style.muted, false), 18);
        showSheet(activity.getString(R.string.storage), content);
    }

    private boolean canChangeStorage() {
        return !snapshot.running && !SeedJob.isActive() && !engine.isRunning() && !ImportService.isRunning() && !activity.storageBusy() && !engine.isRechecking()
                && !engine.isMoving() && !LibraryMoveService.isRunning() && !PackServerService.isRunning()
                && snapshot.storageAvailable && !snapshot.moving && !engine.moveCleanupDeferred();
    }

    private void showStorageLocation() {
        if (engine.moveNeedsRecovery() || engine.isRecovering() || engine.moveCleanupDeferred()) {
            engine.recoverInBackground();
            activity.toast(engine.isRecovering() ? activity.getString(R.string.finishing_detail) : engine.recoveryMessage());
            activity.requestSnapshot();
            return;
        }
        if (engine.isMoving() || LibraryMoveService.isRunning()) { showMoveProgress(); return; }
        if (activity.storageBusy()) return;
        activity.runStorageJob(() -> {
            List<LibraryStorage.Location> locations = LibraryStorage.locations(activity);
            java.io.File active = engine.storageRoot();
            if (locations.stream().noneMatch(location -> location.root.equals(active)))
                locations.add(LibraryStorage.current(activity, active));
            long[] free = new long[locations.size()];
            for (int i = 0; i < free.length; i++) {
                LibraryStorage.Location location = locations.get(i);
                if (location.available) free[i] = location.root.getUsableSpace();
            }
            return () -> showLocations(locations, free);
        }, activity.getString(R.string.location_error));
    }

    private void showLocations(List<LibraryStorage.Location> locations, long[] free) {
        LinearLayout content = style.column(); content.setPadding(dp(20), dp(8), dp(20), dp(18));
        style.add(content, style.text(activity.getString(R.string.location_detail), 13, style.muted, false), 5);
        boolean idle = canChangeStorage(), sdFound = false;
        for (int i = 0; i < locations.size(); i++) {
            LibraryStorage.Location location = locations.get(i);
            if (location.removable && location.available) sdFound = true;
            addLocationRow(content, location, free[i], idle);
        }
        if (!sdFound) style.add(content, style.text(activity.getString(R.string.sd_missing), 12, style.muted, false), 18);
        style.add(content, style.text(activity.getString(R.string.sd_hint), 11, style.muted, false), 18);
        showSheet(activity.getString(R.string.storage_location), content);
    }

    private void addLocationRow(LinearLayout content, LibraryStorage.Location location, long free, boolean idle) {
        boolean active = location.root.getAbsolutePath().equals(engine.storageRoot().getAbsolutePath());
        String detail = !location.available ? activity.getString(R.string.reinsert_card)
                : activity.getString(R.string.available_size, gb(free)) + (active ? " · " + activity.getString(R.string.in_use) : "");
        LinearLayout row = style.simpleRow("download", location.name, detail);
        row.setPadding(0, dp(15), 0, dp(15));
        if (!active) {
            TextView move = style.text(activity.getString(R.string.move_here), 12, style.blue, true);
            move.setPaddingRelative(dp(8), dp(14), 0, dp(14));
            move.setEnabled(idle && location.available); move.setAlpha(move.isEnabled() ? 1f : .4f);
            move.setContentDescription(activity.getString(R.string.move_to, location.name));
            style.clickable(move, style.card, 10, v -> confirmMove(location));
            row.addView(move);
        }
        content.addView(row); content.addView(style.divider());
    }

    private void confirmMove(LibraryStorage.Location target) {
        if (!canChangeStorage()) { activity.toast(activity.getString(R.string.pause_storage)); return; }
        activity.showAlert(new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.move_question, target.name))
                .setMessage(activity.getString(R.string.move_detail))
                .setNegativeButton(activity.getString(R.string.not_now), null).setPositiveButton(activity.getString(R.string.move), (dialog, which) -> {
                    try {
                        activity.requestNotifications();
                        LibraryMoveService.start(activity, target.root);
                        showMoveProgress();
                    } catch (RuntimeException e) {
                        activity.toast(activity.getString(R.string.move_start_error, e.getMessage()));
                    }
                }).create());
    }

    private void showMoveProgress() {
        if (sheetDialog != null) sheetDialog.dismiss();
        if (moveDialog != null) moveDialog.dismiss();
        LinearLayout content = style.column(); content.setPadding(dp(24), dp(12), dp(24), dp(8));
        TextView status = style.text(activity.getString(R.string.move_starting), 14, style.ink, true); content.addView(status);
        TextView amount = style.text(activity.getString(R.string.stay_connected), 12, style.muted, false); style.add(content, amount, 8);
        ProgressBar progress = style.progressBar(activity.getString(R.string.move_progress)); style.add(content, progress, 18);
        long started = System.currentTimeMillis();
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.move_title))
                .setView(content).setNegativeButton(activity.getString(R.string.cancel), null).create();
        dialog.setCancelable(false);
        moveDialog = dialog;
        dialog.setOnDismissListener(d -> { if (moveDialog == dialog) moveDialog = null; });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            LibraryMoveService.requestCancel();
            status.setText(activity.getString(R.string.cancelling));
            v.setEnabled(false);
        });
        Runnable update = new Runnable() {
            @Override public void run() {
                if (activity.isDestroyed() || moveDialog != dialog) return;
                String phase = LibraryMoveService.phase();
                long done = LibraryMoveService.done(), total = LibraryMoveService.total();
                int percent = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
                status.setText(phase == null || phase.isEmpty() ? activity.getString(R.string.preparing) : phase);
                amount.setText(total > 0 ? activity.getString(R.string.size_of, gb(done), gb(total)) + " · " + percent + "%"
                        : activity.getString(R.string.stay_connected));
                progress.setProgress(percent);
                if (!LibraryMoveService.isRunning() && !engine.isMoving() && System.currentTimeMillis() - started > 3000) {
                    dialog.dismiss();
                    String result = LibraryMoveService.result();
                    activity.toast(result == null || result.isEmpty() ? activity.getString(R.string.move_not_started) : result);
                    activity.requestSnapshot();
                    return;
                }
                ui.postDelayed(this, 500);
            }
        };
        ui.postDelayed(update, 300);
    }

    private void chooseRemovals(LibrarySnapshot shown, List<ModuleCatalog.Module> present) {
        String[] titles = new String[present.size()];
        for (int i = 0; i < titles.length; i++) titles[i] = removalTitle(shown, present.get(i));
        List<ModuleCatalog.Module> chosen = new ArrayList<>();
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(R.string.remove_several)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, which) -> confirmRemovals(shown, chosen))
                .setMultiChoiceItems(titles, null, (d, which, checked) -> {
                    if (checked) chosen.add(present.get(which)); else chosen.remove(present.get(which));
                    ((AlertDialog) d).getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!chosen.isEmpty());
                }).create();
        activity.showAlert(dialog).getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    }

    private String removalTitle(LibrarySnapshot shown, ModuleCatalog.Module m) {
        return shown.upgrading(m)
                ? activity.getString(R.string.cancel_upgrade, m.title(activity)) : m.title(activity);
    }

    private void confirmRemovals(LibrarySnapshot shown, List<ModuleCatalog.Module> chosen) {
        StringBuilder names = new StringBuilder();
        for (ModuleCatalog.Module m : chosen) names.append("• ").append(removalTitle(shown, m)).append('\n');
        boolean cancelUpgrade = chosen.size() == 1 && shown.upgrading(chosen.get(0));
        activity.showAlert(new AlertDialog.Builder(activity)
                .setTitle(cancelUpgrade ? R.string.cancel_download : R.string.remove_confirm)
                .setMessage(names.toString().trim()).setNegativeButton(cancelUpgrade ? R.string.not_now : R.string.keep, null)
                .setPositiveButton(cancelUpgrade ? R.string.cancel_download : R.string.remove,
                        (dialog, which) -> remove(shown, chosen)).create());
    }

    private void remove(LibrarySnapshot shown, List<ModuleCatalog.Module> chosen) {
        if (!canChangeStorage()) { activity.toast(activity.getString(R.string.pause_storage)); return; }
        activity.runStorageJob(() -> {
            List<String> removed = engine.removeModules(shown, chosen);
            return () -> {
                if (removed == null) {
                    dismissSheet();
                    activity.toast(activity.getString(R.string.removal_changed));
                    return;
                }
                for (String id : removed) activity.forgetDraft(id);
                DownloadService.restorePending(activity);
                dismissSheet();
                activity.toast(removed.size() != chosen.size()
                        ? activity.getString(R.string.remove_some_failed, removed.size(), activity.quantity(R.plurals.download_items, chosen.size()))
                        : activity.quantity(R.plurals.remove_summary, removed.size()));
            };
        }, activity.getString(R.string.remove_error));
    }
}
