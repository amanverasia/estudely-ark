package cc.esdy.ark;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.widget.LinearLayout;

import cc.esdy.ark.ui.ArkUi;

/** Base for every screen: applies the theme chosen in settings (System, Light or Dark) on all Android versions. */
public abstract class ArkActivity extends Activity {
    private static final String KEEP_PARENT = "keepReaderParent";
    private static final int PICK_BOOKMARK = 81;
    QuickNavigation navigation;
    private String appliedTheme;

    @Override protected void attachBaseContext(Context base) {
        appliedTheme = AppSettings.theme(base);
        super.attachBaseContext(AppSettings.apply(base));
    }

    void addNavigation(LinearLayout root, ArkUi ui, QuickNavigation.Item tab) {
        navigation = new QuickNavigation(this, ui, root, tab);
    }

    /** Preserve the return path to an editor or cart, including nested PDFs and bookmark jumps. */
    boolean keepParent() {
        return this instanceof StudyActivity || this instanceof BookCatalogActivity
                || getIntent().getBooleanExtra(KEEP_PARENT, false);
    }

    void openReader(Intent reader) {
        if (keepParent()) reader.putExtra(KEEP_PARENT, true);
        startActivity(reader);
    }

    void openBookmarks() {
        Intent intent = new Intent(this, BookmarksActivity.class);
        if (this instanceof ZimActivity || this instanceof PdfActivity) startActivityForResult(intent, PICK_BOOKMARK);
        else startActivity(intent);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_BOOKMARK && result == RESULT_OK && data != null && data.hasExtra("path")) {
            // Replace only after a bookmark resolves. Cancelling leaves the live reader untouched.
            Class<?> reader = data.hasExtra(PdfActivity.BOOKMARK_PAGE) ? PdfActivity.class : ZimActivity.class;
            openReader(new Intent(this, reader).putExtras(data.getExtras()));
            finish();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (!appliedTheme.equals(AppSettings.theme(this)) && !isFinishing()) {
            recreate();
            return;
        }
        if (navigation != null) navigation.resume();
    }

    @Override protected void onPause() {
        if (navigation != null) navigation.pause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (navigation != null) navigation.dismiss();
        super.onDestroy();
    }

    String quantity(int resource, long count) {
        return getResources().getQuantityString(resource, (int) Math.min(count, Integer.MAX_VALUE), count);
    }
}
