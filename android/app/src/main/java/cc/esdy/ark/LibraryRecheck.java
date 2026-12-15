package cc.esdy.ark;

import java.util.function.Supplier;

/** Keeps a recheck reserved from submission until its worker has left the library. */
final class LibraryRecheck {
    private Job current;

    synchronized Job tryStart(boolean busy) {
        if (busy || current != null) return null;
        current = new Job();
        return current;
    }

    synchronized boolean isRunning() { return current != null; }

    final class Job {
        private volatile boolean cancelled;
        private Thread worker;

        boolean isCancelled() { return cancelled; }

        int[] run(Supplier<int[]> check) {
            synchronized (LibraryRecheck.this) {
                if (current != this || worker != null) return null;
                worker = Thread.currentThread();
            }
            try {
                return check.get();
            } finally {
                synchronized (LibraryRecheck.this) {
                    worker = null;
                    current = null;
                }
            }
        }

        void cancel() {
            synchronized (LibraryRecheck.this) {
                cancelled = true;
                if (current != this) return;
                if (worker == null) current = null;
                else worker.interrupt();
            }
        }
    }
}
