package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

public class LibraryWorkTest {
    @Test public void snapshotsRunWhileALibraryJobIsBlocked() throws InterruptedException {
        LibraryWork work = new LibraryWork();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch queuedJob = new CountDownLatch(1);
        CountDownLatch snapshot = new CountDownLatch(1);
        try {
            work.job(() -> {
                entered.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            work.job(queuedJob::countDown);
            work.snapshot(snapshot::countDown);
            assertTrue(snapshot.await(5, TimeUnit.SECONDS));
            assertEquals(1L, queuedJob.getCount());
            release.countDown();
            assertTrue(queuedJob.await(5, TimeUnit.SECONDS));
        } finally {
            work.shutdownNow();
        }
    }
}
