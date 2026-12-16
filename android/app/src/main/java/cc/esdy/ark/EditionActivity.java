package cc.esdy.ark;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cc.esdy.ark.ui.ArkUi;
import cc.esdy.ark.ui.BackCompat;

/** A foreground, offline transfer into this app's edition. The picker grants temporary read access only. */
public final class EditionActivity extends ArkActivity {
    private static final int PICK = 1;
    private static volatile boolean running;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Set<String> chosen = new LinkedHashSet<>();
    private final Choices choices = new Choices();
    private List<BookCatalog.Item> items = Collections.emptyList();
    private ArkUi ui;
    private ListView list;
    private LinearLayout header;
    private ScrollView waiting;
    private TextView review, toggle, message, cancel;
    private ProgressBar progress;
    private AlertDialog dialog;
    private Uri folder;
    private EditionPlan plan;
    private boolean busy;
    private volatile boolean stop;

    /** Included in the existing import guards. Reservation is acquired under the same engine monitor. */
    static boolean isRunning() { return running; }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ArkUi(this);
        ui.applyWindow(this);
        setTitle(R.string.edition_title);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        ArkUi.edgeToEdge(root);
        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(4), ui.dp(16), ui.dp(4));
        toolbar.addView(ui.iconButton("back", getString(R.string.back), v -> back()));
        TextView title = ui.heading(getString(R.string.edition_title), 17);
        title.setPaddingRelative(ui.dp(10), 0, 0, 0);
        toolbar.addView(title);
        root.addView(toolbar);
        list = new ListView(this);
        list.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(18));
        list.setDivider(null);
        list.setItemsCanFocus(true);
        header = ui.column();
        list.addHeaderView(header, null, false);
        list.setAdapter(choices);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        review = ui.button("", true, v -> review());
        LinearLayout.LayoutParams footer = new LinearLayout.LayoutParams(-1, -2);
        footer.setMargins(ui.dp(16), ui.dp(6), ui.dp(16), ui.dp(12));
        root.addView(review, footer);
        waiting = new ScrollView(this);
        LinearLayout status = ui.column();
        status.setPadding(ui.dp(22), ui.dp(20), ui.dp(22), ui.dp(16));
        waiting.addView(status);
        message = ui.text("", 15, ui.ink, true);
        message.setMaxLines(4);
        status.addView(message);
        progress = ui.progressBar(getString(R.string.edition_title));
        ui.add(status, progress, 14);
        ui.add(status, ui.text(getString(R.string.edition_resume), 14, ui.muted, false), 14);
        cancel = ui.button(getString(R.string.cancel), false, v -> requestStop());
        ui.add(status, cancel, 16);
        waiting.setVisibility(View.GONE);
        root.addView(waiting, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        BackCompat.register(this, this::back);
        startPage(null);
        if (state != null && state.containsKey("folder")) {
            ArrayList<String> ids = state.getStringArrayList("ids");
            if (ids != null) chosen.addAll(ids);
            compare(Uri.parse(state.getString("folder")));
        } else if (state == null && getIntent().getData() != null) {
            // The drive picker lends its read grant, not a verification result or a selection.
            compare(getIntent().getData());
        }
    }

    private void startPage(String result) {
        items = Collections.emptyList();
        chosen.clear();
        plan = null;
        folder = null;
        header.removeAllViews();
        if (result != null) ui.add(header, ui.heading(result, 17), 18);
        ui.add(header, ui.text(getString(R.string.edition_intro), 15, ui.ink, false), 18);
        ui.add(header, ui.text(getString(R.string.edition_pick_help), 14, ui.muted, false), 12);
        ui.add(header, ui.button(getString(R.string.edition_pick), true, v -> pick()), 18);
        ui.add(header, ui.button(getString(R.string.edition_names), false, v -> showHints()), 10);
        ui.add(header, ui.text(getString(R.string.edition_resume), 14, ui.muted, false), 24);
        ui.add(header, ui.button(getString(R.string.edition_discard), false, v -> discard()), 10);
        choices.notifyDataSetChanged();
        list.setSelection(0);
        review.setVisibility(View.GONE);
    }

    private void pick() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(Intent.EXTRA_LOCAL_ONLY, true), PICK);
        } catch (ActivityNotFoundException e) { alert(getString(R.string.edition_local)); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK && result == RESULT_OK && data != null) compare(data.getData());
    }

    private void compare(Uri tree) {
        if (tree == null || !"content".equals(tree.getScheme()) || !DocumentsContract.isTreeUri(tree)
                || !SafPackSource.isLocal(tree)) {
            alert(getString(R.string.edition_local));
            return;
        }
        folder = tree;
        run(R.string.edition_comparing, engine -> {
            SafPackSource source = new SafPackSource(getApplicationContext(), tree);
            EditionPlan comparison = EditionPlan.CURRENT.compare(source, getAssets()::open, engine.torrentIndex(),
                    () -> stop);
            Set<String> saved = engine.verified();
            List<BookCatalog.Item> matches = new ArrayList<>();
            for (BookCatalog.Item item : BookCatalog.build(engine.torrentIndex()).items) {
                if (!saved.contains(item.subject) && !saved.contains(item.id)
                        && comparison.available(engine.catalog.find(item.id))) matches.add(item);
            }
            String name = SafPackSource.displayName(this, tree);
            String target = engine.packDir().getName();
            return () -> showComparison(comparison, matches, name, target);
        });
    }

    private void showComparison(EditionPlan comparison, List<BookCatalog.Item> matches, String name, String target) {
        plan = comparison;
        items = matches;
        Set<String> available = new LinkedHashSet<>();
        for (BookCatalog.Item item : matches) available.add(item.id);
        chosen.retainAll(available);
        header.removeAllViews();
        ui.add(header, ui.heading(getString(R.string.edition_pair, name, plan.sourceId.substring(0, 12),
                target, plan.pin.manifest.substring(0, 12)), 15), 16);
        ui.add(header, ui.text(getString(R.string.edition_scope), 14, ui.muted, false), 10);
        for (EditionPlan.Kind kind : EditionPlan.Kind.values()) {
            ui.add(header, ui.text(getString(R.string.edition_amount, label(kind), bytes(plan.bytes(kind))),
                    14, ui.ink, false), 5);
        }
        ui.add(header, ui.button(getString(R.string.edition_details), false, v -> details()), 12);
        ui.add(header, ui.heading(getString(matches.isEmpty() ? R.string.edition_empty : R.string.edition_choices), 16), 20);
        if (!matches.isEmpty()) {
            toggle = ui.button("", false, v -> {
                if (chosen.size() == items.size()) chosen.clear();
                else chosen.addAll(available);
                choices.notifyDataSetChanged();
                updateReview();
            });
            ui.add(header, toggle, 10);
        }
        choices.notifyDataSetChanged();
        list.setSelection(0);
        updateReview();
    }

    private String label(EditionPlan.Kind kind) {
        switch (kind) {
            case SAME: return getString(R.string.edition_same);
            case RENAMED: return getString(R.string.edition_renamed);
            case REPLACED: return getString(R.string.edition_replaced);
            case RETIRED: return getString(R.string.edition_retired);
            default: return getString(R.string.edition_missing);
        }
    }

    private String bytes(long n) {
        return getString(R.string.edition_bytes, NumberFormat.getIntegerInstance().format(n));
    }

    private void details() {
        dialog = new AlertDialog.Builder(this).setTitle(R.string.edition_details)
                .setAdapter(new BaseAdapter() {
                    @Override public int getCount() { return plan.changes.size(); }
                    @Override public EditionPlan.Change getItem(int i) { return plan.changes.get(i); }
                    @Override public long getItemId(int i) { return i; }
                    @Override public View getView(int i, View recycled, ViewGroup parent) {
                        TextView row = recycled == null ? ui.text("", 14, ui.ink, false) : (TextView) recycled;
                        row.setPadding(ui.dp(22), ui.dp(10), ui.dp(22), ui.dp(10));
                        EditionPlan.Change c = getItem(i);
                        String path = c.kind == EditionPlan.Kind.RENAMED
                                ? getString(R.string.edition_arrow, c.copyFrom, c.entry.path) : c.entry.path;
                        row.setText(getString(R.string.edition_amount, label(c.kind), bytes(c.entry.bytes)) + "\n" + path);
                        return row;
                    }
                }, null).setPositiveButton(android.R.string.ok, null).show();
    }

    private String title(BookCatalog.Item item) { return item.isMap() ? getString(R.string.india) : item.title; }

    private final class Choices extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public BookCatalog.Item getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View recycled, ViewGroup parent) {
            CheckBox box = recycled == null ? new CheckBox(EditionActivity.this) : (CheckBox) recycled;
            BookCatalog.Item item = getItem(i);
            box.setMinHeight(ui.dp(60));
            box.setPaddingRelative(ui.dp(12), ui.dp(8), ui.dp(4), ui.dp(8));
            box.setTextColor(ui.ink);
            box.setButtonTintList(ColorStateList.valueOf(ui.blue));
            String text = getString(R.string.edition_amount, title(item), ArkUi.gb(item.bytes));
            EditionPlan.Change change = plan.change(item.id);
            if (change != null && change.kind == EditionPlan.Kind.RENAMED)
                text += "\n" + getString(R.string.edition_arrow, change.copyFrom, item.id);
            box.setText(text);
            box.setOnCheckedChangeListener(null);
            box.setChecked(chosen.contains(item.id));
            box.setOnCheckedChangeListener((v, on) -> {
                if (on) chosen.add(item.id); else chosen.remove(item.id);
                updateReview();
            });
            return box;
        }
    }

    private void updateReview() {
        review.setVisibility(busy || items.isEmpty() ? View.GONE : View.VISIBLE);
        if (items.isEmpty()) return;
        toggle.setText(chosen.size() == items.size() ? R.string.edition_clear : R.string.edition_all);
        long size = 0;
        for (BookCatalog.Item item : items) if (chosen.contains(item.id)) size += item.bytes;
        review.setText(getString(R.string.edition_review, chosen.size(), ArkUi.gb(size)));
        review.setEnabled(!chosen.isEmpty());
        review.setAlpha(chosen.isEmpty() ? .5f : 1f);
    }

    private void review() {
        Set<String> ids = new LinkedHashSet<>(chosen);
        run(R.string.edition_preparing, engine -> {
            EditionStager stage = new EditionStager(plan, engine.packDir(), plan.paths(engine.catalog, ids));
            long free = engine.storageRoot().getUsableSpace();
            return () -> {
                boolean fits = free >= stage.peakExtra;
                StringBuilder text = new StringBuilder(getString(R.string.edition_estimate,
                        bytes(stage.copyBytes), bytes(stage.localBytes), bytes(stage.stagedBytes),
                        bytes(stage.peakExtra), bytes(LibraryMover.MARGIN_BYTES), bytes(free)));
                text.append("\n\n").append(getString(fits ? R.string.edition_confirm : R.string.edition_low));
                for (BookCatalog.Item item : items) if (ids.contains(item.id))
                    text.append("\n\n").append(title(item)).append("\n").append(item.id);
                AlertDialog.Builder builder = new AlertDialog.Builder(this)
                        .setTitle(fits ? R.string.edition_title : R.string.space_error)
                        .setMessage(text).setNegativeButton(R.string.cancel, null);
                if (fits) builder.setPositiveButton(R.string.edition_copy, (d, w) -> install(stage, ids));
                dialog = builder.show();
            };
        });
    }

    private void install(EditionStager stage, Set<String> ids) {
        run(R.string.edition_copying, engine -> {
            if (!stage.pack.equals(engine.packDir())) throw new Busy();
            boolean removable = LibraryStorage.current(this, engine.storageRoot()).removable;
            stage.install(new SafPackSource(getApplicationContext(), folder), engine.storageRoot().getUsableSpace(),
                    removable, new TransferProgress(), engine::prepareImport, () -> {
                        if (!engine.storageAvailable() || !stage.pack.equals(engine.packDir())) throw new Busy();
                        engine.commitEdition(ids);
                    });
            boolean saved = saveHints(plan.readerHints(stage.paths));
            return () -> {
                setResult(RESULT_OK);
                startPage(getString(R.string.edition_done, ids.size()));
                if (!saved) alert(getString(R.string.edition_hint_error));
            };
        });
    }

    private final class TransferProgress implements EditionStager.Progress {
        private long last;
        private EditionStager.Phase previous;
        @Override public void update(EditionStager.Phase phase, String path, long done, long total)
                throws InterruptedException {
            if (stop) throw new InterruptedException();
            long now = SystemClock.elapsedRealtime();
            if (phase == previous && now - last < 250) return;
            previous = phase;
            last = now;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                boolean finishing = phase == EditionStager.Phase.COMMIT;
                cancel.setEnabled(!finishing && !stop);
                int what = finishing ? R.string.edition_finishing
                        : phase == EditionStager.Phase.COPY ? R.string.edition_copying : R.string.edition_verifying;
                message.setText(getString(what) + "\n" + path.substring(path.lastIndexOf('/') + 1));
                progress.setIndeterminate(total == 0);
                if (total > 0) progress.setProgress((int) (done * 100.0 / total));
            });
        }
    }

    private SharedPreferences hints() { return getSharedPreferences("edition-hints", MODE_PRIVATE); }

    private boolean saveHints(Set<String> rows) {
        if (rows.isEmpty()) return true;
        String key = EditionPlan.CURRENT.manifest;
        Set<String> all = new LinkedHashSet<>(hints().getStringSet(key, Collections.emptySet()));
        all.addAll(rows);
        return hints().edit().putStringSet(key, all).commit();
    }

    private void showHints() {
        String key = EditionPlan.CURRENT.manifest;
        StringBuilder text = new StringBuilder(getString(R.string.edition_hint_detail));
        for (String row : hints().getStringSet(key, Collections.emptySet())) {
            String[] fields = row.split("\t", -1);
            if (fields.length == 6 && fields[1].equals(key))
                text.append("\n\n").append(getString(R.string.edition_arrow, fields[2], fields[3]));
        }
        dialog = new AlertDialog.Builder(this).setTitle(R.string.edition_names).setMessage(text)
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void discard() {
        dialog = new AlertDialog.Builder(this).setTitle(R.string.edition_discard)
                .setMessage(R.string.edition_discard_help).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.edition_discard, (d, w) -> run(R.string.edition_preparing, engine -> {
                    EditionStager.discard(engine.packDir(), EditionPlan.CURRENT);
                    return () -> startPage(getString(R.string.edition_discarded));
                })).show();
    }

    private void alert(String text) {
        dialog = new AlertDialog.Builder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show();
    }

    private interface Task { Runnable work(LibraryEngine engine) throws Exception; }
    private static final class Busy extends java.io.IOException {}

    private void run(int status, Task task) {
        if (busy) return;
        busy = true;
        stop = false;
        list.setVisibility(View.GONE);
        review.setVisibility(View.GONE);
        waiting.setVisibility(View.VISIBLE);
        waiting.setKeepScreenOn(true);
        message.setText(status);
        progress.setIndeterminate(true);
        cancel.setEnabled(true);
        worker.execute(() -> {
            Runnable result;
            try {
                LibraryEngine engine = LibraryEngine.get(getApplicationContext());
                synchronized (engine) {
                    if (running || !engine.importAllowed()) throw new Busy();
                    running = true;
                }
                try {
                    if (stop) throw new InterruptedException();
                    result = task.work(engine);
                } finally {
                    running = false;
                }
            } catch (Exception e) {
                result = () -> alert(failure(e, status));
            }
            Runnable done = result;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                busy = false;
                waiting.setKeepScreenOn(false);
                waiting.setVisibility(View.GONE);
                list.setVisibility(View.VISIBLE);
                updateReview();
                if (!stop || status == R.string.edition_copying) done.run();
            });
        });
    }

    private String failure(Exception e, int status) {
        if (e instanceof Busy) return getString(R.string.edition_busy);
        if (e instanceof InterruptedException) return getString(R.string.edition_resume);
        if (e instanceof EditionStager.Conflict)
            return getString(R.string.edition_conflict, ((EditionStager.Conflict) e).path);
        if (e instanceof EditionStager.Damaged)
            return getString(R.string.edition_damaged, ((EditionStager.Damaged) e).path);
        if (e instanceof EditionStager.Space) return getString(R.string.edition_low);
        return getString(status == R.string.edition_comparing || e instanceof SecurityException
                ? R.string.edition_invalid : R.string.edition_failed);
    }

    private void requestStop() {
        stop = true;
        cancel.setEnabled(false);
    }

    private void back() {
        if (busy) requestStop();
        else if (plan != null) startPage(null);
        else finish();
    }

    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() { back(); }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (folder != null) {
            state.putString("folder", folder.toString());
            state.putStringArrayList("ids", new ArrayList<>(chosen));
        }
    }

    @Override protected void onStop() {
        if (busy) requestStop();
        super.onStop();
    }

    @Override protected void onDestroy() {
        stop = true;
        worker.shutdown();
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }
}
