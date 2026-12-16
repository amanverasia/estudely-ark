package cc.esdy.ark;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * One worker for the process's one torrent engine. Reserve work at submission, and keep it reserved
 * through shutdown (including the resume write), even if Android has already destroyed the service.
 */
final class TorrentWork {
    static final TorrentWork shared = new TorrentWork();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "ark-torrent"));
    private CountDownLatch stopSeed;
    private int downloads;

    synchronized boolean isSeeding() { return stopSeed != null; }
    synchronized boolean isDownloading() { return downloads != 0; }

    synchronized boolean trySeed(Consumer<CountDownLatch> job) {
        if (isSeeding() || isDownloading()) return false;
        CountDownLatch stop = stopSeed = new CountDownLatch(1);
        worker.execute(() -> {
            try {
                job.accept(stop);
            } finally {
                synchronized (TorrentWork.this) { stopSeed = null; }
            }
        });
        return true;
    }

    synchronized void stopSeeding() {
        if (stopSeed != null) stopSeed.countDown();
    }

    void download(Runnable job) { download(job, () -> {}); }

    /** Reconcile deferred jobs only after the last download has released its reservation. */
    synchronized void download(Runnable job, Runnable idle) {
        stopSeeding();
        downloads++;
        worker.execute(() -> {
            try {
                job.run();
            } finally {
                boolean last;
                synchronized (TorrentWork.this) { last = --downloads == 0; }
                if (last) idle.run();
            }
        });
    }

    void shutdown() { worker.shutdown(); }
}
