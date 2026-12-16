package cc.esdy.ark;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import cc.esdy.ark.ui.ArkUi;

/** Changes in the editor are a draft until Save, including removal of individual passages. */
final class BookmarkEditor {
    private BookmarkEditor() {}

    private static EditText field(ArkUi ui, int hint, boolean multiline) {
        EditText input = new EditText(ui.context);
        input.setHint(hint);
        input.setId(View.generateViewId());
        input.setMinHeight(ui.dp(48));
        input.setTextSize(15);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(multiline ? Bookmarks.MAX_NOTE : Bookmarks.MAX_NAME)});
        return input;
    }

    static AlertDialog nameList(Activity owner, ArkUi ui, String previous, Consumer<String> changed) {
        Bookmarks.ListDraft draft = Bookmarks.listDraft(owner, previous);
        EditText name = field(ui, R.string.list_name, false);
        name.setText(previous);
        name.setSelectAllOnFocus(true);
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0);
        content.addView(name);
        AlertDialog.Builder builder = new AlertDialog.Builder(owner)
                .setTitle(previous == null ? R.string.list_new : R.string.list_edit)
                .setView(content).setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.save, null);
        if (previous != null) {
            ui.add(content, ui.text(owner.getString(R.string.list_delete_hint), 13, ui.muted, false), 8);
            builder.setNeutralButton(R.string.list_delete, (d, w) -> {
                if (Bookmarks.saveList(owner, draft, null) == Bookmarks.Change.CHANGED)
                    Toast.makeText(owner, R.string.bookmark_changed, Toast.LENGTH_LONG).show();
                changed.accept(null);
            });
        }
        AlertDialog dialog = builder.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = name.getText().toString().trim();
            Bookmarks.Change result = Bookmarks.saveList(owner, draft, value);
            if (result == Bookmarks.Change.CHANGED) {
                name.requestFocus();
                name.setError(owner.getString(R.string.bookmark_changed));
                changed.accept(null);
                return;
            }
            if (result != Bookmarks.Change.SAVED) {
                name.requestFocus();
                name.setError(owner.getString(result.message));
                return;
            }
            dialog.dismiss();
            changed.accept(value);
        });
        return dialog;
    }

    static AlertDialog edit(Activity owner, ArkUi ui, Bookmark mark, Runnable changed) {
        Bookmarks.Draft draft = Bookmarks.draft(owner, mark);
        ScrollView scroll = new ScrollView(owner);
        scroll.setFocusableInTouchMode(true);
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(8));
        scroll.addView(content);
        TextView title = ui.heading(mark.title, 16);
        content.addView(title);
        String source = mark.page == Bookmark.ARTICLE ? mark.archive : owner.getString(R.string.bookmark_pdf_page, mark.page + 1);
        ui.add(content, ui.text(source, 13, ui.muted, false), 5);
        ui.add(content, ui.button(owner.getString(R.string.study_make), false,
                v -> StudyActivity.createFrom(owner, mark)), 8);
        TextView label = ui.heading(owner.getString(R.string.bookmark_note), 14);
        ui.add(content, label, 16);
        EditText note = field(ui, R.string.bookmark_note_hint, true);
        note.setText(draft.note);
        label.setLabelFor(note.getId());
        content.addView(note);

        Set<String> selected = new HashSet<>(draft.selected);
        ui.add(content, ui.heading(owner.getString(R.string.reading_lists), 14), 16);
        for (String name : draft.names) {
            check(ui, content, name, selected.contains(name), checked -> {
                if (checked) selected.add(name); else selected.remove(name);
            });
        }
        EditText create = field(ui, R.string.list_add_new, false);
        content.addView(create);
        Set<String> removed = new HashSet<>();
        List<Highlight> hits = Highlight.read(draft.hits);
        ui.add(content, ui.heading(owner.getString(R.string.highlights), 14), 16);
        ui.add(content, ui.text(owner.getString(hits.isEmpty() ? R.string.highlight_hint : R.string.highlight_keep),
                13, ui.muted, false), 6);
        for (Highlight hit : hits) {
            check(ui, content, hit.text, true, checked -> {
                if (checked) removed.remove(hit.encoded()); else removed.add(hit.encoded());
            });
        }
        scroll.requestFocus();
        AlertDialog dialog = new AlertDialog.Builder(owner).setTitle(R.string.bookmark_details).setView(scroll)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.save, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Bookmarks.Change result = Bookmarks.save(owner, draft, note.getText().toString(), selected,
                    create.getText().toString().trim(), removed);
            if (result == Bookmarks.Change.CHANGED) {
                // Keep the draft open so the user can copy their text before reopening.
                note.requestFocus();
                note.setError(owner.getString(R.string.bookmark_changed));
                changed.run();
                return;
            }
            if (result != Bookmarks.Change.SAVED) {
                EditText field = result == Bookmarks.Change.INVALID || result == Bookmarks.Change.LISTS_FULL
                        || result == Bookmarks.Change.MEMBERS_FULL ? create : note;
                field.requestFocus();
                field.setError(owner.getString(result.message));
                return;
            }
            dialog.dismiss();
            changed.run();
        });
        return dialog;
    }

    private static void check(ArkUi ui, LinearLayout content, String text, boolean checked, Consumer<Boolean> change) {
        CheckBox box = new CheckBox(ui.context);
        box.setText(text);
        box.setChecked(checked);
        box.setMinHeight(ui.dp(48));
        box.setOnCheckedChangeListener((v, on) -> change.accept(on));
        content.addView(box);
    }
}
