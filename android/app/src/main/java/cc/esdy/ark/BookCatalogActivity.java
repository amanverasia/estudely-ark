package cc.esdy.ark;

import cc.esdy.ark.BookCatalog.Item;
import cc.esdy.ark.BookCatalogUiCart.Status;
import cc.esdy.ark.ui.ArkUi;
import cc.esdy.ark.ui.BackCompat;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.LocaleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Browse the bundled index offline. Only the caller can add the reviewed IDs to downloads. */
public final class BookCatalogActivity extends ArkActivity {
    static final String EXTRA_BOOKS = "bookIds";
    static final String EXTRA_QUERY = "query";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LibrarySearchWork work = new LibrarySearchWork(worker, callback ->
            runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) callback.run(); }));
    private final LibrarySearchWork inventory = new LibrarySearchWork(worker, this::runOnUiThread);
    private final BookAdapter adapter = new BookAdapter();

    private ArkUi ui;
    private LibraryEngine engine;
    private BookCatalog books;
    private BookCatalogUiCart cart;
    private List<Item> matches = Collections.emptyList();
    private ArrayList<String> restoredIds;
    private boolean active, reviewing;
    private int browsePosition, browseTop, reviewPosition;
    private String subject;
    private int format;
    private String[] formats;
    private BookLanguage language = BookLanguage.ALL;

    private LinearLayout filters, footer, suggestions;
    private TextView heading, count, kits, subjectButton, formatButton, languageButton;
    private TextView scope, total, action, message, retry;
    private EditText query;
    private ListView list;
    private AlertDialog filterDialog;
    private final Consumer<String> listener = message -> runOnUiThread(() -> {
        if (active) scanInventory();
    });

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ArkUi(this);
        ui.applyWindow(this);
        setTitle(R.string.browse_books);
        formats = new String[]{getString(R.string.catalog_all_formats), "PDF",
                getString(R.string.catalog_zim), getString(R.string.catalog_map)};
        if (state == null) {
            restoredIds = getIntent().getStringArrayListExtra(EXTRA_BOOKS);
            reviewing = restoredIds != null;
        } else {
            restoredIds = state.getStringArrayList("cart");
            subject = state.getString("subject");
            format = state.getInt("format");
            language = BookLanguage.restore(state.getString("language"));
            reviewing = state.getBoolean("reviewing");
            browsePosition = state.getInt("position");
            browseTop = state.getInt("top");
            reviewPosition = state.getInt("reviewPosition");
        }

        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        root.setFocusableInTouchMode(true);
        ArkUi.edgeToEdge(root);
        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(4), ui.dp(16), ui.dp(4));
        toolbar.addView(ui.iconButton("back", getString(R.string.back), v -> back()));
        LinearLayout title = ui.column();
        title.setPaddingRelative(ui.dp(8), 0, ui.dp(6), 0);
        heading = ui.heading(getString(R.string.browse_books), 17);
        title.addView(heading);
        count = ui.text("", 12, ui.muted, false);
        count.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(title, count, 2);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        kits = ui.button(getString(R.string.starter_kits), false, v -> showKits());
        kits.setVisibility(View.GONE);
        toolbar.addView(kits);
        root.addView(toolbar);

        String initialQuery = state == null ? getIntent().getStringExtra(EXTRA_QUERY) : state.getString("query");
        filters = buildFilters(initialQuery == null ? "" : initialQuery);
        filters.setVisibility(View.GONE);
        root.addView(filters);
        scope = ui.text("", 13, ui.ink, false);
        scope.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(14));
        scope.setVisibility(View.GONE);
        root.addView(scope);

        list = new ListView(this);
        list.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        list.setDivider(new ColorDrawable(ui.paper));
        list.setDividerHeight(ui.dp(5));
        list.setDrawSelectorOnTop(true);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, row, position, id) -> choose(adapter.getItem(position)));
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        ScrollView placeholder = new ScrollView(this);
        placeholder.setFillViewport(true);
        LinearLayout empty = ui.column();
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(8));
        message = ui.text("", 15, ui.muted, false);
        message.setGravity(Gravity.CENTER);
        message.setIncludeFontPadding(true);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        empty.addView(message);
        suggestions = ui.column();
        empty.addView(suggestions);
        retry = ui.button(getString(R.string.retry), false, v -> {
            if (books == null) load();
            else browse(BookLanguage.ALL, "");
        });
        ui.add(empty, retry, 12);
        placeholder.addView(empty);
        root.addView(placeholder, new LinearLayout.LayoutParams(-1, 0, 1));
        list.setEmptyView(placeholder);

        footer = ui.row();
        footer.setPaddingRelative(ui.dp(20), ui.dp(8), ui.dp(16), ui.dp(8));
        total = ui.text("", 14, ui.ink, true);
        total.setPaddingRelative(0, 0, ui.dp(8), 0);
        total.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        footer.addView(total, new LinearLayout.LayoutParams(0, -2, 1));
        action = ui.button("", true, v -> reviewOrDownload());
        footer.addView(action);
        footer.setVisibility(View.GONE);
        root.addView(footer);
        setContentView(root);
        BackCompat.register(this, this::back);
        load();
    }

    private LinearLayout buildFilters(String text) {
        LinearLayout panel = ui.column();
        panel.setPadding(ui.dp(16), ui.dp(5), ui.dp(16), ui.dp(10));
        LinearLayout bar = ui.row();
        bar.setBackground(ui.bg(ui.card, 13, ui.line));
        bar.setPaddingRelative(ui.dp(13), 0, ui.dp(1), 0);
        bar.addView(ui.icon("search", ui.muted, 19));
        query = new EditText(this);
        query.setHint(R.string.catalog_search);
        query.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        query.setSingleLine(true);
        query.setTextSize(14);
        query.setTextColor(ui.ink);
        query.setHintTextColor(ui.muted);
        query.setBackground(null);
        query.setMinHeight(ui.dp(48));
        query.setPaddingRelative(ui.dp(10), ui.dp(8), ui.dp(4), ui.dp(8));
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setText(text);
        query.setSelection(query.length());
        query.setOnEditorActionListener((v, id, event) -> { hideKeyboard(); return true; });
        bar.addView(query, new LinearLayout.LayoutParams(0, -2, 1));
        View clear = ui.iconButton("close", getString(R.string.catalog_clear_search), v -> query.setText(""));
        clear.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        bar.addView(clear);
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                clear.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                search(false);
            }
        });
        panel.addView(bar);
        LinearLayout choices = ui.row();
        subjectButton = filterButton(v -> filter(true));
        formatButton = filterButton(v -> filter(false));
        languageButton = filterButton(v -> filterLanguage());
        for (TextView button : new TextView[]{subjectButton, formatButton, languageButton}) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
            if (button != subjectButton) size.setMarginStart(ui.dp(6));
            choices.addView(button, size);
        }
        ui.add(panel, choices, 7);
        return panel;
    }

    private TextView filterButton(View.OnClickListener listener) {
        TextView button = ui.text("", 13, ui.blue, true);
        button.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6));
        button.setGravity(Gravity.CENTER);
        button.setMaxLines(2);
        button.setEllipsize(TextUtils.TruncateAt.END);
        ui.clickable(button, ui.soft, 12, listener);
        return button;
    }

    private void filter(boolean bySubject) {
        hideKeyboard();
        List<ModuleCatalog.Module> modules = engine.catalog.modules;
        String[] labels = formats;
        int checked = format;
        if (bySubject) {
            labels = new String[modules.size() + 1];
            labels[0] = getString(R.string.all_subjects);
            checked = 0;
            for (int i = 0; i < modules.size(); i++) {
                ModuleCatalog.Module module = modules.get(i);
                labels[i + 1] = module.title(this);
                if (module.folder.equals(subject)) checked = i + 1;
            }
        }
        filterDialog = new AlertDialog.Builder(this)
                .setTitle(bySubject ? R.string.catalog_filter_subject : R.string.catalog_filter_format)
                .setSingleChoiceItems(labels, checked, (dialog, index) -> {
                    if (bySubject) subject = index == 0 ? null : modules.get(index - 1).folder;
                    else format = index;
                    dialog.dismiss();
                    search(false);
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void filterLanguage() {
        hideKeyboard();
        BookLanguage[] choices = BookLanguage.values();
        CharSequence[] labels = new CharSequence[choices.length];
        for (int i = 0; i < choices.length; i++) {
            BookLanguage choice = choices[i];
            String name = getString(choice.label);
            String label = getString(R.string.catalog_language_count, name, books.count(choice));
            labels[i] = label;
            if (choice != BookLanguage.ALL && choice != BookLanguage.UNTAGGED) {
                Locale locale = Locale.forLanguageTag(choice.tag);
                String nativeName = locale.getDisplayLanguage(locale);
                if (!nativeName.equals(name)) labels[i] = bilingual(choice, nativeName, label, false);
            }
        }
        filterDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.catalog_language_inventory)
                .setSingleChoiceItems(labels, language.ordinal(), (dialog, index) -> {
                    language = choices[index];
                    dialog.dismiss();
                    search(false);
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void browse(BookLanguage selection, String text) {
        hideKeyboard();
        subject = null;
        format = 0;
        language = selection;
        query.setText(text); // Also reruns the search.
        query.setSelection(query.length());
    }

    private void load() {
        message.setText(R.string.catalog_loading);
        retry.setVisibility(View.GONE);
        work.start(request -> {
            try {
                LibraryEngine library = LibraryEngine.get(this);
                Map<String, Long> files = library.torrentIndex();
                BookCatalog index = BookCatalog.build(files);
                if (!index.items.isEmpty()) {
                    long bytes = 0;
                    for (String path : ModuleCatalog.ALWAYS) bytes += files.getOrDefault(path, 0L);
                    String metadata = ArkUi.gb(bytes);
                    Set<String> readable = readableIds(library);
                    request.post(() -> loaded(library, index, metadata, readable));
                    return;
                }
            } catch (RuntimeException e) {
                android.util.Log.w("EstudelyArk", "Could not load book catalogue", e);
            }
            request.post(() -> {
                message.setText(R.string.catalog_unavailable);
                retry.setVisibility(View.VISIBLE);
            });
        });
    }

    private void loaded(LibraryEngine library, BookCatalog index, String metadata, Set<String> readable) {
        engine = library;
        books = index;
        cart = new BookCatalogUiCart(books);
        cart.refresh(engine.verified(), engine.selected());
        cart.inventory(readable);
        if (restoredIds != null) cart.replace(restoredIds);
        restoredIds = null;
        if (active) engine.addListener(listener);
        kits.setVisibility(View.VISIBLE);
        footer.setVisibility(View.VISIBLE);
        scope.setText(getString(R.string.catalog_scope, metadata));
        retry.setText(R.string.catalog_clear_filters);
        search(true);
        render();
        if (reviewing) list.setSelection(reviewPosition);
    }

    private static int formatOf(Item item) { return item.isMap() ? 3 : item.isPdf() ? 1 : 2; }

    private void search(boolean restore) {
        if (!restore) browsePosition = browseTop = 0;
        ModuleCatalog.Module module = subject == null ? null : engine.catalog.find(subject);
        if (module == null) subject = null;
        String name = module == null ? getString(R.string.all_subjects) : ui.shortTitle(module);
        subjectButton.setText(getString(R.string.catalog_filter_value, name));
        subjectButton.setContentDescription(getString(R.string.setting_value, getString(R.string.catalog_filter_subject), name));
        formatButton.setText(getString(R.string.catalog_filter_value, formats[format]));
        formatButton.setContentDescription(getString(R.string.setting_value, getString(R.string.catalog_filter_format), formats[format]));
        String languageName = getString(language.label);
        languageButton.setText(getString(R.string.catalog_filter_value, languageName));
        languageButton.setContentDescription(getString(R.string.setting_value,
                getString(R.string.catalog_language_filter), languageName));
        String text = query.getText().toString(), folder = subject;
        int kind = format;
        BookLanguage selected = language;
        String[] guide = books.offerEnglishGuide(selected) ? getResources().getStringArray(selected.guide) : null;
        work.start(request -> {
            List<Item> found = new ArrayList<>();
            for (Item item : books.search(text, folder, selected)) {
                if (kind == 0 || kind == formatOf(item)) found.add(item);
            }
            if (guide != null) {
                for (int i = 2; i < guide.length; i++) {
                    if (books.search(guide[i], null, BookLanguage.ENGLISH).isEmpty()) guide[i] = null;
                }
            }
            request.post(() -> {
                matches = found;
                if (found.isEmpty()) showEmpty(selected, guide);
                if (!reviewing) {
                    render();
                    list.setSelectionFromTop(browsePosition, browseTop);
                }
            });
        });
    }

    private void showEmpty(BookLanguage selected, String[] guide) {
        suggestions.removeAllViews();
        retry.setVisibility(View.VISIBLE);
        if (guide == null) {
            message.setText(R.string.catalog_empty);
            return;
        }
        message.setText(bilingual(selected, guide[0], getString(R.string.catalog_language_empty,
                getString(selected.label)), true));
        String[] actions = getResources().getStringArray(R.array.catalog_language_actions);
        for (int i = 1; i < guide.length; i++) {
            if (guide[i] == null) continue;
            String term = i == 1 ? "" : guide[i];
            TextView button = ui.button("", i == 1, v -> browse(BookLanguage.ENGLISH, term));
            button.setIncludeFontPadding(true);
            button.setText(bilingual(selected, guide[i], actions[i - 1], i == 1));
            ui.add(suggestions, button, 8);
        }
    }

    /** Tell TalkBack where the native label ends and the app-language explanation starts. */
    private CharSequence bilingual(BookLanguage selected, String nativeText, String local, boolean stacked) {
        if (nativeText.equals(local)) return local;
        SpannableString label = new SpannableString(stacked ? nativeText + "\n" + local
                : getString(R.string.details, nativeText, local));
        label.setSpan(new LocaleSpan(Locale.forLanguageTag(selected.tag)), 0, nativeText.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return label;
    }

    private void refresh() {
        if (cart != null && cart.refresh(engine.verified(), engine.selected())) render();
    }

    private static Set<String> readableIds(LibraryEngine engine) {
        LibraryEngine.Subjects subjects = engine.subjects();
        Set<String> ids = new java.util.HashSet<>();
        if (!engine.storageAvailable()) return ids;
        Readiness files = new Readiness(engine.catalog, engine.torrentIndex(), subjects.selected,
                subjects.verified, subjects.pack);
        if (engine.storageAvailable() && subjects.pack.equals(engine.packDir())) {
            for (ModuleCatalog.Module book : files.books) ids.add(book.id);
            if (files.map == Readiness.MapState.AVAILABLE) ids.add(Readiness.MAP);
        }
        return ids;
    }

    private void scanInventory() {
        if (cart == null) return;
        inventory.start(request -> {
            Set<String> readable = readableIds(engine);
            request.post(() -> {
                if (!active || isFinishing() || isDestroyed()) return;
                boolean changed = cart.inventory(readable);
                if (cart.refresh(engine.verified(), engine.selected()) || changed) render();
            });
        });
    }

    private void showKits() {
        hideKeyboard();
        refresh();
        StarterKits.show(this, books, engine.verified(), cart.ids(), ids -> {
            if (isFinishing() || isDestroyed()) return;
            cart.refresh(engine.verified(), engine.selected());
            cart.replace(ids);
            render();
        });
    }

    private void choose(Item item) {
        hideKeyboard();
        Status before = cart.status(item);
        refresh();
        if (cart.status(item) != before) return;
        if (before == Status.UNAVAILABLE) QuickNavigation.launch(this, QuickNavigation.Item.CHECK);
        else if (before == Status.SAVED) open(item);
        else {
            cart.toggle(item);
            render();
        }
    }

    private void open(Item item) {
        if (engine.isMoving() || LibraryMoveService.isRunning()) {
            Toast.makeText(this, R.string.move_wait, Toast.LENGTH_LONG).show();
        } else if (!engine.storageAvailable()) {
            String reason = engine.moveNeedsRecovery() ? engine.recoveryMessage()
                    : getString(R.string.storage_to_read, engine.storageName());
            Toast.makeText(this, reason, Toast.LENGTH_LONG).show();
        } else if (item.isMap()) {
            openReader(new Intent(this, ModuleActivity.class).putExtra("module", item.subject));
        } else {
            File file = engine.readableBook(item.id);
            if (file == null) {
                scanInventory();
                QuickNavigation.launch(this, QuickNavigation.Item.CHECK);
                return;
            }
            openReader(new Intent(this, item.isPdf() ? PdfActivity.class : ZimActivity.class)
                    .putExtra("path", file.getAbsolutePath()));
        }
    }

    private void reviewOrDownload() {
        hideKeyboard();
        refresh();
        if (cart.size() == 0) return;
        if (!reviewing) {
            rememberBrowse();
            reviewing = true;
            render();
            list.setSelection(0);
            return;
        }
        String reason = DownloadService.blocked(this, engine);
        if (reason != null) {
            Toast.makeText(this, reason, Toast.LENGTH_LONG).show();
            return;
        }
        Set<String> bookIds = cart.ids();
        setResult(RESULT_OK, new Intent().putStringArrayListExtra(EXTRA_BOOKS, new ArrayList<>(bookIds)));
        finish();
    }

    private void render() {
        if (reviewing && cart.size() == 0) { back(); return; }
        heading.setText(reviewing ? R.string.catalog_selection : R.string.browse_books);
        String status = reviewing ? getString(engine.mobileDataAllowed() ? R.string.allow_mobile : R.string.wifi_only)
                : quantity(R.plurals.results, matches.size());
        if (!TextUtils.equals(count.getText(), status)) count.setText(status);
        filters.setVisibility(reviewing ? View.GONE : View.VISIBLE);
        scope.setVisibility(reviewing ? View.VISIBLE : View.GONE);
        adapter.rows = reviewing ? cart.items() : matches;
        adapter.notifyDataSetChanged();
        long bytes = cart.bytes();
        String selection = getString(R.string.catalog_total, cart.size(), ArkUi.gb(bytes));
        if (reviewing) selection += "\n" + getString(R.string.catalog_exact_bytes,
                NumberFormat.getIntegerInstance().format(bytes));
        if (!TextUtils.equals(total.getText(), selection)) total.setText(selection);
        action.setText(reviewing ? R.string.download : R.string.catalog_review);
        action.setEnabled(cart.size() != 0);
        action.setAlpha(action.isEnabled() ? 1f : .45f);
    }

    private final class BookAdapter extends BaseAdapter {
        List<Item> rows = Collections.emptyList();
        @Override public int getCount() { return rows.size(); }
        @Override public Item getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int position) { return cart.status(getItem(position)) != Status.QUEUED; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            BookRow row = recycled == null ? new BookRow(parent.getContext()) : (BookRow) recycled;
            row.bind(getItem(position));
            return row;
        }
    }

    /** The whole row is the touch and keyboard target. The trailing checkbox only draws its state. */
    private final class BookRow extends LinearLayout {
        final TextView title = ui.text("", 14, ui.ink, true);
        final TextView detail = ui.text("", 12, ui.muted, false);
        final GradientDrawable surface = ui.bg(ui.card, 12);
        final View arrow = ui.icon("next", ui.blue, 20);
        final CheckBox check;

        BookRow(Context context) {
            super(context);
            setBackground(surface);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(ui.dp(72));
            setPaddingRelative(ui.dp(14), ui.dp(12), ui.dp(12), ui.dp(12));
            LinearLayout copy = ui.column();
            copy.setPaddingRelative(0, 0, ui.dp(8), 0);
            copy.addView(title);
            ui.add(copy, detail, 5);
            addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
            check = new CheckBox(context);
            check.setButtonTintList(ColorStateList.valueOf(ui.blue));
            check.setClickable(false);
            check.setFocusable(false);
            addView(check);
            addView(arrow);
            ArkUi.group(this, "");
        }

        void bind(Item item) {
            Status status = cart.status(item);
            boolean saved = status == Status.SAVED, queued = status == Status.QUEUED;
            boolean unavailable = status == Status.UNAVAILABLE;
            boolean selected = status == Status.SELECTED;
            String name = item.isMap() ? getString(R.string.india) : item.title;
            String kind = formats[formatOf(item)], size = ArkUi.gb(item.bytes);
            String meta = item.isMap() ? getString(R.string.details, kind, size)
                    : getString(R.string.details_three, ui.shortTitle(engine.catalog.find(item.subject)), kind, size);
            if (!item.isMap()) meta = getString(R.string.details, meta, getString(item.language.label));
            if (reviewing) meta += "\n" + getString(R.string.catalog_exact_bytes,
                    NumberFormat.getIntegerInstance().format(item.bytes));
            if (saved || queued) meta = getString(R.string.details, meta, getString(saved ? R.string.saved_checked : R.string.queued));
            if (unavailable) meta = getString(R.string.details, meta, getString(R.string.review_unavailable));
            title.setText(name);
            detail.setText(meta);
            detail.setTextColor(saved || selected ? ui.blue : ui.muted);
            check.setVisibility(saved || queued || unavailable ? GONE : VISIBLE);
            check.setChecked(selected);
            check.jumpDrawablesToCurrentState();
            arrow.setVisibility(saved || unavailable ? VISIBLE : GONE);
            setEnabled(!queued);
            surface.setColor(selected ? ui.soft : ui.card);
            setContentDescription(getString(saved ? R.string.open_book : R.string.details, name, meta));
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            if (check.getVisibility() == VISIBLE) {
                info.setClassName(CheckBox.class.getName());
                info.setCheckable(true);
                info.setChecked(check.isChecked());
            }
        }
    }

    private void hideKeyboard() {
        if (!query.hasFocus()) return;
        query.clearFocus();
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(query.getWindowToken(), 0);
    }

    private void rememberBrowse() {
        if (list.getChildCount() == 0) return;
        browsePosition = list.getFirstVisiblePosition();
        browseTop = list.getChildAt(0).getTop();
    }

    private void back() {
        if (!reviewing || cart == null) { finish(); return; }
        reviewing = false;
        render();
        list.setSelectionFromTop(browsePosition, browseTop);
        browsePosition = browseTop = 0;
    }

    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() { back(); }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (!reviewing) rememberBrowse();
        state.putStringArrayList("cart", cart == null ? restoredIds : new ArrayList<>(cart.ids()));
        state.putString("query", query.getText().toString());
        state.putString("subject", subject);
        state.putInt("format", format);
        state.putString("language", language.tag);
        state.putBoolean("reviewing", reviewing);
        state.putInt("position", browsePosition);
        state.putInt("top", browseTop);
        state.putInt("reviewPosition", list.getFirstVisiblePosition());
    }

    @Override protected void onResume() {
        super.onResume();
        active = true;
        if (engine != null) engine.addListener(listener);
        scanInventory();
    }

    @Override protected void onPause() {
        active = false;
        inventory.cancel();
        if (engine != null) engine.removeListener(listener);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (filterDialog != null) filterDialog.dismiss();
        work.cancel();
        worker.shutdownNow();
        super.onDestroy();
    }
}
