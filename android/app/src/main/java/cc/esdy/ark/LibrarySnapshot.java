package cc.esdy.ark;

import android.content.Context;
import android.os.SystemClock;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One background read for the three library tabs. No filesystem access during rendering. */
final class LibrarySnapshot {
    /** Keep complete subjects and independently verified books distinct. */
    final List<ModuleCatalog.Module> ready = new ArrayList<>(), books = new ArrayList<>(), incomplete = new ArrayList<>();
    /** Current readable inventory is separate from verification history, which is needed for repair. */
    final Readiness files;
    final List<ModuleCatalog.Module> readableSubjects, readableSingles;
    final Set<String> selected, verified;
    final File pack;
    final boolean canRecheck;
    final Map<String, LibraryEngine.State> states = new LinkedHashMap<>();
    final Map<String, Long> done = new HashMap<>();
    final LibraryEngine.Metrics metrics;
    final List<ReadingHistory.Entry> recent;
    final long free, uploaded;
    private final long scannedAt;
    final long generation;
    final boolean running, queuedForNetwork, paused, limited, mobile, sharing, storageAvailable,
            moving, recovering, moveRecoveryPending, cleanupDeferred;
    final DownloadNetwork network;
    final String checking, message, storageName, recoveryMessage;

    LibrarySnapshot(Context context, LibraryEngine engine) {
        this(context, engine, null);
    }

    /** Only live progress ticks can reuse the previous scan. Explicit checks and resume are fresh. */
    LibrarySnapshot(Context context, LibraryEngine engine, LibrarySnapshot previous) {
        LibraryEngine.Subjects subjects = engine.subjects();
        generation = subjects.generation;
        selected = subjects.selected;
        verified = subjects.verified;
        pack = subjects.pack;
        canRecheck = !subjects.recheckable().isEmpty();
        long[] bytes = subjects.progress();
        for (int i = 0; i < subjects.modules.size(); i++) {
            ModuleCatalog.Module m = subjects.modules.get(i);
            LibraryEngine.State state = subjects.state(m);
            states.put(m.id, state);
            done.put(m.id, bytes[i]);
            if (state == LibraryEngine.State.READY) (m.isBook() ? books : ready).add(m);
            else incomplete.add(m);
        }
        running = DownloadService.isRunning();
        paused = engine.pausedByUser();
        limited = engine.pausedByLimit();
        queuedForNetwork = engine.waitingForNetwork() && !running && !paused
                && !LibrarySelection.waiting(selected, subjects.verified, subjects.paused).isEmpty();
        network = LibraryEngine.network(context);
        mobile = engine.mobileDataAllowed();
        sharing = engine.sharingOn();
        uploaded = engine.uploaded();
        moving = engine.isMoving() || LibraryMoveService.isRunning();
        recovering = engine.isRecovering();
        moveRecoveryPending = engine.moveNeedsRecovery();
        cleanupDeferred = engine.moveCleanupDeferred();
        boolean mounted = !moving && engine.storageAvailable();
        long now = SystemClock.elapsedRealtime();
        boolean reuse = previous != null && mounted && previous.storageAvailable
                && pack.equals(previous.pack) && generation == previous.generation
                && now - previous.scannedAt < 20_000;
        scannedAt = reuse ? previous.scannedAt : now;
        Readiness inventory = reuse ? previous.files
                : new Readiness(engine.catalog, engine.torrentIndex(), selected, verified, mounted ? pack : null);
        storageAvailable = mounted && engine.storageAvailable() && pack.equals(engine.packDir());
        files = mounted && !storageAvailable
                ? new Readiness(engine.catalog, engine.torrentIndex(), selected, subjects.verified, null) : inventory;
        readableSubjects = new ArrayList<>(ready);
        readableSubjects.removeIf(m -> !files.whole.contains(m.id));
        readableSingles = new ArrayList<>(books);
        readableSingles.retainAll(files.books);
        storageName = engine.storageName();
        recoveryMessage = engine.recoveryMessage();
        free = !storageAvailable ? 0 : reuse ? previous.free : engine.allocatableBytes();
        checking = subjects.checking == null && states.containsValue(LibraryEngine.State.CHECKING)
                ? "torrent" : subjects.checking;
        message = engine.latestMessage();
        metrics = engine.metrics();
        recent = ReadingHistory.recent(context, 3);
        String prefix = pack.getAbsolutePath() + "/";
        recent.removeIf(entry -> !entry.archivePath.startsWith(prefix)
                || !files.books.contains(engine.catalog.find(entry.archivePath.substring(prefix.length()))));
    }

    boolean hasSaved() { return !books.isEmpty() || !ready.isEmpty(); }

    /** A queued upgrade already has these bytes before the torrent reports its first progress. */
    private long savedBookBytes(ModuleCatalog.Module subject) {
        if (subject.isBook()) return 0;
        long bytes = 0;
        for (ModuleCatalog.Module book : books) if (book.folder.equals(subject.id)) bytes += book.bytes;
        return bytes;
    }

    long additionalBytes(ModuleCatalog.Module subject) { return subject.bytes - savedBookBytes(subject); }

    boolean upgrading(ModuleCatalog.Module m) { return selected.contains(m.id) && savedBookBytes(m) > 0; }

    long bytes(ModuleCatalog.Module m) {
        return states.get(m.id) == LibraryEngine.State.READY ? m.bytes
                : Math.min(m.bytes, Math.max(savedBookBytes(m), done.getOrDefault(m.id, 0L)));
    }

    long refreshMillis() {
        return running || moving || recovering || queuedForNetwork || checking != null
                || ImportService.isRunning() || SeedJob.isActive() ? 2_000 : 20_000;
    }
}
