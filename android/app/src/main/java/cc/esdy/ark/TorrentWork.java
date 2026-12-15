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

    synchronized void download(Runnable job) {
        stopSeeding();
        downloads++;
        worker.execute(() -> {
            try {
                job.run();
            } finally {
                synchronized (TorrentWork.this) { downloads--; }
            }
        });
    }

    void shutdown() { worker.shutdown(); }
}
