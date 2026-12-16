package cc.esdy.ark;

import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cc.esdy.ark.ui.ArkUi;
import cc.esdy.ark.ui.BackCompat;

/** Offline practice. Only the explicit Open source action needs access to the library. */
public final class StudyActivity extends ArkActivity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LibrarySearchWork opening = new LibrarySearchWork(worker, task -> runOnUiThread(() -> {
        if (!isDestroyed() && !isFinishing()) task.run();
    }));
    private ArkUi ui;
    private LinearLayout root, toolbar;
    private AlertDialog dialog;
    private Bundle pending;
    private Map<String, String> snapshot;
    private StudyDeck deck;
    private LocalDate homeDay;
    private TextView sourceStatus;
    private ListView list;
    private int listPosition, listTop;

    private Bookmark source;
    private StudyCard original;
    private EditText question, answer;

    private ArrayList<String> round;
    private int position, score;
    private boolean quiz, revealed;
    private EditText reply;
    private String response;

    private final BroadcastReceiver clock = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { refreshDay(); }
    };

    static void createFrom(Context context, Bookmark mark) {
        context.startActivity(new Intent(context, StudyActivity.class)
                .putExtra("source", mark.key()).putExtra("label", mark.value(0)));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ArkUi(this);
        ui.applyWindow(this);
        root = ui.column();
        root.setBackgroundColor(ui.paper);
        root.setFocusableInTouchMode(true);
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            });
        } else ArkUi.edgeToEdge(root);
        setContentView(root);
        BackCompat.register(this, this::back);
        pending = state == null ? getIntent().getExtras() : state;
        screen(R.string.study);
        root.addView(new ProgressBar(this));
        worker.execute(() -> {
            Map<String, String> rows = StudyBackup.exportData(this);
            StudyDeck loaded;
            try {
                loaded = StudyDeck.read(rows);
            } catch (IOException damaged) {
                loaded = null;
            }
            StudyDeck result = loaded;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                snapshot = rows;
                deck = result;
                restoreScreen(pending);
                pending = null;
            });
        });
    }

    @Override protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(clock, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(clock, filter);
        if (snapshot != null && !snapshot.equals(StudyBackup.exportData(this))) stale();
        else refreshDay();
    }

    private void refreshDay() {
        if (homeDay != null && !homeDay.equals(LocalDate.now())) home();
    }

    @Override protected void onPause() {
        unregisterReceiver(clock);
        opening.cancel();
        if (sourceStatus != null) sourceStatus.setVisibility(View.GONE);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (dialog != null) dialog.dismiss();
        worker.shutdownNow();
        super.onDestroy();
    }

    private void rememberScroll() {
        if (list != null && list.getChildCount() > 0) {
            listPosition = list.getFirstVisiblePosition();
            listTop = list.getChildAt(0).getTop() - list.getPaddingTop();
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (pending != null) out.putAll(pending);
        rememberScroll();
        out.putInt("listPosition", listPosition);
        out.putInt("listTop", listTop);
        if (source != null) {
            out.putString("source", source.key());
            out.putString("label", source.value(0));
            if (original != null) {
                out.putString("id", original.id);
                out.putString("original", snapshot.get(original.id));
            }
            out.putString("question", question.getText().toString());
            out.putString("answer", answer.getText().toString());
        }
        if (round != null) {
            out.putStringArrayList("round", round);
            out.putInt("position", position);
            out.putInt("score", score);
            out.putBoolean("quiz", quiz);
            out.putBoolean("revealed", revealed);
            out.putString("response", reply == null ? response : reply.getText().toString());
        }
    }

    private void restoreScreen(Bundle state) {
        if (deck != null && state != null) {
            listPosition = state.getInt("listPosition");
            listTop = state.getInt("listTop");
            if (state.containsKey("source")) {
                String id = state.getString("id");
                StudyCard card = deck.cards.get(id);
                // A recreated editor must not rebase its old draft onto a newly restored card.
                if (id != null && (card == null || !snapshot.get(id).equals(state.getString("original")))) {
                    stale();
                    return;
                }
                List<Bookmark> marks = Bookmark.read(Collections.singletonMap(state.getString("source"), state.getString("label")));
                if (!marks.isEmpty() && (id == null || card != null && card.source.key().equals(marks.get(0).key()))) {
                    edit(marks.get(0), card, state);
                    return;
                }
            }
            ArrayList<String> ids = state.getStringArrayList("round");
            if (ids != null && deck.cards.keySet().containsAll(ids)) {
                round = ids;
                position = state.getInt("position");
                score = state.getInt("score");
                quiz = state.getBoolean("quiz");
                revealed = state.getBoolean("revealed");
                response = state.getString("response", "");
                practice();
                return;
            }
        }
        home();
    }

    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() { back(); }

    private void back() {
        if (source != null) {
            if (!question.getText().toString().equals(original == null ? "" : original.question)
                    || !answer.getText().toString().equals(original == null ? "" : original.answer)) {
                confirm(R.string.study_discard, R.string.study_discard_hint, this::home);
            } else home();
        } else if (round != null) home();
        else finish();
    }

    private void screen(int title) {
        opening.cancel();
        rememberScroll();
        list = null;
        homeDay = null;
        sourceStatus = null;
        reply = null;
        if (getCurrentFocus() instanceof EditText) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
        }
        root.removeAllViews();
        setTitle(title);
        toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(4), ui.dp(12), ui.dp(4));
        toolbar.addView(ui.iconButton("back", getString(R.string.back), v -> back()));
        TextView heading = ui.heading(getString(title), 17);
        heading.setPaddingRelative(ui.dp(8), 0, ui.dp(6), 0);
        toolbar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(toolbar);
        root.requestFocus();
    }

    private LinearLayout page() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(20), ui.dp(14), ui.dp(20), ui.dp(32));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        return body;
    }

    private TextView hint(String text) { return ui.text(text, 14, ui.muted, false); }

    private void home() {
        source = null;
        original = null;
        question = answer = null;
        round = null;
        response = null;
        screen(R.string.study);
        if (deck == null) {
            LinearLayout body = page();
            body.addView(hint(getString(R.string.study_damaged)));
            ui.add(body, ui.button(getString(R.string.study_delete_all), false, v -> deleteAll()), 14);
            return;
        }
        homeDay = LocalDate.now();
        toolbar.addView(ui.button(getString(R.string.study_add), false, v -> chooseSource()));
        toolbar.addView(ui.iconButton("settings", getString(R.string.study_settings), v -> settings()));
        List<StudyCard> cards = deck.ordered(homeDay);
        list = new ListView(this);
        list.setItemsCanFocus(true);
        list.setDivider(new ColorDrawable(ui.paper));
        list.setDividerHeight(ui.dp(8));
        list.setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(24));
        list.setClipToPadding(false);
        list.addHeaderView(summary(cards), null, false);
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return cards.size(); }
            @Override public StudyCard getItem(int i) { return cards.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View recycled, ViewGroup parent) {
                StudyCard card = getItem(i);
                LinearLayout row = (LinearLayout) recycled;
                if (row == null) {
                    row = ui.column();
                    row.setBackground(ui.bg(ui.card, 14, ui.line));
                    row.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14));
                    row.addView(ui.text("", 16, ui.ink, true));
                    ui.add(row, hint(""), 6);
                    for (int index = 0; index < 2; index++) {
                        TextView text = (TextView) row.getChildAt(index);
                        text.setMaxLines(2);
                        text.setEllipsize(TextUtils.TruncateAt.END);
                    }
                }
                String detail = getString(R.string.details, dueLabel(card), label(card.source));
                ((TextView) row.getChildAt(0)).setText(card.question);
                ((TextView) row.getChildAt(1)).setText(detail);
                ArkUi.group(row, getString(R.string.study_edit_label, card.question, detail));
                return row;
            }
        });
        list.setOnItemClickListener((parent, row, index, id) -> {
            StudyCard card = (StudyCard) parent.getItemAtPosition(index);
            if (card != null) edit(card.source, card, null);
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        if ((listPosition > 0 || listTop != 0) && listPosition <= cards.size())
            list.setSelectionFromTop(listPosition, listTop);
    }

    private LinearLayout summary(List<StudyCard> cards) {
        LinearLayout body = ui.column();
        int today = 0, due = 0;
        long reviews = 0, quizzes = 0, correct = 0;
        for (StudyCard card : cards) {
            if (card.studiedOn(homeDay)) today++;
            if (card.due(homeDay)) due++;
            reviews += card.reviews;
            quizzes += card.quizzes;
            correct += card.correct;
        }
        LinearLayout panel = ui.column();
        panel.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
        panel.setBackground(ui.bg(ui.soft, 16));
        String count = deck.goal == 0 ? quantity(R.plurals.study_today, today)
                : getString(R.string.study_progress, today, deck.goal);
        panel.addView(ui.heading(count, 19));
        if (deck.goal > 0) {
            ProgressBar progress = ui.progressBar(count);
            progress.setProgress(Math.min(100, 100 * today / deck.goal));
            ui.add(panel, progress, 8);
        }
        ui.add(panel, hint(getString(R.string.study_stats, reviews, correct, quizzes)), 8);
        ui.add(panel, ui.button(getString(R.string.study_goal), false, v -> goal()), 12);
        body.addView(panel);
        if (cards.isEmpty()) {
            ui.add(body, ui.heading(getString(R.string.study_empty), 18), 22);
            ui.add(body, hint(getString(R.string.study_intro)), 8);
            ui.add(body, ui.button(getString(R.string.study_choose), true, v -> chooseSource()), 16);
        } else {
            if (due > 0) {
                ui.add(body, ui.button(quantity(R.plurals.study_due, due), true, v -> start(false)), 14);
            } else {
                ui.add(body, ui.heading(getString(R.string.study_caught_up), 16), 16);
            }
            ui.add(body, ui.button(getString(R.string.study_quiz), false, v -> start(true)), 8);
            ui.add(body, hint(getString(R.string.study_round_hint, StudyDeck.ROUND)), 8);
            ui.add(body, ui.heading(quantity(R.plurals.study_cards, cards.size()), 18), 22);
        }
        return body;
    }

    private String dueLabel(StudyCard card) {
        LocalDate today = LocalDate.now();
        if (card.lastReview == null) return getString(R.string.study_new);
        if (card.due(today)) return getString(R.string.study_due_now);
        DateTimeFormatter format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                .withLocale(getResources().getConfiguration().getLocales().get(0));
        return getString(R.string.study_next_review, card.nextReview().format(format));
    }

    private String label(Bookmark mark) {
        String title = mark.archive.isEmpty() ? mark.title : getString(R.string.details, mark.title, mark.archive);
        return mark.page == Bookmark.ARTICLE ? title
                : getString(R.string.details, getString(R.string.bookmark_pdf_page, mark.page + 1), title);
    }

    private void chooseSource() {
        List<Bookmark> marks = Bookmarks.all(this);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(R.string.study_choose)
                .setNegativeButton(R.string.cancel, null);
        if (marks.isEmpty()) builder.setMessage(R.string.bookmarks_empty);
        else {
            String[] labels = new String[marks.size()];
            for (int i = 0; i < marks.size(); i++) labels[i] = label(marks.get(i));
            builder.setItems(labels, (d, i) -> edit(marks.get(i), null, null));
        }
        dialog = builder.show();
    }

    private void sourceLink(LinearLayout body, Bookmark mark) {
        TextView status = hint("");
        sourceStatus = status;
        status.setVisibility(View.GONE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        // An article title can give away the answer.
        String caption = round != null && !revealed ? getString(R.string.study_source_hint)
                : getString(R.string.study_source, label(mark));
        TextView open = ui.button(caption, false, v ->
                BookmarksActivity.openSource(this, mark, opening, message -> {
                    status.setText(message);
                    status.setVisibility(message == null ? View.GONE : View.VISIBLE);
                }));
        open.setMaxLines(3);
        open.setEllipsize(TextUtils.TruncateAt.END);
        ui.add(body, open, 14);
        ui.add(body, status, 8);
    }

    private EditText field(LinearLayout body, int title, String value) {
        TextView label = ui.heading(getString(title), 15);
        ui.add(body, label, 16);
        EditText input = new EditText(this);
        input.setId(View.generateViewId());
        input.setSaveEnabled(false); // Saved explicitly with the matching card ID.
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setMinLines(2);
        input.setMinHeight(ui.dp(56));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(StudyCard.MAX_TEXT)});
        input.setHint(getString(R.string.study_text_hint, StudyCard.MAX_TEXT));
        input.setText(value);
        label.setLabelFor(input.getId());
        body.addView(input);
        return input;
    }

    private boolean valid(EditText input) {
        if (StudyCard.validText(input.getText().toString())) return true;
        input.requestFocus();
        input.setError(getString(R.string.study_text_required, StudyCard.MAX_TEXT));
        return false;
    }

    private void edit(Bookmark mark, StudyCard card, Bundle draft) {
        source = mark;
        original = card;
        screen(card == null ? R.string.study_add : R.string.study_edit);
        toolbar.addView(ui.button(getString(R.string.save), true, v -> saveCard()));
        LinearLayout body = page();
        sourceLink(body, mark);
        question = field(body, R.string.study_question, card == null ? "" : card.question);
        answer = field(body, R.string.study_answer, card == null ? "" : card.answer);
        if (draft != null && draft.containsKey("question")) {
            question.setText(draft.getString("question"));
            answer.setText(draft.getString("answer"));
        }
        if (card == null) {
            List<String> saved = new ArrayList<>();
            String note = Bookmarks.note(this, mark);
            if (!note.isEmpty()) saved.add(note);
            for (Highlight hit : Bookmarks.highlights(this, mark)) saved.add(hit.text);
            if (!saved.isEmpty()) {
                ui.add(body, ui.button(getString(R.string.study_use_saved), false, v ->
                        dialog = new AlertDialog.Builder(this).setTitle(R.string.study_replace_answer)
                                .setItems(saved.toArray(new String[0]), (d, index) -> answer.setText(saved.get(index)))
                                .setNegativeButton(R.string.cancel, null).show()), 10);
            }
        } else {
            ui.add(body, ui.heading(dueLabel(card), 15), 18);
            ui.add(body, hint(getString(R.string.study_stats, card.reviews, card.correct, card.quizzes)), 6);
            ui.add(body, ui.button(getString(R.string.study_delete), false, v ->
                    confirm(R.string.study_delete, R.string.study_delete_hint, () -> remove(card))), 16);
        }
        ui.add(body, hint(getString(R.string.study_private)), 16);
    }

    private void saveCard() {
        if (!valid(question) || !valid(answer)) return;
        String front = question.getText().toString(), back = answer.getText().toString();
        StudyCard card = original == null ? StudyCard.create(source, front, back) : original.edit(front, back);
        if (put(card)) {
            Toast.makeText(this, R.string.study_saved, Toast.LENGTH_SHORT).show();
            home();
        }
    }

    private void start(boolean test) {
        quiz = test;
        round = deck.round(LocalDate.now(), quiz);
        if (round.isEmpty()) { home(); return; }
        position = score = 0;
        revealed = false;
        response = "";
        practice();
    }

    private void practice() {
        screen(quiz ? R.string.study_quiz : R.string.study_review);
        LinearLayout body = page();
        if (position >= round.size()) {
            body.addView(ui.heading(getString(R.string.study_complete), 22));
            ui.add(body, ui.heading(getString(quiz ? R.string.study_result : R.string.study_recalled, score, position), 18), 12);
            ui.add(body, ui.button(getString(R.string.study_return), true, v -> home()), 20);
            if (quiz) ui.add(body, ui.button(getString(R.string.study_quiz_again), false, v -> start(true)), 8);
            return;
        }
        StudyCard card = deck.cards.get(round.get(position));
        body.addView(hint(getString(R.string.study_position, position + 1, round.size())));
        ui.add(body, ui.heading(card.question, 21), 14);
        if (revealed) {
            if (quiz) {
                boolean correct = card.matches(response);
                ui.add(body, ui.heading(getString(correct ? R.string.study_correct : R.string.study_incorrect), 17), 20);
                if (!correct) ui.add(body, hint(getString(R.string.study_your_answer, response)), 6);
            }
            ui.add(body, hint(getString(R.string.study_answer)), 18);
            ui.add(body, ui.text(card.answer, 18, ui.ink, false), 6);
            if (quiz) ui.add(body, ui.button(getString(R.string.next), true, v -> advance()), 18);
            else {
                ui.add(body, ui.button(quantity(R.plurals.study_remembered, card.nextInterval()), true,
                        v -> rate(card, true)), 18);
                ui.add(body, ui.button(getString(R.string.study_again), false, v -> rate(card, false)), 8);
            }
        } else if (quiz) {
            reply = field(body, R.string.study_response, response);
            ui.add(body, hint(getString(R.string.study_matching)), 8);
            ui.add(body, ui.button(getString(R.string.study_check), true, v -> {
                if (!valid(reply)) return;
                response = reply.getText().toString();
                if (!put(card.quiz(LocalDate.now(), response))) return;
                if (card.matches(response)) score++;
                revealed = true;
                practice();
            }), 14);
        } else {
            ui.add(body, ui.button(getString(R.string.study_reveal), true, v -> {
                revealed = true;
                practice();
            }), 18);
        }
        sourceLink(body, card.source);
    }

    private void rate(StudyCard card, boolean remembered) {
        LocalDate day = LocalDate.now();
        if (!card.due(day)) { home(); return; } // The clock changed while this card was open.
        if (!put(card.review(day, remembered))) return;
        if (remembered) score++;
        advance();
    }

    private void advance() {
        position++;
        revealed = false;
        response = "";
        practice();
    }

    private void settings() {
        String[] actions = {getString(R.string.study_goal), getString(R.string.study_reset),
                getString(R.string.study_delete_all)};
        dialog = new AlertDialog.Builder(this).setTitle(R.string.study_settings)
                .setItems(actions, (d, i) -> {
                    if (i == 0) goal();
                    else if (i == 1) confirm(R.string.study_reset, R.string.study_reset_hint, this::reset);
                    else deleteAll();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void goal() {
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(22), ui.dp(12), ui.dp(22), 0);
        TextView label = hint(getString(R.string.study_goal_hint, StudyDeck.MAX_GOAL));
        body.addView(label);
        EditText input = new EditText(this);
        input.setId(View.generateViewId());
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setMinHeight(ui.dp(48));
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(Integer.toString(deck.goal));
        input.setSelectAllOnFocus(true);
        label.setLabelFor(input.getId());
        body.addView(input);
        dialog = new AlertDialog.Builder(this).setTitle(R.string.study_goal).setView(body)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.save, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int value = -1;
            try { value = Integer.parseInt(input.getText().toString().trim()); }
            catch (NumberFormatException ignored) { /* Show the valid range below. */ }
            if (value < 0 || value > StudyDeck.MAX_GOAL) {
                input.setError(getString(R.string.study_goal_range, StudyDeck.MAX_GOAL));
                return;
            }
            Map<String, String> rows = new HashMap<>(snapshot);
            rows.put(StudyDeck.GOAL, Integer.toString(value));
            if (save(rows)) {
                deck.goal = value;
                dialog.dismiss();
                home();
            }
        });
    }

    private void confirm(int action, int hint, Runnable confirmed) {
        opening.cancel();
        dialog = new AlertDialog.Builder(this).setTitle(action).setMessage(hint)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(action, (d, w) -> confirmed.run()).show();
    }

    private boolean put(StudyCard card) {
        Map<String, String> rows = new HashMap<>(snapshot);
        rows.put(card.id, card.value());
        if (!save(rows)) return false;
        deck.cards.put(card.id, card);
        return true;
    }

    private void remove(StudyCard card) {
        Map<String, String> rows = new HashMap<>(snapshot);
        rows.remove(card.id);
        if (save(rows)) {
            deck.cards.remove(card.id);
            home();
        }
    }

    private void reset() {
        Map<String, String> rows = new HashMap<>(snapshot);
        for (StudyCard card : deck.cards.values()) rows.put(card.id, card.reset().value());
        if (save(rows)) {
            deck.cards.replaceAll((id, card) -> card.reset());
            home();
        }
    }

    private void deleteAll() {
        confirm(R.string.study_delete_all, R.string.study_delete_all_hint, () -> {
            if (save(Collections.emptyMap())) finish();
        });
    }

    private boolean save(Map<String, String> rows) {
        if (!StudyDeck.fits(rows)) {
            Toast.makeText(this, R.string.study_full, Toast.LENGTH_LONG).show();
            return false;
        }
        if (!StudyBackup.update(this, snapshot, rows)) {
            stale();
            return false;
        }
        snapshot = rows;
        return true;
    }

    private void stale() {
        Toast.makeText(this, R.string.study_changed, Toast.LENGTH_LONG).show();
        finish();
    }
}
