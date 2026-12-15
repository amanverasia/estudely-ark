package cc.esdy.ark;

import static cc.esdy.ark.ui.ArkUi.gb;

import cc.esdy.ark.BookPlanner.Kit;
import cc.esdy.ark.BookPlanner.Status;
import cc.esdy.ark.ui.ArkUi;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** A temporary, editable selection. Only Apply hands a new cart back to the catalogue. */
final class StarterKits {
    private final Activity activity;
    private final ArkUi style;
    private final BookCatalog books;
    private final BookPlanner planner;
    private final Set<Kit> kits = new LinkedHashSet<>();
    private final Set<String> excluded = new HashSet<>();
    private final Map<String, CheckBox> rows = new LinkedHashMap<>();
    private AlertDialog dialog;
    private EditText limit;
    private TextView summary, totals;
    private LinearLayout preview;
    private BookPlanner.Plan plan;

    static void show(Activity activity, BookCatalog books, Set<String> saved, Set<String> selected,
                     Consumer<Set<String>> onApply) {
        new StarterKits(activity, books, saved, selected).open(onApply);
    }

    private StarterKits(Activity activity, BookCatalog books, Set<String> saved, Set<String> selected) {
        this.activity = activity;
        this.books = books;
        style = new ArkUi(activity);
        LibraryEngine engine = LibraryEngine.get(activity);
        planner = new BookPlanner(books, engine.torrentIndex(), saved, engine.selected(), selected);
    }

    private void open(Consumer<Set<String>> onApply) {
        LinearLayout container = style.column();
        int pad = style.dp(20);
        container.setPadding(pad, style.dp(8), pad, 0);
        summary = style.text("", 14, style.blue, true);
        summary.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        container.addView(summary);
        ScrollView scroll = new ScrollView(activity);
        scroll.setFocusableInTouchMode(true);
        scroll.requestFocus(); // Don't open the keyboard for an optional field.
        LinearLayout content = style.column();
        scroll.addView(content);
        style.add(container, scroll, 8);
        content.addView(style.text(activity.getString(R.string.kits_intro), 13, style.ink, false));

        TextView label = style.heading(activity.getString(R.string.kits_limit), 14);
        style.add(content, label, 14);
        limit = new EditText(activity);
        limit.setId(View.generateViewId());
        label.setLabelFor(limit.getId());
        limit.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        limit.setHint(R.string.kits_hint);
        limit.setMinHeight(style.dp(48));
        limit.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        content.addView(limit);
        content.addView(style.text(activity.getString(R.string.kits_budget, gb(planner.metadataBytes)),
                12, style.muted, false));
        if (planner.manualBytes > 0) style.add(content, style.text(
                activity.getString(R.string.kits_existing, size(planner.manualBytes)), 13, style.ink, true), 6);
        content.addView(style.space(8));
        kit(content, Kit.PYTHON, R.string.kits_python, R.string.kits_python_detail);
        kit(content, Kit.WEB, R.string.kits_web, R.string.kits_web_detail);
        kit(content, Kit.SCIENCE, R.string.kits_science, R.string.kits_science_detail);
        kit(content, Kit.NURSES, R.string.kits_nurses, R.string.kits_nurses_detail);
        kit(content, Kit.FOOD, R.string.kits_food, R.string.kits_food_detail);
        kit(content, Kit.REPAIR, R.string.kits_repair, R.string.kits_repair_detail);
        kit(content, Kit.GEOGRAPHY, R.string.kits_geography, R.string.kits_geography_detail);

        preview = style.column();
        style.add(content, preview, 10);
        preview.addView(style.heading(activity.getString(R.string.kits_review), 16));
        totals = style.text("", 13, style.ink, true);
        style.add(preview, totals, 6);
        style.add(preview, style.text(activity.getString(R.string.kits_order), 12, style.muted, false), 6);

        dialog = new AlertDialog.Builder(activity).setTitle(R.string.starter_kits).setView(container)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(activity.getString(R.string.kits_add, 0),
                        (d, which) -> onApply.accept(new LinkedHashSet<>(plan.cart))).create();
        // The catalogue can be recreated (for example on a theme change) while the picker is open.
        View root = activity.getWindow().getDecorView();
        View.OnAttachStateChangeListener owner = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { dialog.dismiss(); }
        };
        root.addOnAttachStateChangeListener(owner);
        dialog.setOnDismissListener(d -> root.removeOnAttachStateChangeListener(owner));
        dialog.show();
        refresh();
        limit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refresh(); }
        });
    }

    private CheckBox checkBox() {
        CheckBox box = new CheckBox(activity);
        box.setMinHeight(style.dp(48));
        box.setTextSize(14);
        box.setTextColor(style.ink);
        box.setButtonTintList(ColorStateList.valueOf(style.blue));
        return box;
    }

    private void kit(LinearLayout parent, Kit kit, int title, int description) {
        long bytes = 0;
        for (String id : kit.ids) {
            BookCatalog.Item item = books.find(id);
            if (item != null) bytes += item.bytes;
        }
        CheckBox box = checkBox();
        box.setText(activity.getString(R.string.details, activity.getString(title), size(bytes)));
        TextView detail = style.text(activity.getString(description), 12, style.muted, false);
        detail.setPaddingRelative(style.dp(32), 0, 0, style.dp(8));
        detail.setVisibility(View.GONE);
        box.setOnCheckedChangeListener((v, checked) -> {
            if (checked) kits.add(kit); else kits.remove(kit);
            detail.setVisibility(checked ? View.VISIBLE : View.GONE);
            refresh();
        });
        parent.addView(box);
        parent.addView(detail);
    }

    private void refresh() {
        long cap = BookPlanner.limitBytes(limit.getText().toString());
        plan = planner.plan(kits, excluded, cap);
        excluded.retainAll(plan.preview.keySet());
        String text = activity.getString(R.string.kits_needed, size(plan.neededBytes));
        if (planner.unknownSelection) text = activity.getString(R.string.kits_stale);
        else if (cap < 0) text = activity.getString(R.string.kits_invalid);
        else if (plan.neededBytes > cap)
            text = activity.getString(R.string.kits_over, size(plan.neededBytes - cap));
        else {
            if (cap != Long.MAX_VALUE) text = activity.getString(R.string.kits_left, text, size(cap - plan.neededBytes));
            if (plan.tooLarge > 0) text = activity.getString(R.string.kits_skipped, text, plan.tooLarge);
            if (plan.missing > 0) text = activity.getString(R.string.kits_missing, text, plan.missing);
        }
        summary.setText(text);
        TextView apply = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        apply.setText(activity.getString(R.string.kits_add, plan.additions));
        apply.setEnabled(!planner.unknownSelection && plan.additions > 0 && plan.neededBytes <= cap);
        preview.setVisibility(kits.isEmpty() ? View.GONE : View.VISIBLE);
        totals.setText(activity.getString(R.string.kits_totals,
                size(plan.totalBytes), size(plan.savedBytes), size(plan.queuedBytes)));

        // Keep existing controls (and keyboard/accessibility focus) when only the budget changes.
        if (!rows.keySet().equals(plan.preview.keySet())) {
            for (CheckBox row : rows.values()) preview.removeView(row);
            rows.clear();
            for (String id : plan.preview.keySet()) {
                CheckBox row = checkBox();
                row.setOnClickListener(v -> {
                    if (row.isChecked()) excluded.remove(id); else excluded.add(id);
                    refresh();
                });
                rows.put(id, row);
                preview.addView(row);
            }
        }
        for (Map.Entry<String, Status> entry : plan.preview.entrySet()) {
            String id = entry.getKey();
            Status status = entry.getValue();
            BookCatalog.Item item = books.find(id);
            CheckBox row = rows.get(id);
            row.setEnabled(status == Status.ADD || status == Status.EXCLUDED);
            row.setChecked(status == Status.ADD || status == Status.KEPT);
            row.setTextColor(row.isEnabled() ? style.ink : style.muted);
            String title = item == null ? BookCatalog.title(id)
                    : activity.getString(R.string.details, item.isMap() ? activity.getString(R.string.india) : item.title,
                            size(item.bytes));
            row.setText(activity.getString(R.string.details, title, activity.getString(label(status))));
        }
    }

    private static int label(Status status) {
        switch (status) {
            case SAVED: return R.string.kits_saved;
            case QUEUED: return R.string.queued;
            case KEPT: return R.string.kits_kept;
            case TOO_LARGE: return R.string.kits_too_large;
            case MISSING: return R.string.kits_unavailable;
            case EXCLUDED: return R.string.kits_excluded;
            default: return R.string.kits_fits;
        }
    }

    private String size(long bytes) {
        return bytes < 1_000_000 ? gb(bytes) : activity.getString(R.string.kits_mb, bytes / 1e6);
    }
}
