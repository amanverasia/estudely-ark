package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Test;

public class TorrentWorkTest {
    private final TorrentWork work = new TorrentWork();

    @After public void tearDown() { work.shutdown(); }

    @Test public void downloadWakesSharingButCannotStartDuringItsCleanup() throws Exception {
        CountDownLatch started = new CountDownLatch(1), stopping = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1), downloaded = new CountDownLatch(1);
        List<String> events = new ArrayList<>();
        try {
            assertTrue(work.trySeed(stop -> {
                started.countDown();
                if (!await(stop)) return;
                stopping.countDown();
                if (await(release)) events.add("seed stopped");
            }));
            assertTrue(await(started));
            work.download(() -> { events.add("download"); downloaded.countDown(); });
            assertTrue(await(stopping));
            assertTrue(work.isSeeding());
            assertTrue(work.isDownloading());
            assertEquals(1, downloaded.getCount());
            release.countDown();
            assertTrue(await(downloaded));
            assertEquals(List.of("seed stopped", "download"), events);
            assertFalse(work.isSeeding());
        } finally {
            release.countDown();
        }
    }

    @Test public void cancellationBeforeSeedStartupIsNotLost() {
        CountDownLatch enter = new CountDownLatch(1), downloaded = new CountDownLatch(1);
        List<String> events = new ArrayList<>();
        assertTrue(work.trySeed(stop -> {
            if (await(enter) && stop.getCount() != 0) events.add("seed started");
        }));
        work.download(() -> { events.add("download"); downloaded.countDown(); });
        enter.countDown();
        assertTrue(await(downloaded));
        assertEquals(List.of("download"), events);
    }

    @Test public void replacementDownloadKeepsTheReservationWhenTheOldServiceExits() {
        CountDownLatch old = new CountDownLatch(1), replacement = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            work.download(() -> await(old));
            assertFalse(work.trySeed(stop -> {}));
            work.download(() -> { replacement.countDown(); await(release); });
            old.countDown();
            assertTrue(await(replacement));
            assertTrue(work.isDownloading());
            assertFalse(work.trySeed(stop -> {}));
        } finally {
            old.countDown();
            release.countDown();
        }
    }

    @Test public void deferredPolicyIsReconciledOnlyAfterTheFinalWorkerReleasesItsReservation() {
        CountDownLatch old = new CountDownLatch(1), idle = new CountDownLatch(1);
        List<String> events = new ArrayList<>();
        work.download(() -> await(old), () -> events.add("premature"));
        work.download(() -> events.add("replacement"), () -> {
            events.add(work.isDownloading() ? "busy" : "idle");
            idle.countDown();
        });
        old.countDown();
        assertTrue(await(idle));
        assertEquals(List.of("replacement", "idle"), events);
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
