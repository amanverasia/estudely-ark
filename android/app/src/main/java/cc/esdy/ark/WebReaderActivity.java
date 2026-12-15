package cc.esdy.ark;

import android.view.ViewGroup;
import android.webkit.WebView;

/** Shared lifecycle for the offline map and archive WebViews. */
abstract class WebReaderActivity extends ArkActivity {
    protected WebView web;
    // WebView timers are process-wide. Another reader may still be resumed in multi-window mode.
    // All transitions happen on the main thread.
    private static int resumedReaders;

    @Override protected void onResume() {
        super.onResume();
        if (web != null) {
            if (++resumedReaders == 1) web.resumeTimers();
            web.onResume();
        }
    }

    @Override protected void onPause() {
        if (web != null) {
            web.onPause();
            if (--resumedReaders == 0) web.pauseTimers();
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (web != null) {
            if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
            web.stopLoading();
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
