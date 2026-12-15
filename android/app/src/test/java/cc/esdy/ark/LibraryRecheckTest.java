package cc.esdy.ark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

public class LibraryRecheckTest {
    private final LibraryRecheck recheck = new LibraryRecheck();

    @Test public void blocksWhileLibraryIsBusyOrARecheckIsReserved() {
        assertNull(recheck.tryStart(true));
        assertFalse(recheck.isRunning());
        LibraryRecheck.Job job = recheck.tryStart(false);
        assertNotNull(job);
        assertTrue(recheck.isRunning());
        assertNull(recheck.tryStart(false));
        assertArrayEquals(new int[]{1, 0}, job.run(() -> new int[]{1, 0}));
        assertFalse(recheck.isRunning());
    }

    @Test public void cancellingBeforeExecutionReleasesReservationAndSkipsWork() {
        LibraryRecheck.Job oldJob = recheck.tryStart(false);
        oldJob.cancel();
        assertTrue(oldJob.isCancelled());
        LibraryRecheck.Job newJob = recheck.tryStart(false);
        assertNotNull(newJob);
        assertNull(oldJob.run(() -> { throw new AssertionError("Cancelled recheck started"); }));
        oldJob.cancel();
        assertTrue(recheck.isRunning());
        newJob.cancel();
        assertFalse(recheck.isRunning());
    }

    @Test public void cancellationInterruptsWorkerAndBlocksNewWorkUntilExit() throws Exception {
        LibraryRecheck.Job job = recheck.tryStart(false);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch exit = new CountDownLatch(1);
        FutureTask<int[]> work = new FutureTask<>(() -> job.run(() -> {
            entered.countDown();
            try {
                if (exit.await(5, TimeUnit.SECONDS)) return null;
                throw new AssertionError("Recheck was not interrupted");
            } catch (InterruptedException expected) {
                interrupted.countDown();
                try {
                    assertTrue(exit.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return null;
            }
        }));
        new Thread(work, "test-recheck").start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            job.cancel();
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            assertTrue(job.isCancelled());
            assertTrue(recheck.isRunning());
            assertNull(recheck.tryStart(false));
        } finally {
            exit.countDown();
        }
        assertNull(work.get(5, TimeUnit.SECONDS));
        assertFalse(recheck.isRunning());
    }

    @Test public void workerExceptionReleasesReservation() {
        LibraryRecheck.Job job = recheck.tryStart(false);
        assertThrows(IllegalStateException.class, () -> job.run(() -> {
            throw new IllegalStateException("Check failed");
        }));
        assertFalse(recheck.isRunning());
    }
}
