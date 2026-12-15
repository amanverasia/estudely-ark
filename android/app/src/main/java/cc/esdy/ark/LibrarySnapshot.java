package cc.esdy.ark;

import android.content.Context;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One background read for the three library tabs. No filesystem access during rendering. */
final class LibrarySnapshot {
    final List<ModuleCatalog.Module> ready = new ArrayList<>(), incomplete = new ArrayList<>();
    final Set<String> selected;
    final Map<String, LibraryEngine.State> states = new LinkedHashMap<>();
    final Map<String, Long> done = new HashMap<>();
    final LibraryEngine.Metrics metrics;
    final List<ReadingHistory.Entry> recent;
    final long free, uploaded;
    final boolean running, queuedForNetwork, paused, limited, mobile, sharing, storageAvailable,
            moving, recovering, moveRecoveryPending;
    final DownloadNetwork network;
    final String checking, message, storageName, recoveryMessage;

    LibrarySnapshot(Context context, LibraryEngine engine) {
        LibraryEngine.Subjects subjects = engine.subjects();
        selected = subjects.selected;
        long[] bytes = subjects.progress();
        for (int i = 0; i < engine.catalog.modules.size(); i++) {
            ModuleCatalog.Module m = engine.catalog.modules.get(i);
            LibraryEngine.State state = subjects.state(m);
            states.put(m.id, state);
            done.put(m.id, bytes[i]);
            if (state == LibraryEngine.State.READY) ready.add(m);
            else if (selected.contains(m.id)) incomplete.add(m);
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
        storageAvailable = engine.storageAvailable();
        moving = engine.isMoving() || LibraryMoveService.isRunning();
        recovering = engine.isRecovering();
        moveRecoveryPending = engine.moveNeedsRecovery();
        storageName = engine.storageName();
        recoveryMessage = engine.recoveryMessage();
        free = storageAvailable ? engine.allocatableBytes() : 0;
        checking = subjects.checking == null && states.containsValue(LibraryEngine.State.CHECKING)
                ? "torrent" : subjects.checking;
        message = engine.latestMessage();
        metrics = engine.metrics();
        recent = ReadingHistory.recent(context, 3);
    }

    long bytes(ModuleCatalog.Module m) {
        return states.get(m.id) == LibraryEngine.State.READY ? m.bytes
                : Math.min(m.bytes, Math.max(0, done.getOrDefault(m.id, 0L)));
    }

    long refreshMillis() {
        return running || moving || recovering || queuedForNetwork || checking != null
                || ImportService.isRunning() || SeedJob.isActive() ? 2_000 : 20_000;
    }
}
