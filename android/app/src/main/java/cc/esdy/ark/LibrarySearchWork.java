package cc.esdy.ark;

import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;

/** Runs the latest library search request and drops callbacks from cancelled requests. */
final class LibrarySearchWork {
    final class Request {
        private final FutureTask<Void> task;
        // FutureTask.cancel cannot invalidate callbacks once the worker has finished.
        private volatile boolean cancelled;

        private Request(Consumer<Request> action) {
            task = new FutureTask<>(() -> action.accept(this), null);
        }

        boolean isCancelled() {
            return cancelled;
        }

        void post(Runnable callback) {
            if (isCancelled()) return;
            ui.execute(() -> {
                if (!isCancelled()) callback.run();
            });
        }

        private void cancel() {
            cancelled = true;
            task.cancel(true);
        }
    }

    private final Executor worker;
    private final Executor ui;
    private Request current;

    LibrarySearchWork(Executor worker, Executor ui) {
        this.worker = worker;
        this.ui = ui;
    }

    // Start and cancel are called on the same UI thread that delivers callbacks.
    void start(Consumer<Request> action) {
        cancel();
        current = new Request(action);
        worker.execute(current.task);
    }

    void cancel() {
        if (current == null) return;
        current.cancel();
        current = null;
    }
}
