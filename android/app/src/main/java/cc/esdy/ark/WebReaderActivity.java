package cc.esdy.ark;

import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.TextView;
import android.widget.Toast;

import cc.esdy.ark.ui.ArkUi;

/** Shared lifecycle for the offline map and archive WebViews. */
abstract class WebReaderActivity extends ArkActivity {
    protected ArkUi ui;
    protected WebView web;
    // WebView timers are process-wide. Another reader may still be resumed in multi-window mode.
    // All transitions happen on the main thread.
    private static int resumedReaders;
    private boolean running;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ArkUi(this);
        ui.applyWindow(this);
        TextView loading = ui.text(getString(R.string.readiness_loading), 15, ui.muted, false);
        loading.setGravity(Gravity.CENTER);
        loading.setBackgroundColor(ui.paper);
        setContentView(loading);
    }

    @Override protected void onResume() {
        super.onResume();
        if (web != null) findViewById(android.R.id.content).setVisibility(View.INVISIBLE);
    }

    /** Called only after the current storage location has been checked for this resume. */
    protected final void resumeWeb() {
        if (running || web == null || isFinishing() || isDestroyed()) return;
        running = true;
        findViewById(android.R.id.content).setVisibility(View.VISIBLE);
        if (++resumedReaders == 1) web.resumeTimers();
        web.onResume();
    }

    protected final boolean reading() {
        return running && !isFinishing() && !isDestroyed();
    }

    @Override protected void onPause() {
        if (running) {
            running = false;
            web.onPause();
            if (--resumedReaders == 0) web.pauseTimers();
        }
        super.onPause();
    }

    /** A dead WebView cannot be paused, queried for state or reused. Other readers may still be live. */
    protected final boolean rendererGone(WebView view, int message) {
        if (view != web) return true;
        if (running) {
            running = false;
            --resumedReaders;
        }
        destroyWeb(true);
        if (!isFinishing() && !isDestroyed()) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            finish();
        }
        return true;
    }

    private void destroyWeb(boolean gone) {
        WebView view = web;
        web = null;
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        if (!gone) view.stopLoading();
        view.destroy();
    }

    @Override protected void onDestroy() {
        if (web != null) destroyWeb(false);
        super.onDestroy();
    }
}
