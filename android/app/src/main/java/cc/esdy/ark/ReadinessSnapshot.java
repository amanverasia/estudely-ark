package cc.esdy.ark;

import android.content.Context;
import android.content.SharedPreferences;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Worker-thread reads. Opening the dashboard never starts a transfer, discovery or speech service. */
final class ReadinessSnapshot {
    final LibrarySnapshot library;
    final Readiness files;
    final boolean available, missingCard, manifestValid, sharing, seeding, importing, checking, busy, apkOnly;
    final LocalDate tileBuild;
    final long lastFullCheck, asOf, phonePartials, stages;
    long remaining;
    int paused, failed;

    ReadinessSnapshot(Context app) {
        LibraryEngine engine = LibraryEngine.get(app);
        File pack = engine.packDir();
        library = new LibrarySnapshot(app, engine);
        SharedPreferences prefs = app.getSharedPreferences("library", Context.MODE_PRIVATE);
        Set<String> saved = new HashSet<>();
        for (ModuleCatalog.Module m : library.ready) saved.add(m.id);
        for (ModuleCatalog.Module m : library.books) saved.add(m.id);
        for (ModuleCatalog.Module m : library.incomplete) {
            LibraryEngine.State state = library.states.get(m.id);
            if (library.paused || state == LibraryEngine.State.PAUSED) paused++;
            // A paused item can also have failed its previous check.
            if (state == LibraryEngine.State.FAILED || prefs.getBoolean("failed:" + m.id, false)) failed++;
            remaining += Math.max(0, m.bytes - library.bytes(m));
        }
        boolean mounted = library.storageAvailable && !library.moving && !library.moveRecoveryPending;
        Map<String, Long> index = engine.torrentIndex();
        PackImport.Manifest manifest = mounted && !saved.isEmpty() ? checkedManifest(pack, index) : null;
        manifestValid = manifest != null;
        PackImport.Entry tiles = manifestValid ? manifest.entries.get(Readiness.MAP + "/india.pmtiles") : null;
        tileBuild = tiles == null ? null : Readiness.tileBuild(tiles.sha256);
        // A card can disappear during the scan. Never report that as hundreds of damaged files.
        LibraryStorage.Location location = LibraryStorage.current(app, engine.storageRoot());
        missingCard = location.removable && !location.available;
        available = mounted && engine.storageAvailable() && pack.equals(engine.packDir());
        files = mounted && !available ? new Readiness(engine.catalog, index, library.selected, saved, null) : library.files;
        sharing = PackServerService.isRunning();
        apkOnly = !library.hasSaved() && PackServerService.canOfferApk(app);
        seeding = SeedJob.isActive();
        importing = ImportService.isRunning();
        checking = engine.isRechecking();
        busy = checking || importing || sharing || seeding || library.running || engine.isRunning();
        phonePartials = available && !importing ? PackImport.partialBytes(pack) : 0;
        stages = available && !importing ? engine.stageBytes() : 0;
        lastFullCheck = prefs.getLong("lastFullCheck", 0);
        asOf = System.currentTimeMillis();
    }

    boolean canVerify() { return available && library.canRecheck && !library.cleanupDeferred && !busy; }

    boolean canShare() {
        boolean contents = manifestValid && files.shareableItems() > 0 && files.missingFiles == 0;
        return sharing || (available && !library.cleanupDeferred && !busy && (apkOnly || contents));
    }

    /** Only the small signed list is authenticated here; checking every content hash is opt-in. */
    private static PackImport.Manifest checkedManifest(File pack, Map<String, Long> index) {
        try {
            PackImport.Manifest manifest = PackImport.readAndVerify(path -> {
                File file = SubjectFiles.readable(pack, path, index.get(path));
                if (file == null) throw new IOException();
                return new FileInputStream(file);
            }, SshSig.releaseKey());
            PackImport.checkCompatible(manifest, index);
            return manifest;
        } catch (Exception invalid) {
            return null;
        }
    }

    /** Explicit request only. Query installed voice metadata, without setting a voice or sending any text. */
    @SuppressWarnings("deprecation") // Reject the legacy network flag too, as the reader does.
    static Readiness.Voices checkVoices(Context app) {
        CompletableFuture<Integer> init = new CompletableFuture<>();
        TextToSpeech engine = null;
        try {
            engine = new TextToSpeech(app, init::complete);
            if (init.get(8, TimeUnit.SECONDS) != TextToSpeech.SUCCESS) return null;
            Set<Voice> voices = engine.getVoices();
            if (voices == null || voices.isEmpty()) return null;
            Readiness.Voices result = new Readiness.Voices();
            for (Voice voice : voices) {
                if (voice == null || voice.getName() == null || voice.getName().isEmpty()) continue;
                Set<String> features = voice.getFeatures();
                if (features == null) continue;
                result.include(voice.getLocale(), voice.isNetworkConnectionRequired()
                                || features.contains(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS),
                        features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED));
            }
            return result;
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception unavailable) {
            return null;
        } finally {
            if (engine != null) {
                try { engine.shutdown(); } catch (RuntimeException ignored) { }
            }
        }
    }
}
