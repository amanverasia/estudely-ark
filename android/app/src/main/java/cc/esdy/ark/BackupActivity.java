package cc.esdy.ark;

import cc.esdy.ark.ui.ArkUi;
import cc.esdy.ark.ui.BackCompat;

import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Set;

/** Local, user-initiated document transfers. The picker grant is never persisted. */
public final class BackupActivity extends ArkActivity {
    private static final int EXPORT = 1, IMPORT = 2, MERGE = 3, REPLACE = 4, PREPARE = 5, PARTS = 6;
    private ArkUi ui;
    private ScrollView scroll;
    private LinearLayout body;
    private Session session;
    private AlertDialog dialog;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        session = (Session) getLastNonConfigurationInstance();
        if (session == null) session = new Session();
        session.screen = this;
        ui = new ArkUi(this);
        ui.applyWindow(this);
        setTitle(R.string.portable_title);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        ArkUi.edgeToEdge(root);
        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(3), ui.dp(22), ui.dp(3));
        toolbar.addView(ui.iconButton("back", getString(R.string.back), v -> back()));
        toolbar.addView(ui.heading(getString(R.string.portable_title), 17), new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(toolbar);
        root.addView(ui.divider());
        scroll = new ScrollView(this);
        body = ui.column();
        body.setPadding(ui.dp(22), ui.dp(16), ui.dp(22), ui.dp(28));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        BackCompat.register(this, this::back);
        render();
    }

    @Override public Object onRetainNonConfigurationInstance() { return session; }

    @Override protected void onDestroy() {
        if (session.screen == this) session.screen = null;
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }

    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() { back(); }

    private void back() {
        if (session.busy == MERGE || session.busy == REPLACE) return;
        if (session.preview == null) finish();
        else {
            session.preview = null;
            render();
        }
    }

    private void render() {
        if (isFinishing() || isDestroyed()) return;
        if (session.restored) {
            setResult(RESULT_OK);
            Toast.makeText(this, R.string.portable_restored, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        body.removeAllViews();
        scroll.scrollTo(0, 0);
        if (session.message != 0) {
            TextView status = ui.text(getString(session.message), 15, ui.ink, true);
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            body.addView(status);
            body.addView(ui.space(16));
        }
        if (session.busy != 0) return;
        if (session.preview != null) {
            preview(session.preview);
            return;
        }
        body.addView(ui.text(getString(R.string.portable_includes), 15, ui.ink, false));
        detail(R.string.portable_excludes);
        ui.add(body, ui.heading(getString(R.string.portable_export), 16), 24);
        detail(R.string.portable_private);
        if (session.parts != null) {
            detail(R.string.portable_parts_hint);
            button(R.string.portable_save_parts, true, () -> pick(PARTS));
        } else button(R.string.portable_save, true, () -> session.start(PREPARE, null));
        ui.add(body, ui.heading(getString(R.string.portable_import), 16), 24);
        detail(R.string.portable_import_hint);
        button(R.string.portable_choose, false, () -> pick(IMPORT));
        if (session.pickPrepared) {
            session.pickPrepared = false;
            pick(EXPORT);
        }
    }

    private void preview(PortableStore.Preview plan) {
        body.addView(ui.heading(getString(R.string.portable_review), 18));
        summary(R.string.portable_file, plan.incoming);
        if (plan.local == null) detail(R.string.portable_damaged_here);
        else summary(R.string.portable_here, plan.local);
        if (plan.missing.isEmpty()) detail(R.string.portable_available);
        else {
            String label = getString(R.string.portable_missing, plan.missing.size());
            ui.add(body, ui.heading(label, 15), 18);
            for (int i = 0; i < Math.min(3, plan.missing.size()); i++)
                ui.add(body, ui.text(plan.missing.get(i), 14, ui.ink, false), 5);
            if (plan.missing.size() > 3) button(R.string.portable_list_missing, false, () ->
                    dialog = new AlertDialog.Builder(this).setTitle(label)
                            .setItems(plan.missing.toArray(new String[0]), null)
                            .setPositiveButton(R.string.close, null).show());
            detail(R.string.portable_keep_missing);
        }
        if (plan.incoming.attachments() > 0) detail(R.string.portable_attachments);
        ui.add(body, ui.divider(), 20);
        if (plan.merged != null) {
            summary(R.string.portable_after_merge, plan.merged);
            detail(R.string.portable_merge_hint);
            button(R.string.portable_merge, true, () -> session.start(MERGE, null));
        } else if (plan.local != null) {
            detail(R.string.portable_over_limit);
            button(R.string.portable_save, false, () -> session.start(PREPARE, null));
        }
        ui.add(body, ui.heading(getString(R.string.portable_replace), 16), 24);
        detail(R.string.portable_replace_hint);
        button(R.string.portable_replace_button, false, () ->
                dialog = new AlertDialog.Builder(this).setTitle(R.string.portable_confirm)
                        .setMessage(R.string.portable_replace_hint).setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.portable_replace_button, (d, w) -> session.start(REPLACE, null)).show());
        button(R.string.cancel, false, this::back);
    }

    private void summary(int title, PortableData data) {
        int hits = 0;
        for (Set<String> group : data.highlights.values()) hits += group.size();
        int cards = data.study.size() - (data.study.containsKey(StudyDeck.GOAL) ? 1 : 0);
        LinearLayout card = ui.column();
        card.setBackground(ui.bg(ui.card, 14, ui.line));
        card.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14));
        card.addView(ui.heading(getString(title), 15));
        ui.add(card, ui.text(getString(R.string.portable_counts, data.marks.size(), data.notes.size(),
                data.lists.size(), hits, data.history.size(), data.pages.size(), cards, data.settings.size()),
                14, ui.ink, false), 8);
        ui.add(body, card, 12);
    }

    private void detail(int text) { ui.add(body, ui.text(getString(text), 14, ui.muted, false), 10); }

    private void button(int label, boolean primary, Runnable action) {
        ui.add(body, ui.button(getString(label), primary, v -> action.run()), 12);
    }

    private void pick(int operation) {
        boolean save = operation == EXPORT || operation == PARTS;
        Intent picker = new Intent(save ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                .setType(operation == PARTS ? "application/zip" : save ? "application/octet-stream" : "*/*");
        if (save) picker.putExtra(Intent.EXTRA_TITLE, operation == PARTS
                ? "Estudely-Ark-parts.zip" : "Estudely-Ark.arkbackup");
        try { startActivityForResult(picker, operation); }
        catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
            session.file = null;
            session.message = R.string.portable_picker_error;
            render();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != EXPORT && request != PARTS && request != IMPORT) return;
        if (result != RESULT_OK) {
            session.file = null;
            return;
        }
        Uri uri = data == null ? null : data.getData();
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            session.file = null;
            session.message = R.string.portable_picker_error;
            render();
        } else session.start(request, uri);
    }

    /** Only the worker owns the stream. Retain progress and the preview across rotation without
     * putting personal data in saved instance state or repeating a write. */
    private static final class Session {
        BackupActivity screen;
        int busy, message;
        boolean restored;
        PortableStore.Preview preview;
        byte[] file;
        PortableData parts;
        boolean pickPrepared;

        void start(int operation, Uri uri) {
            if (busy != 0) return;
            Context app = screen.getApplicationContext();
            PortableStore.Preview plan = preview;
            byte[] prepared = file;
            PortableData split = parts;
            preview = null;
            parts = null;
            file = null;
            busy = operation;
            boolean saving = operation == PREPARE || operation == EXPORT || operation == PARTS;
            message = saving ? R.string.portable_saving
                    : operation == IMPORT ? R.string.portable_reading : R.string.portable_restoring;
            screen.render();
            new Thread(() -> {
                try {
                    if (operation == PREPARE) {
                        // Check before ACTION_CREATE_DOCUMENT so a full library leaves no empty file.
                        completeExport(PortableStore.exportData(app), null);
                    } else if (operation == EXPORT || operation == PARTS) {
                        // Process death in the picker loses the retained snapshot. Never substitute
                        // a different library for the one the user chose to save.
                        if (operation == EXPORT ? prepared == null : split == null) throw new PortableStore.Changed();
                        try (OutputStream out = app.getContentResolver().openOutputStream(uri, "wt")) {
                            if (out == null) throw new IOException();
                            if (operation == PARTS) PortableParts.write(split, out);
                            else out.write(prepared);
                        }
                        complete(operation == PARTS ? R.string.portable_parts_saved : R.string.portable_saved, null, false);
                    } else if (operation == IMPORT) {
                        PortableStore.Preview review;
                        try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                            if (in == null) throw new IOException();
                            review = new PortableStore.Preview(app, in);
                        }
                        complete(0, review, false);
                    } else {
                        plan.restore(operation == REPLACE);
                        BookmarkCapacity.invalidate(app);
                        complete(0, null, true);
                    }
                } catch (PortableFile.TooLarge full) {
                    if (operation == PREPARE) completeExport(null, full.snapshot);
                    else complete(R.string.portable_save_error, null, false);
                } catch (PortableStore.Changed changed) {
                    complete(R.string.portable_changed, null, false);
                } catch (PortableStore.RollbackFailed failed) {
                    complete(R.string.portable_rollback_error, null, false);
                } catch (IOException | RuntimeException failure) {
                    complete(operation == PREPARE ? R.string.portable_prepare_error : saving ? R.string.portable_save_error
                            : operation == IMPORT ? R.string.portable_invalid : R.string.portable_restore_error, null, false);
                }
            }, "ark-personal-data").start();
        }

        private void completeExport(byte[] prepared, PortableData split) {
            new Handler(Looper.getMainLooper()).post(() -> {
                busy = 0;
                file = prepared;
                parts = split;
                pickPrepared = prepared != null;
                message = split == null ? 0 : R.string.portable_parts_needed;
                if (screen != null) screen.render();
            });
        }

        private void complete(int status, PortableStore.Preview review, boolean success) {
            new Handler(Looper.getMainLooper()).post(() -> {
                busy = 0;
                message = status;
                preview = review;
                restored = success;
                if (screen != null) screen.render();
            });
        }
    }
}
