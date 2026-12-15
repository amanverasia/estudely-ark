package cc.esdy.ark;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cc.esdy.ark.ui.ArkUi;

/** Experimental, foreground-only question answering from short passages in saved books. */
public final class AskActivity extends ArkActivity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LibrarySearchWork work = new LibrarySearchWork(worker, callback -> runOnUiThread(() -> {
        if (!isFinishing() && !isDestroyed()) callback.run();
    }));
    private ArkUi ui;
    private EditText question;
    private TextView action, status, scope;
    private LinearLayout cards;
    private AlertDialog picker;
    private boolean searching;
    private Session session;

    // Retain across rotation without writing the question, sources or results to saved state or history.
    private static final class Session {
        String draft = "", focus;
        Map<String, String> books = Collections.emptyMap();
        AskLibrary.Result result;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        session = (Session) getLastNonConfigurationInstance();
        if (session == null) session = new Session();
        ui = new ArkUi(this);
        ui.applyWindow(this);
        setTitle(R.string.ask_title);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        root.setFocusableInTouchMode(true);
        ArkUi.edgeToEdge(root);
        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(4), ui.dp(20), ui.dp(4));
        toolbar.addView(ui.iconButton("back", getString(R.string.to_library), v -> finish()));
        TextView title = ui.heading(getString(R.string.ask_title), 17);
        title.setPaddingRelative(ui.dp(6), 0, ui.dp(6), 0);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView label = ui.text(getString(R.string.ask_experimental), 12, ui.blue, true);
        label.setBackground(ui.bg(ui.soft, 8));
        label.setPadding(ui.dp(9), ui.dp(6), ui.dp(9), ui.dp(6));
        toolbar.addView(label);
        root.addView(toolbar);

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(32));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        body.addView(ui.text(getString(R.string.ask_intro), 14, ui.muted, false));
        question = new EditText(this);
        question.setSingleLine(true);
        question.setHint(R.string.ask_hint);
        question.setContentDescription(getString(R.string.ask_hint));
        question.setTextColor(ui.ink);
        question.setHintTextColor(ui.muted);
        question.setTextSize(16);
        question.setBackground(ui.bg(ui.card, 12, ui.line));
        question.setPadding(ui.dp(14), ui.dp(13), ui.dp(14), ui.dp(13));
        question.setMinHeight(ui.dp(52));
        question.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        question.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        question.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        question.setSaveEnabled(false);
        question.setFilters(new InputFilter[]{new InputFilter.LengthFilter(AskEvidence.MAX_QUESTION)});
        question.setText(session.draft);
        question.setSelection(question.length());
        question.setOnEditorActionListener((v, id, event) -> { ask(); return true; });
        question.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { reset(); }
        });
        ui.add(body, question, 16);
        scope = ui.button("", false, v -> chooseBook());
        ui.add(body, scope, 6);
        showScope();
        action = ui.button(getString(R.string.ask_action), true, v -> {
            if (searching) stop();
            else ask();
        });
        ui.add(body, action, 8);
        status = ui.text(getString(R.string.ask_tip), 14, ui.ink, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(body, status, 16);
        cards = ui.column();
        body.addView(cards);
        setContentView(root);
        if (session.result != null) show(session.result);
    }

    private void showScope() {
        scope.setVisibility(session.books.size() > 1 ? View.VISIBLE : View.GONE);
        scope.setText(session.focus == null ? getString(R.string.ask_choose)
                : getString(R.string.ask_scope, session.books.get(session.focus)));
    }

    private void chooseBook() {
        List<String> paths = new ArrayList<>(session.books.keySet());
        paths.sort((a, b) -> session.books.get(a).compareToIgnoreCase(session.books.get(b)));
        String[] labels = new String[paths.size() + 1];
        labels[0] = getString(R.string.ask_all);
        for (int i = 0; i < paths.size(); i++) labels[i + 1] = session.books.get(paths.get(i));
        picker = new AlertDialog.Builder(this).setTitle(R.string.ask_choose)
                .setSingleChoiceItems(labels, paths.indexOf(session.focus) + 1, (dialog, i) -> {
                    dialog.dismiss();
                    session.focus = i == 0 ? null : paths.get(i - 1);
                    showScope();
                    reset();
                    if (question.length() > 0) ask();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void ask() {
        reset();
        String text = question.getText().toString().trim();
        if (text.isEmpty()) { status.setText(R.string.ask_prompt); return; }
        question.clearFocus();
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(question.getWindowToken(), 0);
        searching = true;
        action.setText(R.string.cancel);
        scope.setEnabled(false);
        status.setText(R.string.ask_searching);
        String focus = session.focus;
        work.start(request -> {
            try {
                AskLibrary.Result result = AskLibrary.search(this, text, focus, request::isCancelled);
                request.post(() -> show(result));
            } catch (RuntimeException | OutOfMemoryError | StackOverflowError e) {
                request.post(() -> { reset(); status.setText(R.string.ask_error); });
            }
        });
    }

    private void show(AskLibrary.Result result) {
        searching = false;
        action.setText(R.string.ask_action);
        scope.setEnabled(true);
        session.result = result;
        if (!result.books.isEmpty() || result.error == R.string.ask_empty) {
            session.books = result.books;
            if (!session.books.containsKey(session.focus)) session.focus = null;
            showScope();
        }
        if (result.error != 0) { status.setText(result.error); return; }
        status.setText(result.hits.isEmpty() ? R.string.ask_insufficient : R.string.ask_passages);
        ui.add(cards, ui.text(getString(R.string.ask_coverage, result.articles, result.pages), 12, ui.muted, false), 6);
        for (AskEvidence.Hit hit : result.hits) {
            LinearLayout card = ui.column();
            card.setPadding(ui.dp(15), ui.dp(15), ui.dp(15), ui.dp(8));
            card.setBackground(ui.bg(ui.card, 14, ui.line));
            card.addView(ui.text(getString(R.string.highlight_quote, hit.quote), 16, ui.ink, false));
            String source = hit.page < 0 ? getString(R.string.details, hit.title, result.books.get(hit.book))
                    : getString(R.string.details, hit.title, getString(R.string.pdf_page, hit.page + 1));
            TextView citation = ui.button(source, false, v -> open(hit));
            citation.setContentDescription(getString(R.string.ask_open, source));
            ui.add(card, citation, 6);
            ui.add(cards, card, 12);
        }
    }

    private void open(AskEvidence.Hit hit) {
        work.start(request -> {
            Intent reader = AskLibrary.reader(this, hit);
            request.post(() -> {
                if (reader != null) startActivity(reader);
                else { reset(); status.setText(R.string.ask_unavailable); }
            });
        });
    }

    private void reset() {
        work.cancel();
        searching = false;
        session.result = null;
        cards.removeAllViews();
        scope.setEnabled(true);
        action.setText(R.string.ask_action);
        status.setText(R.string.ask_tip);
    }

    private void stop() {
        work.cancel();
        if (searching) {
            reset();
            status.setText(R.string.ask_stopped);
        }
    }

    @Override public Object onRetainNonConfigurationInstance() {
        session.draft = question.getText().toString();
        return session;
    }

    @Override protected void onStop() {
        stop();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (picker != null) picker.dismiss();
        work.cancel();
        worker.shutdownNow();
        super.onDestroy();
    }
}
