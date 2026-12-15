package cc.esdy.ark;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.util.Locale;
import java.util.Set;

/** One binding per reading session. Serialize even slow vendor engine calls off the UI thread. */
final class OfflineSpeech extends UtteranceProgressListener {
    static final AudioAttributes AUDIO = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();

    interface Listener {
        void ready();
        void range(String id, int start, int end);
        void done(String id);
        void interrupted(String id);
        void failed(String id, int message);
    }

    private final Listener listener;
    private final Locale language;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("ark-voice");
    private final Handler worker;
    private volatile boolean closed;
    private volatile String active;
    // These two fields belong exclusively to the worker.
    private TextToSpeech engine;
    private String voiceName;

    OfflineSpeech(Context context, Locale language, Listener listener) {
        this.listener = listener;
        this.language = language;
        thread.start();
        worker = new Handler(thread.getLooper());
        Context app = context.getApplicationContext();
        worker.post(() -> {
            if (closed) return;
            try {
                // Some engines fail synchronously inside the constructor. Always handle init
                // after assignment, and ignore late callbacks from a closed reader.
                engine = new TextToSpeech(app, status -> {
                    if (!closed) worker.post(() -> prepare(status));
                });
            } catch (RuntimeException e) {
                fail(null, R.string.voice_engine_missing);
            }
        });
    }

    private void prepare(int status) {
        if (closed) return;
        if (status != TextToSpeech.SUCCESS) {
            fail(null, R.string.voice_engine_missing);
            return;
        }
        try {
            Set<Voice> voices = engine.getVoices();
            Voice selected = null;
            int best = -1;
            if (voices != null) for (Voice candidate : voices) {
                int rank = rank(candidate);
                if (rank > best || (rank == best && selected != null
                        && candidate.getName().compareTo(selected.getName()) < 0)) {
                    selected = candidate;
                    best = rank;
                }
            }
            // Never call setLanguage: that can silently select a network voice, or install data.
            if (selected == null || engine.setVoice(selected) != TextToSpeech.SUCCESS) {
                fail(null, R.string.voice_missing);
                return;
            }
            voiceName = selected.getName();
            if (engine.setAudioAttributes(AUDIO) != TextToSpeech.SUCCESS
                    || engine.setOnUtteranceProgressListener(this) != TextToSpeech.SUCCESS) {
                fail(null, R.string.voice_error);
                return;
            }
            post(listener::ready);
        } catch (RuntimeException e) {
            fail(null, R.string.voice_error);
        }
    }

    @SuppressWarnings("deprecation") // Also reject a legacy engine's explicit network flag.
    private int rank(Voice voice) {
        if (voice == null || voice.getName() == null || voice.getName().isEmpty()) return -1;
        Set<String> features = voice.getFeatures();
        if (features == null) return -1;
        return VoiceLanguage.rank(language, voice.getLocale(), voice.isNetworkConnectionRequired()
                        || features.contains(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS),
                features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED), voice.getQuality());
    }

    @SuppressWarnings("deprecation") // The embedded-only hint is additional to the explicit voice checks.
    void speak(String id, String text, float speed) {
        active = id;
        worker.post(() -> {
            if (!id.equals(active)) return;
            try {
                // Check the actual voice immediately before each utterance. A service reconnect
                // or removal of local data must never send the next sentence to a default voice.
                Voice actual = engine.getVoice();
                if (rank(actual) < 0 || !voiceName.equals(actual.getName())) {
                    fail(id, R.string.voice_missing);
                    return;
                }
                Bundle params = new Bundle();
                params.putString(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS, "true");
                if (engine.setSpeechRate(speed) != TextToSpeech.SUCCESS
                        || text.length() > TextToSpeech.getMaxSpeechInputLength()) {
                    fail(id, R.string.voice_error);
                } else if (id.equals(active)
                        && engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, id) != TextToSpeech.SUCCESS) {
                    fail(id, R.string.voice_error);
                }
            } catch (RuntimeException e) {
                fail(id, R.string.voice_error);
            }
        });
    }

    void pause() {
        active = null;
        worker.post(this::stop);
    }

    void close() {
        closed = true;
        active = null;
        worker.post(() -> {
            stop();
            try { if (engine != null) engine.shutdown(); }
            catch (RuntimeException ignored) { /* Engine process already gone. */ }
            thread.quitSafely();
        });
    }

    private void stop() {
        try { if (engine != null) engine.stop(); }
        catch (RuntimeException ignored) { /* The binding may already be dead. */ }
    }

    private void post(Runnable callback) {
        if (!closed) main.post(() -> { if (!closed) callback.run(); });
    }

    private void fail(String id, int message) { post(() -> listener.failed(id, message)); }

    @Override public void onStart(String id) {}
    @Override public void onRangeStart(String id, int start, int end, int frame) {
        post(() -> listener.range(id, start, end));
    }
    @Override public void onDone(String id) { post(() -> listener.done(id)); }
    @Override public void onStop(String id, boolean interrupted) { post(() -> listener.interrupted(id)); }
    @Override public void onError(String id) { fail(id, R.string.voice_error); }
    @Override public void onError(String id, int errorCode) {
        fail(id, errorCode == TextToSpeech.ERROR_NOT_INSTALLED_YET
                || errorCode == TextToSpeech.ERROR_NETWORK || errorCode == TextToSpeech.ERROR_NETWORK_TIMEOUT
                ? R.string.voice_missing : R.string.voice_error);
    }
}
