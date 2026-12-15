package cc.esdy.ark;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Keeps periodic snapshots independent of the queue for library operations. */
final class LibraryWork {
    private final ExecutorService snapshots = Executors.newSingleThreadExecutor();
    private final ExecutorService jobs = Executors.newSingleThreadExecutor();

    void snapshot(Runnable read) { snapshots.execute(read); }

    void job(Runnable operation) { jobs.execute(operation); }

    void shutdownNow() {
        snapshots.shutdownNow();
        jobs.shutdownNow();
    }
}
