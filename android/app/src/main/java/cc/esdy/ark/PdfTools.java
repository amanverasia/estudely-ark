package cc.esdy.ark;

import android.app.AlertDialog;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.BackgroundColorSpan;
import android.view.ActionMode;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import com.tom_roush.pdfbox.pdmodel.PDDocument;

import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntConsumer;

import cc.esdy.ark.ui.ArkUi;

/** Activity-scoped PDF controls. A slow text extraction never blocks the page renderer. */
final class PdfTools {
    private final PdfActivity activity;
    private final ArkUi ui;
    private final File file;
    private final int pages;
    private final IntConsumer jump;
    private final Bookmark source;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AlertDialog dialog;
    private AlertDialog loadingVoice;

    PdfTools(PdfActivity activity, ArkUi ui, File file, int pages, IntConsumer jump, Bookmark source) {
        this.activity = activity;
        this.ui = ui;
        this.file = file;
        this.pages = pages;
        this.jump = jump;
        this.source = source;
    }

    void goToPage(int current) {
        EditText number = new EditText(activity);
        number.setInputType(InputType.TYPE_CLASS_NUMBER);
        number.setImeOptions(EditorInfo.IME_ACTION_GO);
        String hint = activity.getString(R.string.pdf_range, pages);
        number.setHint(hint);
        number.setText(activity.getString(R.string.number, current + 1));
        number.setSelectAllOnFocus(true);
        AlertDialog prompt = new AlertDialog.Builder(activity).setTitle(R.string.pdf_jump)
                .setMessage(hint).setView(number).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.pdf_go, null).show();
        dialog = prompt;
        number.requestFocus();
        prompt.setOnDismissListener(d -> { if (dialog == prompt) dialog = null; });
        View go = prompt.getButton(AlertDialog.BUTTON_POSITIVE);
        go.setOnClickListener(v -> {
            int target = 0;
            try { target = Integer.parseInt(number.getText().toString().trim()); }
            catch (NumberFormatException ignored) {}
            if (target < 1 || target > pages) { number.setError(hint); return; }
            prompt.dismiss();
            jump.accept(target - 1);
        });
        number.setOnEditorActionListener((v, id, event) -> go.performClick());
    }

    void outline() { read(-1, false); }
    void text(int page) { if (page >= 0 && page < pages) read(page, false); }
    void listen(int page) { if (page >= 0 && page < pages) read(page, true); }

    void cancelListen() {
        if (loadingVoice != null) loadingVoice.dismiss();
    }

    private void read(int page, boolean listen) {
        FrameLayout body = new FrameLayout(activity);
        body.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(8));
        TextView message = ui.text(activity.getString(R.string.pdf_loading), 15, ui.ink, false);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(message);
        String title = page < 0 ? activity.getString(R.string.pdf_outline) : activity.getString(R.string.pdf_page, page + 1);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(title).setView(body)
                .setNegativeButton(R.string.close, null);
        if (page >= 0 && !listen) builder.setNeutralButton(R.string.voice_page, null);
        AlertDialog sheet = builder.show();
        if (listen) loadingVoice = sheet;
        else if (page >= 0) sheet.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(View.GONE);
        dialog = sheet;
        Future<?> task = worker.submit(() -> {
            Runnable show;
            try (PDDocument document = PdfReading.open(activity, file)) {
                if (page < 0) {
                    List<PdfReading.Chapter> chapters = PdfReading.outline(document);
                    show = () -> {
                        if (chapters.isEmpty()) message.setText(R.string.pdf_no_outline);
                        else showChapters(sheet, body, chapters);
                    };
                } else {
                    String text = PdfReading.text(document, page);
                    String language = document.getDocumentCatalog().getLanguage();
                    show = () -> {
                        if (text.isEmpty()) { message.setText(R.string.pdf_no_text); return; }
                        Runnable play = () -> {
                            sheet.dismiss();
                            activity.speakPage(page, language, text);
                        };
                        if (listen) { play.run(); return; }
                        View aloud = sheet.getButton(AlertDialog.BUTTON_NEUTRAL);
                        aloud.setOnClickListener(v -> play.run());
                        aloud.setVisibility(View.VISIBLE);
                        ScrollView scroll = new ScrollView(activity);
                        body.removeAllViews();
                        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
                        message.setTextIsSelectable(true);
                        if (source == null) message.setText(text);
                        else selectableText(message, source.atPage(page), text);
                        scroll.addView(message);
                        body.addView(scroll);
                    };
                }
            } catch (InterruptedException ignored) {
                return;
            } catch (Exception | OutOfMemoryError | StackOverflowError e) {
                android.util.Log.w("EstudelyArk", "PDF structure read failed", e);
                show = () -> message.setText(R.string.pdf_error);
            }
            Runnable result = show;
            activity.runOnUiThread(() -> {
                if (sheet.isShowing() && !activity.isDestroyed() && !activity.isFinishing()) result.run();
            });
        });
        sheet.setOnDismissListener(d -> {
            task.cancel(true);
            if (dialog == sheet) dialog = null;
            if (loadingVoice == sheet) loadingVoice = null;
        });
    }

    /** Highlights live in the extracted text, never in the signed PDF or on its rendered bitmap. */
    private void selectableText(TextView view, Bookmark mark, String text) {
        SpannableString page = new SpannableString(text);
        for (Highlight hit : Bookmarks.highlights(activity, mark)) {
            if (hit.matches(text)) paint(page, hit.start, hit.start + hit.text.length());
        }
        view.setText(page, TextView.BufferType.SPANNABLE);
        view.setCustomSelectionActionModeCallback(new ActionMode.Callback() {
            @Override public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                menu.add(Menu.NONE, R.string.highlight, 0, R.string.highlight)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
                return true;
            }

            @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                if (item.getItemId() != R.string.highlight) return false;
                int start = Math.min(view.getSelectionStart(), view.getSelectionEnd());
                int end = Math.max(view.getSelectionStart(), view.getSelectionEnd());
                if (start >= 0 && end > start && end <= text.length()
                        && Bookmarks.highlight(activity, mark, start, text.substring(start, end))) {
                    paint((Spannable) view.getText(), start, end);
                }
                mode.finish();
                return true;
            }

            @Override public boolean onPrepareActionMode(ActionMode mode, Menu menu) { return false; }
            @Override public void onDestroyActionMode(ActionMode mode) {}
        });
    }

    private void paint(Spannable page, int start, int end) {
        page.setSpan(new BackgroundColorSpan(ui.dark ? 0xff69551c : 0xffffe58d), start, end,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void showChapters(AlertDialog sheet, FrameLayout body, List<PdfReading.Chapter> chapters) {
        ListView list = new ListView(activity);
        ArrayAdapter<String> labels = new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1);
        for (PdfReading.Chapter chapter : chapters) {
            String indent = "\u2003\u2003\u2003\u2003".substring(0, Math.min(4, chapter.depth));
            labels.add(indent + activity.getString(R.string.pdf_chapter, chapter.title, chapter.page + 1));
        }
        list.setAdapter(labels);
        list.setOnItemClickListener((parent, row, index, id) -> {
            sheet.dismiss();
            jump.accept(chapters.get(index).page);
        });
        body.removeAllViews();
        body.addView(list);
    }

    void close() {
        if (dialog != null) dialog.dismiss();
        worker.shutdownNow();
    }
}
