package cc.esdy.ark;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.Spannable;
import android.text.TextUtils;
import android.text.method.ScrollingMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.NumberFormat;
import java.util.Locale;

import cc.esdy.ark.ui.ArkUi;

/** Foreground-only controls shared by both readers. All session state lives on the UI thread. */
final class VoicePlayer {
    private static final float[] SPEEDS = {.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    final View button;
    final LinearLayout panel;
    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final TextView status, passage, speed;
    private final View resume, pause;
    private final String[] labels = new String[SPEEDS.length];
    private final BackgroundColorSpan marker;
    private int rate = 1;
    private Request current;
    private Focus focus;
    private AlertDialog dialog;

    VoicePlayer(Activity activity, ArkUi ui, int action, Runnable start) {
        this.activity = activity;
        button = ui.iconButton("play", activity.getString(action), v -> start.run());
        button.setTooltipText(button.getContentDescription());
        panel = ui.column();
        panel.setVisibility(View.GONE);
        panel.setBackgroundColor(ui.card);
        panel.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(6));
        panel.addView(ui.divider());
        LinearLayout controls = ui.row();
        status = ui.text("", 13, ui.blue, true);
        status.setMaxLines(1);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout caption = ui.column();
        caption.addView(status);
        controls.addView(caption, new LinearLayout.LayoutParams(0, -2, 1));
        resume = ui.iconButton("play", activity.getString(R.string.voice_resume), v -> {
            if (current != null && current.ready) current.play();
        });
        pause = ui.iconButton("pause", activity.getString(R.string.voice_pause), v -> pause());
        resume.setTooltipText(resume.getContentDescription());
        pause.setTooltipText(pause.getContentDescription());
        controls.addView(resume);
        controls.addView(pause);
        NumberFormat format = NumberFormat.getInstance(activity.getResources().getConfiguration().getLocales().get(0));
        for (int i = 0; i < SPEEDS.length; i++)
            labels[i] = activity.getString(R.string.voice_rate, format.format(SPEEDS[i]));
        speed = ui.text("", 14, ui.blue, true);
        speed.setGravity(Gravity.CENTER);
        speed.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        ui.clickable(speed, ui.soft, 12, v -> chooseSpeed());
        showSpeed();
        controls.addView(speed);
        View stop = ui.iconButton("close", activity.getString(R.string.voice_stop), v -> stop());
        stop.setTooltipText(stop.getContentDescription());
        controls.addView(stop);
        panel.addView(controls);
        // Keep the document and its saved highlights untouched. The whole passage is scrollable
        // even if the engine has no word callbacks, at large system font scales too.
        passage = ui.text("", 15, ui.ink, false);
        passage.setHeight(Math.min(ui.dp(90), passage.getLineHeight() * 3 + ui.dp(4)));
        passage.setMovementMethod(ScrollingMovementMethod.getInstance());
        passage.setVerticalScrollBarEnabled(true);
        marker = new BackgroundColorSpan(ui.soft);
        panel.addView(passage);
        // In landscape use the space beside the controls instead of covering the document.
        // The readers resize in place, including when moving into or out of split screen.
        panel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            View parent = (View) panel.getParent();
            boolean compact = parent.getHeight() - parent.getPaddingTop() - parent.getPaddingBottom() < ui.dp(400);
            boolean wide = r - l >= ui.dp(440);
            LinearLayout target = wide ? caption : panel;
            if (passage.getParent() != target) {
                ((ViewGroup) passage.getParent()).removeView(passage);
                target.addView(passage);
            }
            int lines = compact ? 1 : wide ? 2 : 3;
            int height = Math.min(ui.dp(wide ? 64 : 90), passage.getLineHeight() * lines + ui.dp(4));
            if (passage.getMaxHeight() != height) passage.setHeight(height);
        });
    }

    Request begin(int noText) {
        stop();
        current = new Request(noText);
        status.setText(R.string.voice_loading);
        pause.setVisibility(View.GONE);
        resume.setVisibility(View.GONE);
        button.setVisibility(View.GONE);
        panel.setVisibility(View.VISIBLE);
        main.postDelayed(current.timeout, 30_000);
        return current;
    }

    void pause() {
        if (current == null) return;
        if (!current.ready) {
            stop(); // Never let an outstanding text/engine load autoplay after leaving the reader.
        } else if (current.text.playing()) {
            current.text.pause();
            current.engine.pause();
            main.removeCallbacks(current.timeout);
            releaseFocus();
            current.showState(false);
        }
    }

    void stop() {
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        if (current == null) return;
        Request previous = current;
        current = null;
        main.removeCallbacks(previous.timeout);
        if (previous.engine != null) previous.engine.close();
        releaseFocus();
        if (previous.cancel != null) previous.cancel.run();
        passage.setText("");
        panel.setVisibility(View.GONE);
        button.setVisibility(View.VISIBLE);
    }

    private void showSpeed() {
        speed.setText(labels[rate]);
        speed.setContentDescription(activity.getString(R.string.voice_speed_label, labels[rate]));
    }

    private void chooseSpeed() {
        dialog = new AlertDialog.Builder(activity).setTitle(R.string.voice_speed)
                .setSingleChoiceItems(labels, rate, (d, index) -> {
                    d.dismiss();
                    if (rate == index) return;
                    rate = index;
                    showSpeed();
                    if (current != null && current.ready && current.text.playing()) {
                        current.text.pause();
                        current.engine.pause();
                        current.speak();
                    }
                }).show();
    }

    /** Each asynchronous extraction and its engine callbacks belong to exactly one request. */
    final class Request implements OfflineSpeech.Listener {
        private final int noText;
        private final Runnable timeout = () -> error(R.string.voice_error);
        private Runnable cancel;
        private OfflineSpeech engine;
        private VoiceText text;
        private String language;
        private boolean ready;

        private Request(int noText) { this.noText = noText; }

        boolean active() { return current == this && !activity.isFinishing() && !activity.isDestroyed(); }
        void onStop(Runnable cancel) { this.cancel = cancel; }

        void read(String tag, String content) {
            if (!active()) return;
            text = new VoiceText(content);
            if (text.passage() == null) { error(noText); return; }
            Locale locale = VoiceLanguage.detect(tag, content);
            if (locale == null) { error(R.string.voice_language); return; }
            language = activity.getString("hi".equals(locale.getLanguage())
                    ? R.string.voice_hindi : R.string.voice_english);
            engine = new OfflineSpeech(activity, locale, this);
        }

        void error(int message) {
            if (!active()) return;
            String reason = message == R.string.voice_missing
                    ? activity.getString(message, language) : activity.getString(message);
            stop();
            dialog = new AlertDialog.Builder(activity).setMessage(reason)
                    .setPositiveButton(android.R.string.ok, null).show();
        }

        @Override public void ready() {
            if (!active()) return;
            ready = true;
            play();
        }

        private void play() {
            if (!active() || text.playing()) return;
            focus = new Focus();
            if (!focus.acquire()) { error(R.string.voice_focus); return; }
            showState(true);
            speak();
        }

        private void showState(boolean playing) {
            status.setText(activity.getString(playing ? R.string.voice_playing : R.string.voice_paused, language));
            pause.setVisibility(playing ? View.VISIBLE : View.GONE);
            resume.setVisibility(playing ? View.GONE : View.VISIBLE);
        }

        private void speak() {
            if (text.passage() == null) { stop(); return; }
            main.removeCallbacks(timeout);
            main.postDelayed(timeout, 180_000);
            passage.setText(text.passage(), TextView.BufferType.SPANNABLE);
            passage.scrollTo(0, 0);
            if (text.wordEnd() > 0) markWord();
            String id = text.begin();
            engine.speak(id, text.remaining(), SPEEDS[rate]);
        }

        private void markWord() {
            Spannable shown = (Spannable) passage.getText();
            shown.setSpan(marker, text.wordStart(), text.wordEnd(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            Layout layout = passage.getLayout();
            if (layout == null) return;
            int line = layout.getLineForOffset(text.wordStart());
            if (layout.getLineBottom(line) > passage.getScrollY() + passage.getHeight()
                    || layout.getLineTop(line) < passage.getScrollY())
                passage.scrollTo(0, Math.max(0, layout.getLineBottom(line) - passage.getHeight()));
        }

        @Override public void range(String id, int start, int end) {
            if (active() && text.range(id, start, end)) markWord();
        }

        @Override public void done(String id) {
            if (active() && text.completed(id)) speak();
        }

        @Override public void interrupted(String id) {
            if (active() && text.accepts(id)) pause();
        }

        @Override public void failed(String id, int message) {
            if (active() && (id == null || text.accepts(id))) error(message);
        }
    }

    private void releaseFocus() {
        Focus previous = focus;
        focus = null;
        if (previous != null) previous.release();
    }

    /** Abandon on any loss, even ducking. Only the reader can explicitly resume speech. */
    private final class Focus extends BroadcastReceiver {
        private final AudioManager audio = activity.getApplicationContext().getSystemService(AudioManager.class);
        private final AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(OfflineSpeech.AUDIO).setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(change -> {
                    if (focus == this && change < 0) pause();
                }, main).build();
        private boolean held, watching;

        boolean acquire() {
            try {
                if (audio == null || audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                    return false;
                held = true;
                IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
                if (Build.VERSION.SDK_INT >= 33) activity.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED);
                else activity.registerReceiver(this, filter);
                watching = true;
                return true;
            } catch (RuntimeException e) {
                return false;
            }
        }

        @Override public void onReceive(Context context, Intent intent) {
            if (focus == this && AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) pause();
        }

        void release() {
            if (watching) activity.unregisterReceiver(this);
            if (held) audio.abandonAudioFocusRequest(request);
        }
    }
}
