package cc.esdy.ark;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.SystemClock;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Shares (seeds) the downloaded modules in short sessions, only on unmetered Wi-Fi while charging.
 * Android starts it when both hold and stops it (onStopJob) as soon as either goes away.
 * A download always wins: TorrentWork wakes this job and queues the download behind its cleanup.
 */
public class SeedJob extends JobService {
    static final int ID = 7;
    private volatile JobParameters current;

    public static boolean isActive() { return TorrentWork.shared.isSeeding(); }

    public static void schedule(Context c, boolean on) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (!on) { TorrentWork.shared.stopSeeding(); js.cancel(ID); return; }
        JobInfo pending = js.getPendingJob(ID);
        ComponentName service = new ComponentName(c, SeedJob.class);
        long interval = 30 * 60_000L;
        // Rescheduling the same ID can interrupt a seed session just because the UI reopened.
        if (pending != null && service.equals(pending.getService()) && pending.isPeriodic()
                && pending.getIntervalMillis() == interval && pending.isRequireCharging()
                && pending.isPersisted() && pending.getNetworkType() == JobInfo.NETWORK_TYPE_UNMETERED) return;
        js.schedule(new JobInfo.Builder(ID, service)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresCharging(true)
                .setPeriodic(interval)
                .setPersisted(true)
                .build());
    }

    @Override public boolean onStartJob(JobParameters p) {
        LibraryEngine e = LibraryEngine.get(this);
        synchronized (e) {
            String skip = !e.sharingOn() ? "switched off" : e.pausedByUser() ? "downloads paused by you"
                    : e.isMoving() || e.moveCleanupDeferred() ? "library move in progress" : !e.storageAvailable() ? "library storage unavailable"
                    : isActive() || DownloadService.isRunning() || PackServerService.isRunning()
                            || ImportService.isRunning() || e.isRunning() || e.isRechecking() ? "busy"
                    : e.verified().isEmpty() ? "nothing downloaded" : !conditionsHold(this) ? "outside sharing conditions" : null;
            if (skip != null) { android.util.Log.i("EstudelyArk", "Sharing skipped: " + skip); return false; }
            current = p;
            if (TorrentWork.shared.trySeed(stop -> share(e, p, stop))) return true;
            current = null;
            return false;
        }
    }

    private void share(LibraryEngine e, JobParameters p, CountDownLatch stop) {
        try {
            if (stop.getCount() == 0 || !e.sharingOn() || e.pausedByUser() || !conditionsHold(this)) return;
            e.startSharing();
            if (e.status() == null) return;
            e.log("Sharing on Wi-Fi while charging");
            long end = SystemClock.elapsedRealtime() + AppSettings.Limit.SEED_MINUTES.get(this) * 60_000L;
            while (SystemClock.elapsedRealtime() < end && !stop.await(5, TimeUnit.SECONDS)) {
                if (!conditionsHold(this)) { e.log("Sharing conditions changed; sharing stopped"); break; }
                if (e.status() == null || !e.sharingOn() || e.pausedByUser()) break;
            }
        } catch (Exception ex) {
            e.log("Sharing stopped: " + ex);
        } finally {
            try {
                e.stop();
            } finally {
                if (current == p) jobFinished(p, false);
            }
        }
    }

    /** Our own check as well as the scheduler's: charging, and on an unmetered network. */
    static boolean conditionsHold(Context c) {
        android.os.BatteryManager bm = c.getSystemService(android.os.BatteryManager.class);
        return bm.isCharging() && LibraryEngine.network(c) == DownloadNetwork.UNMETERED
                && AppSettings.inSeedWindow(AppSettings.Limit.SEED_WINDOW.get(c), java.time.LocalTime.now().getHour());
    }

    @Override public boolean onStopJob(JobParameters p) {
        current = null;
        TorrentWork.shared.stopSeeding();
        return false;         // the periodic schedule brings it back
    }
}
