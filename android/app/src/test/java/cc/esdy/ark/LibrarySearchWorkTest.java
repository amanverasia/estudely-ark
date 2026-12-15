package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;

public class LibrarySearchWorkTest {
    private final Queue<Runnable> worker = new ArrayDeque<>();
    private final Queue<Runnable> ui = new ArrayDeque<>();
    private final LibrarySearchWork work = new LibrarySearchWork(worker::add, ui::add);
    private final List<String> delivered = new ArrayList<>();

    @Test public void replacingQueuedSearchSkipsItsWork() {
        List<String> started = new ArrayList<>();
        work.start(request -> started.add("old"));
        work.start(request -> started.add("new"));

        worker.remove().run();
        worker.remove().run();
        assertEquals(Collections.singletonList("new"), started);
    }

    @Test public void replacingCompletedSearchDropsItsQueuedCallback() {
        work.start(request -> request.post(() -> delivered.add("old")));
        worker.remove().run();
        work.start(request -> request.post(() -> delivered.add("new")));
        worker.remove().run();

        ui.remove().run();
        ui.remove().run();
        assertEquals(Collections.singletonList("new"), delivered);
    }

    @Test public void cancellingWithoutReplacementDropsQueuedCallback() {
        work.start(request -> request.post(() -> delivered.add("old")));
        worker.remove().run();
        work.cancel();

        ui.remove().run();
        assertTrue(delivered.isEmpty());
    }

    @Test public void cancellingRunningSearchInterruptsItAndSuppressesLatePosts() throws Exception {
        ExecutorService background = Executors.newSingleThreadExecutor();
        LibrarySearchWork runningWork = new LibrarySearchWork(background, ui::add);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicBoolean cancelled = new AtomicBoolean();
        try {
            runningWork.start(request -> {
                try {
                    entered.countDown();
                    release.await();
                } catch (InterruptedException expected) {
                    interrupted.set(true);
                    cancelled.set(request.isCancelled());
                    request.post(() -> delivered.add("old"));
                } finally {
                    exited.countDown();
                }
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            runningWork.cancel();
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            assertTrue(interrupted.get());
            assertTrue(cancelled.get());
            assertTrue(ui.isEmpty());
        } finally {
            release.countDown();
            background.shutdownNow();
        }
    }
}
