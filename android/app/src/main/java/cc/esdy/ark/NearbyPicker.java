package cc.esdy.ark;

import static cc.esdy.ark.ui.ArkUi.gb;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import cc.esdy.ark.ui.ArkUi;

/** Search a large shared subject without inflating hundreds of views, or selecting anything by default. */
final class NearbyPicker extends BaseAdapter {
    interface Review { void accept(AlertDialog dialog, ArrayList<String> ids, long bytes); }

    private final MainActivity activity;
    private final ArkUi ui;
    private final List<ModuleCatalog.Module> items, visible = new ArrayList<>();
    private final Set<String> selected = new LinkedHashSet<>();
    private final Map<String, PackImport.SubjectPlan> incoming = new HashMap<>();
    private final Map<String, String> labels = new HashMap<>();
    private final TextView total, bulk;
    private final boolean receiving;
    private long bytes;

    NearbyPicker(MainActivity activity, ArkUi ui, List<ModuleCatalog.Module> items, List<PackImport.SubjectPlan> plans) {
        this.activity = activity;
        this.ui = ui;
        this.items = new ArrayList<>(items);
        receiving = plans != null;
        if (receiving) for (PackImport.SubjectPlan p : plans) {
            if (p.status == PackImport.Status.MISSING_ON_SOURCE) continue;
            incoming.put(p.module.id, p);
            this.items.add(p.module);
        }
        for (ModuleCatalog.Module m : this.items) {
            String name = m.title(activity);
            if (!m.isBook()) name = activity.getString(R.string.nearby_subject, name);
            PackImport.SubjectPlan p = incoming.get(m.id);
            String detail = gb(m.bytes);
            if (p != null) {
                int status = p.status == PackImport.Status.ALREADY_SAVED ? R.string.status_saved
                        : p.status == PackImport.Status.PRESENT ? R.string.status_present
                        : p.status == PackImport.Status.PARTIAL ? R.string.status_partial : R.string.status_new;
                detail = activity.getString(R.string.details, activity.getString(status),
                        activity.getString(R.string.copy_size, gb(p.missingBytes)));
                if (p.partialBytes > 0) detail += " · " + activity.getString(R.string.nearby_kept, gb(p.partialBytes));
            }
            labels.put(m.id, name + "\n" + detail);
        }
        visible.addAll(this.items);
        total = ui.text("", 13, ui.ink, true);
        bulk = ui.button(activity.getString(R.string.nearby_missing), false, v -> {
            if (selected.isEmpty()) selected.addAll(PackImport.defaultSelection(plans));
            else selected.clear();
            update();
        });
    }

    void show(Review review, Runnable cancel, Runnable reverse) {
        LinearLayout panel = ui.column();
        panel.setPadding(ui.dp(16), ui.dp(5), ui.dp(16), 0);
        String instructions = activity.getString(receiving ? R.string.nearby_compare : R.string.sharing_note);
        if (!receiving && PackServerService.canOfferApk(activity))
            instructions += " " + activity.getString(R.string.share_apk_only);
        panel.addView(ui.text(instructions, 13, ui.muted, false));
        EditText search = new EditText(activity);
        search.setSingleLine(true);
        search.setHint(R.string.nearby_filter);
        search.setTextSize(15);
        panel.addView(search);
        LinearLayout actions = ui.row();
        actions.addView(total, new LinearLayout.LayoutParams(0, -2, 1));
        if (receiving) actions.addView(bulk);
        panel.addView(actions);
        ListView list = new ListView(activity);
        list.setAdapter(this);
        list.setOnItemClickListener((parent, row, position, id) -> {
            NearbyOffer.toggle(selected, getItem(position));
            update();
        });
        panel.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s.toString().toLowerCase(Locale.ROOT).trim();
                visible.clear();
                for (ModuleCatalog.Module m : items)
                    if (labels.get(m.id).toLowerCase(Locale.ROOT).contains(q)) visible.add(m);
                notifyDataSetChanged();
            }
        });
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(receiving ? R.string.nearby_compare_title : R.string.share_phone)
                .setView(panel)
                .setNegativeButton(R.string.cancel, (d, w) -> cancel.run())
                .setOnCancelListener(d -> cancel.run())
                .setPositiveButton(R.string.next, null);
        if (reverse != null) builder.setNeutralButton(R.string.nearby_reverse, (d, w) -> {
            cancel.run();
            reverse.run();
        });
        AlertDialog dialog = builder.create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        activity.showAlert(dialog);
        dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                (int) (activity.getResources().getDisplayMetrics().heightPixels * .85f));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (selected.isEmpty() && (receiving || !PackServerService.canOfferApk(activity))) {
                activity.toast(activity.getString(R.string.nearby_choose)); return;
            }
            review.accept(dialog, new ArrayList<>(selected), bytes);
        });
        update();
    }

    private void update() {
        bytes = 0;
        for (ModuleCatalog.Module item : items) if (selected.contains(item.id))
            bytes += receiving ? incoming.get(item.id).missingBytes : item.bytes;
        total.setText(activity.getString(R.string.catalog_total, selected.size(), gb(bytes)));
        bulk.setText(selected.isEmpty() ? R.string.nearby_missing : R.string.clear);
        notifyDataSetChanged();
    }

    @Override public int getCount() { return visible.size(); }
    @Override public ModuleCatalog.Module getItem(int position) { return visible.get(position); }
    @Override public long getItemId(int position) { return position; }
    @Override public boolean areAllItemsEnabled() { return false; }
    @Override public boolean isEnabled(int position) {
        PackImport.SubjectPlan p = incoming.get(getItem(position).id);
        return p == null || p.status != PackImport.Status.ALREADY_SAVED;
    }

    @Override public View getView(int position, View recycled, ViewGroup parent) {
        CheckBox box = recycled instanceof CheckBox ? (CheckBox) recycled : new CheckBox(activity);
        box.setFocusable(false);
        box.setClickable(false);
        box.setMinHeight(ui.dp(54));
        box.setTextSize(14);
        box.setPaddingRelative(ui.dp(8), ui.dp(8), ui.dp(4), ui.dp(8));
        ModuleCatalog.Module item = getItem(position);
        box.setText(labels.get(item.id));
        box.setTextColor(isEnabled(position) ? ui.ink : ui.muted);
        box.setEnabled(isEnabled(position));
        box.setChecked(selected.contains(item.id) || selected.contains(item.folder));
        return box;
    }
}
