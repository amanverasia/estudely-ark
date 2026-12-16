package cc.esdy.ark;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cc.esdy.ark.ui.ArkUi;

/** One search surface for the catalogue, saved articles and private, cited questions. */
final class QuickFind implements LibrarySearch.Results {
    private static final String RECENT = "recentSearches";
    private static final int LIMIT = 4;

    /** Configuration changes retain the draft in memory. Never put questions in an Intent or Bundle. */
    static final class Session {
        boolean asking, submitted;
        String draft = "", focus;
        List<String> undo;
        AskLibrary.Result answer;
        int scrollY;

        static Session restore(Bundle state) {
            Session session = new Session();
            if (state != null) {
                session.draft = state.getString("findDraft", "");
                session.submitted = state.getBoolean("findSubmitted") && !session.draft.trim().isEmpty();
                session.scrollY = state.getInt("findScroll");
            }
            return session;
        }

        void save(Bundle state) {
            if (asking) return;
            state.putString("findDraft", draft);
            state.putBoolean("findSubmitted", submitted);
            state.putInt("findScroll", scrollY);
        }
    }

    private final MainActivity host;
    private final ArkUi ui;
    private final SharedPreferences prefs;
    private final ScrollView scroll;
    private final Session session;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LibrarySearchWork work, opening;
    private final LibrarySearch library = new LibrarySearch();
    private final List<String> recent = new ArrayList<>();
    private final LinearLayout hero, modes, suggestions, results, titleRows, matches;
    private final TextView headline, subtitle, status, scope, cancel, notice;
    private final ImageView illustration;
    private final EditText input;
    private final View erase, submit;
    private final FrameLayout leading;
    final LinearLayout view;
    private List<ModuleCatalog.Module> saved;
    private String reading;
    private final List<ModuleCatalog.Module> titleBooks = new ArrayList<>();
    private boolean showingResults, busy, restart;
    private int pendingScroll;
    private QuickNavigation.Item noticeTarget;

    QuickFind(MainActivity host, ArkUi ui, SharedPreferences prefs, ScrollView scroll, Session retained,
              LibraryWork jobs) {
        this.host = host;
        this.ui = ui;
        this.prefs = prefs;
        this.scroll = scroll;
        session = retained;
        pendingScroll = session.scrollY;
        work = new LibrarySearchWork(worker, host::runOnUiThread);
        opening = new LibrarySearchWork(jobs::job, host::runOnUiThread);
        view = ui.column();
        view.setGravity(Gravity.CENTER_HORIZONTAL);
        notice = ui.button("", false, v -> host.navigate(noticeTarget));
        notice.setBackground(ui.ripple(ui.soft, 14));
        view.addView(notice);
        hero = ui.column();
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        illustration = new ImageView(host);
        illustration.setImageResource(R.drawable.quick_find);
        illustration.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(illustration, new LinearLayout.LayoutParams(dp(134), dp(94)));
        headline = ui.heading("", 35);
        headline.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        headline.setLetterSpacing(-.05f);
        headline.setTypeface(Typeface.DEFAULT_BOLD);
        ui.add(hero, headline, 11);
        subtitle = ui.text("", 14, ui.muted, false);
        subtitle.setGravity(Gravity.CENTER);
        ui.add(hero, subtitle, 6);
        view.addView(hero);

        LinearLayout form = ui.row();
        form.setPaddingRelative(dp(15), dp(4), dp(4), dp(4));
        GradientDrawable stroke = ui.bg(ui.paper, 32);
        stroke.setStroke(dp(1.7f), ui.blue);
        form.setBackground(stroke);
        leading = new FrameLayout(host);
        form.addView(leading, new LinearLayout.LayoutParams(dp(21), dp(21)));
        input = new EditText(host);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setSaveEnabled(false);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(AskEvidence.MAX_QUESTION)});
        input.setTextSize(15);
        input.setTextColor(ui.ink);
        input.setHintTextColor(ui.muted);
        input.setBackground(null);
        input.setPaddingRelative(dp(10), 0, 0, 0);
        input.setMinHeight(dp(48));
        input.setText(session.draft);
        input.setSelection(input.length());
        form.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        erase = ui.iconButton("close", host.getString(R.string.find_clear), ui.muted, ui.paper, v -> {
            home();
            input.setText("");
            focus();
        });
        erase.setVisibility(input.length() == 0 ? View.GONE : View.VISIBLE);
        form.addView(erase);
        FrameLayout go = new FrameLayout(host);
        View disc = new View(host);
        disc.setBackground(ui.bg(ui.blue, 20));
        go.addView(disc, new FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER));
        go.addView(ui.icon("next", ui.dark ? ui.paper : Color.WHITE, 23),
                new FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER));
        ui.clickable(go, ui.paper, 24, v -> submit());
        submit = go;
        form.addView(go, new LinearLayout.LayoutParams(dp(48), dp(48)));
        view.addView(form);
        modes = ui.row();
        modes.setBackground(ui.bg(ui.soft, 28));
        modes.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams toggle = new LinearLayout.LayoutParams(-2, -2);
        toggle.topMargin = dp(15);
        view.addView(modes, toggle);

        suggestions = ui.column();
        ui.add(view, suggestions, 16);
        results = ui.column();
        results.setVisibility(View.GONE);
        ui.add(view, results, 16);
        status = ui.text("", 14, ui.muted, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        results.addView(status);
        scope = ui.button("", false, v -> chooseBook());
        ui.add(results, scope, 5);
        cancel = ui.button(host.getString(R.string.cancel), false, v -> stop());
        ui.add(results, cancel, 5);
        titleRows = ui.column();
        results.addView(titleRows);
        matches = ui.column();
        results.addView(matches);
        input.setOnEditorActionListener((v, id, event) -> { submit(); return true; });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                erase.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                session.draft = s.toString();
                if (showingResults && s.length() == 0) home();
                else if (showingResults) {
                    reset();
                    status.setText(session.asking ? R.string.ask_tip : R.string.search_prompt);
                }
            }
        });
    }

    private int dp(float value) { return ui.dp(value); }

    void reloadRecent() {
        String history = prefs.getString(RECENT, "");
        if (history.equals(String.join("\n", recent))) return;
        if (saved != null) session.undo = null;
        recent.clear();
        if (!history.isEmpty()) recent.addAll(Arrays.asList(history.split("\n")));
        if (saved != null && !session.asking) showSuggestions();
    }

    void update(LibrarySnapshot snapshot) {
        String message = snapshot.moving ? host.getString(R.string.move_wait)
                : snapshot.moveRecoveryPending ? host.getString(R.string.move_attention)
                : !snapshot.storageAvailable ? host.getString(R.string.storage_offline, snapshot.storageName)
                : ImportService.isCopying() ? host.getString(R.string.importing) : "";
        noticeTarget = QuickNavigation.Item.LIBRARY;
        if (message.isEmpty() && snapshot.files.missingFiles > 0) {
            message = host.quantity(R.plurals.readiness_missing, snapshot.files.missingFiles);
            noticeTarget = QuickNavigation.Item.CHECK;
        } else if (message.isEmpty() && PackServerService.isRunning()) {
            message = host.getString(R.string.sharing_live);
            noticeTarget = QuickNavigation.Item.NEARBY;
        }
        notice.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        if (!message.contentEquals(notice.getText())) notice.setText(message);
        List<ModuleCatalog.Module> books = snapshot.files.books;
        String latest = ReadingHistory.encode(snapshot.recent);
        boolean changed = !latest.equals(reading);
        reading = latest;
        if (books.equals(saved) && !restart) {
            if (changed && recent.isEmpty() && !session.asking) showSuggestions();
            return;
        }
        boolean initial = saved == null;
        boolean removed = !initial && !books.containsAll(saved);
        boolean resume = restart;
        restart = false;
        saved = books;
        refreshMode();
        if (session.focus != null && saved.stream().noneMatch(book -> book.id.equals(session.focus))) {
            session.focus = null;
            reset();
            setResults(true);
            status.setText(R.string.ask_unavailable);
        } else if (session.submitted && (initial || removed || resume)) {
            if (saved.isEmpty()) {
                reset();
                setResults(false);
            } else if (initial && session.asking && session.answer != null
                    && saved.stream().map(book -> book.id).collect(java.util.stream.Collectors.toSet())
                    .containsAll(session.answer.books.keySet())) {
                setResults(true);
                showAnswer(session.answer);
            } else {
                int position = initial || pendingScroll > 0 ? pendingScroll : scroll.getScrollY();
                runSearch(session.draft.trim());
                pendingScroll = position;
            }
        } else if (removed && showingResults && !session.asking) {
            // Cancel leaves partial results on screen. Don't keep a removed source
            // in those rows, or silently restart a search the reader stopped.
            reset();
            status.setText(R.string.search_prompt);
        } else if (initial && session.focus != null) {
            setResults(true);
            setBusy(false);
            status.setText(R.string.ask_tip);
        } else if (showingResults) {
            // Newly verified books are available for the next query. Keep the current
            // result rows, focus, scroll and any ongoing work in place.
            setBusy(busy);
        }
    }

    void resize() {
        android.content.res.Configuration config = host.getResources().getConfiguration();
        boolean compact = config.screenHeightDp < 500;
        illustration.setVisibility(compact ? View.GONE : View.VISIBLE);
        hero.setPadding(0, compact ? 0 : dp(18), 0, dp(compact ? 12 : 22));
        headline.setTextSize(compact ? 26 : 35);
        if (saved == null) return;
        boolean narrow = config.screenWidthDp / config.fontScale < 310;
        input.setHint(narrow ? (session.asking ? R.string.ask_title : R.string.search)
                : session.asking ? R.string.find_ask_hint : saved.isEmpty() ? R.string.find_catalogue_hint : R.string.find_hint);
    }

    private void refreshMode() {
        boolean ask = session.asking;
        headline.setText(ask ? R.string.ask_title : R.string.find_offline);
        subtitle.setText(ask ? host.getString(R.string.find_ask_detail) : saved.isEmpty()
                ? host.getString(R.string.find_catalogue) : host.quantity(R.plurals.find_saved, saved.size()));
        resize();
        submit.setContentDescription(host.getString(ask ? R.string.ask_action : R.string.search));
        leading.removeAllViews();
        leading.addView(ui.icon(ask ? "chat" : "search", ui.muted, 21));
        int focused = modes.indexOfChild(modes.getFocusedChild());
        modes.removeAllViews();
        mode(false, "search", R.string.search);
        mode(true, "chat", R.string.ask_title);
        if (focused >= 0) modes.getChildAt(focused).requestFocus();
        showSuggestions();
    }

    private void mode(boolean ask, String icon, int label) {
        boolean on = session.asking == ask;
        int color = on ? ui.blue : ui.muted;
        LinearLayout button = ui.row();
        button.setMinimumWidth(dp(110));
        button.setGravity(Gravity.CENTER);
        button.setPaddingRelative(dp(10), dp(4), dp(10), dp(4));
        button.addView(ui.icon(icon, color, 17));
        TextView text = ui.text(host.getString(label), 14, color, true);
        text.setMaxLines(1);
        text.setAutoSizeTextTypeUniformWithConfiguration(dp(11), Math.max(dp(12), Math.round(text.getTextSize())),
                1, android.util.TypedValue.COMPLEX_UNIT_PX);
        text.setPaddingRelative(dp(7), 0, 0, 0);
        button.addView(text);
        ui.clickable(button, on ? (ui.dark ? 0xff3c5243 : ui.paper) : ui.soft, 25, v -> {
            if (on) return;
            home();
            session.asking = ask;
            input.setText("");
            refreshMode();
        });
        button.setSelected(on);
        if (on) button.setElevation(dp(1));
        ArkUi.group(button, host.getString(label));
        modes.addView(button, new LinearLayout.LayoutParams(-2, -2, 1));
    }

    private void showSuggestions() {
        suggestions.removeAllViews();
        if (session.asking) {
            if (saved.isEmpty()) {
                suggestions.addView(ui.text(host.getString(R.string.ask_empty), 14, ui.muted, false));
                browse();
            } else {
                LinearLayout row = section(R.string.find_questions);
                row.addView(ui.text(host.getString(R.string.ask_experimental), 12, ui.muted, false));
                for (String prompt : host.getResources().getStringArray(R.array.find_prompts)) suggest(prompt);
            }
            ui.add(suggestions, ui.text(host.getString(R.string.find_private), 12, ui.muted, false), 10);
            return;
        }
        if (!recent.isEmpty() || session.undo != null) {
            LinearLayout row = section(R.string.find_recent);
            TextView clear = ui.button(host.getString(recent.isEmpty() ? R.string.find_undo : R.string.clear), false, v -> {
                if (recent.isEmpty()) {
                    recent.addAll(session.undo);
                    session.undo = null;
                } else {
                    session.undo = new ArrayList<>(recent);
                    recent.clear();
                }
                saveRecent();
                showSuggestions();
            });
            clear.setPadding(0, 0, 0, 0);
            clear.setBackground(ui.ripple(ui.paper, 12));
            row.addView(clear);
            for (String text : recent) suggest(text);
        }
        if (recent.isEmpty()) {
            if (!saved.isEmpty()) host.addRecentReading(suggestions);
            browse();
        }
    }

    private void browse() {
        if (saved.isEmpty() && !session.asking && session.undo == null) section(R.string.start_library);
        TextView button = ui.button(host.getString(R.string.browse_books), false, v -> host.browseBooks(""));
        button.setBackground(ui.ripple(ui.soft, 14));
        ui.add(suggestions, button, 10);
        if (saved.isEmpty()) {
            ui.add(suggestions, ui.button(host.getString(R.string.browse_subjects), false, v -> host.openSubjects()), 4);
            ui.add(suggestions, ui.button(host.getString(R.string.import_drive), false,
                    v -> host.navigate(QuickNavigation.Item.IMPORT)), 2);
        }
    }

    private LinearLayout section(int title) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(dp(42));
        TextView text = ui.heading(host.getString(title), 17);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setLetterSpacing(-.02f);
        row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        suggestions.addView(row);
        return row;
    }

    private void suggest(String text) {
        if (suggestions.getChildCount() > 1) suggestions.addView(ui.divider());
        LinearLayout row = ui.row();
        row.setMinimumHeight(dp(49));
        row.addView(ui.icon(session.asking ? "chat" : "clock", ui.muted, 18));
        TextView label = ui.text(text, 15, ui.ink, false);
        label.setPaddingRelative(dp(13), dp(6), dp(8), dp(6));
        label.setMaxLines(session.asking ? 2 : 1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(ui.icon("out", ui.muted, 17));
        ui.clickable(row, ui.paper, 10, v -> {
            input.setText(text);
            input.setSelection(input.length());
            submit();
        });
        ArkUi.group(row, text);
        suggestions.addView(row);
    }

    private void saveRecent() {
        SharedPreferences.Editor edit = prefs.edit();
        if (recent.isEmpty()) edit.remove(RECENT);
        else edit.putString(RECENT, String.join("\n", recent));
        edit.apply();
    }

    private void focus() {
        input.requestFocus();
        input.post(() -> host.getSystemService(InputMethodManager.class).showSoftInput(input, 0));
    }

    void hideKeyboard() {
        input.clearFocus();
        host.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    private void submit() {
        String text = input.getText().toString().trim();
        if (text.isEmpty()) { focus(); return; }
        hideKeyboard();
        if (!session.asking) {
            String term = text.replace('\n', ' ').replace('\r', ' ');
            recent.removeIf(q -> q.equalsIgnoreCase(term));
            recent.add(0, term);
            if (recent.size() > LIMIT) recent.remove(LIMIT);
            session.undo = null;
            saveRecent();
            showSuggestions();
            if (saved.isEmpty()) { host.browseBooks(term); return; }
        }
        runSearch(text);
    }

    private void runSearch(String text) {
        reset();
        setResults(true);
        session.submitted = true;
        boolean ask = session.asking;
        String focus = session.focus;
        setBusy(true);
        status.setText(ask ? R.string.ask_searching : R.string.search_loading);
        work.start(request -> {
            try {
                if (ask) {
                    AskLibrary.Result answer = AskLibrary.search(host, text, focus, request::isCancelled);
                    request.post(() -> showAnswer(answer));
                } else library.search(host, request, text, this);
            } catch (RuntimeException | OutOfMemoryError | StackOverflowError e) {
                request.post(() -> { reset(); status.setText(ask ? R.string.ask_error : R.string.search_error); });
            }
        });
    }

    private void setResults(boolean show) {
        showingResults = show;
        host.resultsHeading(show, session.asking);
        suggestions.setVisibility(show ? View.GONE : View.VISIBLE);
        hero.setVisibility(show ? View.GONE : View.VISIBLE);
        results.setVisibility(show ? View.VISIBLE : View.GONE);
        scroll.scrollTo(0, 0);
    }

    private void setBusy(boolean value) {
        busy = value;
        cancel.setVisibility(value ? View.VISIBLE : View.GONE);
        scope.setEnabled(!value);
        scope.setVisibility(session.asking && (saved.size() > 1 || session.focus != null) ? View.VISIBLE : View.GONE);
        scope.setText(session.focus == null ? host.getString(R.string.ask_choose)
                : host.getString(R.string.ask_scope, BookCatalog.title(session.focus)));
    }

    private void reset() {
        work.cancel();
        opening.cancel();
        restart = false;
        session.submitted = false;
        session.answer = null;
        pendingScroll = 0;
        titleBooks.clear();
        titleRows.removeAllViews();
        matches.removeAllViews();
        setBusy(false);
    }

    boolean home() {
        if (!showingResults) return false;
        // The scope selector only exists in results. A fresh question must never
        // inherit an invisible single-book restriction.
        session.focus = null;
        reset();
        setResults(false);
        return true;
    }

    private void stop() {
        work.cancel();
        if (busy) {
            setBusy(false);
            session.submitted = false;
            pendingScroll = 0;
            status.setText(session.asking ? R.string.ask_stopped : R.string.search_stopped);
        }
    }

    void pause() {
        opening.cancel();
        work.cancel();
        // A lifecycle stop is not a tap on Cancel. Resume an interrupted submission
        // against the next inventory, even if Android recreates the activity first.
        restart = busy && session.submitted;
    }

    void save(Bundle state) {
        session.scrollY = pendingScroll > 0 ? pendingScroll : showingResults ? scroll.getScrollY() : 0;
        session.save(state);
    }

    boolean showingResults() { return showingResults; }

    private void restorePosition() {
        if (pendingScroll == 0) return;
        results.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                results.getViewTreeObserver().removeOnPreDrawListener(this);
                if (showingResults && !busy && pendingScroll > 0) {
                    scroll.scrollTo(0, pendingScroll);
                    pendingScroll = 0;
                }
                return true;
            }
        });
    }

    Session retain() { return session; }

    void close() {
        opening.cancel();
        work.cancel();
        worker.shutdownNow();
    }

    @Override public void titles(List<ModuleCatalog.Module> books) {
        if (books.isEmpty()) return;
        titleBooks.addAll(books);
        titleRows.removeAllViews();
        ui.add(titleRows, ui.heading(host.getString(R.string.my_books), 17), 12);
        for (int i = 0; i < Math.min(titleBooks.size(), 5); i++) {
            ModuleCatalog.Module book = titleBooks.get(i);
            result(titleRows, book.title(host), book.title(host), () -> host.openModule(book));
        }
        if (titleBooks.size() > 5) ui.add(titleRows, ui.button(host.getString(R.string.all_saved_books), false,
                v -> host.showBooks(new ArrayList<>(titleBooks))), 4);
    }

    @Override public void progress(int current, int count) {
        status.setText(host.getString(R.string.search_running, current, count));
    }

    @Override public void group(String book, String title, List<ZimSearch.Result> rows) {
        TextView heading = ui.heading(title, 13);
        heading.setTextColor(ui.blue);
        ui.add(matches, heading, 18);
        for (ZimSearch.Result row : rows) {
            result(matches, row.title, host.getString(R.string.open_result, row.title, title),
                    () -> open(() -> LibrarySearch.reader(host, book, row.path)));
        }
    }

    private void result(LinearLayout parent, String title, String description, Runnable open) {
        LinearLayout row = ui.row();
        TextView name = ui.text(title, 16, ui.ink, true);
        name.setPaddingRelative(0, dp(12), dp(8), dp(12));
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(ui.icon("next", ui.muted, 18));
        ui.clickable(row, ui.paper, 8, v -> open.run());
        ArkUi.group(row, description);
        parent.addView(row);
        parent.addView(ui.divider());
    }

    @Override public void finished(int articles, int archives, boolean unavailable) {
        setBusy(false);
        int titleCount = titleBooks.size();
        String summary = titleCount > 0 ? host.quantity(R.plurals.individual_books, titleCount) : "";
        if (articles > 0) {
            String inside = host.getString(R.string.search_summary, host.quantity(R.plurals.find_articles, articles),
                    host.quantity(R.plurals.archive_count_label, archives));
            summary = titleCount > 0 ? host.getString(R.string.details, summary, inside) : inside;
        }
        if (unavailable) {
            String warning = host.getString(R.string.ask_unavailable);
            summary = summary.isEmpty() ? warning : host.getString(R.string.details, summary, warning);
            host.requestSnapshot();
        }
        status.setText(summary.isEmpty() ? host.getString(R.string.find_no_matches) : summary);
        String query = session.draft.trim();
        ui.add(matches, ui.button(host.getString(R.string.find_more, query), false, v -> host.browseBooks(query)), 12);
        restorePosition();
    }

    private void chooseBook() {
        List<ModuleCatalog.Module> choices = new ArrayList<>(saved);
        choices.sort(java.util.Comparator.comparing(book -> book.title(host), String.CASE_INSENSITIVE_ORDER));
        List<String> paths = new ArrayList<>();
        for (ModuleCatalog.Module book : choices) paths.add(book.id);
        String[] labels = new String[paths.size() + 1];
        labels[0] = host.getString(R.string.ask_all);
        for (int i = 0; i < paths.size(); i++) labels[i + 1] = choices.get(i).title(host);
        host.showAlert(new AlertDialog.Builder(host).setTitle(R.string.ask_choose)
                .setSingleChoiceItems(labels, paths.indexOf(session.focus) + 1, (dialog, i) -> {
                    dialog.dismiss();
                    session.focus = i == 0 ? null : paths.get(i - 1);
                    if (input.length() > 0) submit();
                    else reset();
                }).setNegativeButton(R.string.cancel, null).create());
    }

    private void showAnswer(AskLibrary.Result answer) {
        session.answer = answer;
        setBusy(false);
        if (answer.error != 0) { pendingScroll = 0; status.setText(answer.error); return; }
        status.setText(answer.hits.isEmpty() ? R.string.ask_insufficient : R.string.ask_passages);
        if (answer.timedOut) ui.add(matches, ui.text(host.getString(R.string.ask_partial), 12, ui.muted, false), 6);
        ui.add(matches, ui.text(host.getString(R.string.ask_coverage, answer.articles, answer.pages), 12, ui.muted, false), 6);
        for (AskEvidence.Hit hit : answer.hits) {
            String source = host.getString(R.string.details, hit.title,
                    hit.page < 0 ? answer.books.get(hit.book) : host.getString(R.string.pdf_page, hit.page + 1));
            LinearLayout card = ui.column();
            card.setPadding(0, dp(16), 0, dp(16));
            card.addView(ui.text(source, 14, ui.blue, true));
            ui.add(card, ui.text(host.getString(R.string.highlight_quote, hit.quote), 16, ui.ink, false), 8);
            ui.clickable(card, ui.paper, 12, v -> open(() -> AskLibrary.reader(host, hit)));
            ArkUi.group(card, host.getString(R.string.ask_open, source) + ". " + hit.quote);
            matches.addView(card);
            matches.addView(ui.divider());
        }
        restorePosition();
    }

    private void open(java.util.function.Supplier<Intent> resolve) {
        opening.start(request -> {
            Intent reader = resolve.get();
            request.post(() -> {
                if (reader != null) host.startActivity(reader);
                else { host.toast(host.getString(R.string.ask_unavailable)); host.requestSnapshot(); }
            });
        });
    }
}
