package cc.esdy.ark;

import static cc.esdy.ark.ui.ArkUi.gb;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import org.libtorrent4j.TcpEndpoint;
import org.libtorrent4j.TorrentStatus;

import java.util.HashSet;
import java.util.Set;

/**
 * User starts run in the foreground. If Wi-Fi is unavailable, release the foreground service
 * and let Android run the same worker as a constrained job when the network is ready.
 */
public class DownloadService extends JobService {
    static final String CHANNEL = "downloads";
    private static final int NETWORK_JOB = 8;
    private static final int WAITING_NOTE = 6;
    private String lastText;
    private int lastPercent;
    private static volatile DownloadService instance;
    private final Object controls = new Object();
    private boolean worker, defer;
    private volatile boolean stopRequested, timedOut, restartRequested, destroyed;
    private int latestStartId;
    private JobParameters job;
    private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
        @Override public void onLost(Network n) { checkNetwork(DownloadNetwork.OFFLINE); }
        @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
            // A synchronous capabilities query here can still return the old default route.
            checkNetwork(LibraryEngine.network(caps));
        }
    };

    public static boolean isRunning() { return TorrentWork.shared.isDownloading(); }

    /** The worker may already have released its service while waiting for a network. */
    public static final class PauseReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            pause(context);
        }
    }

    /** A pause is a control request to the existing worker, not a new foreground-service launch. */
    public static void pause(Context context) {
        LibraryEngine e = LibraryEngine.get(context);
        e.setPausedByUser(true);
        e.setPausedByLimit(false);
        DownloadService service = instance;
        if (service != null) {
            synchronized (service.controls) {
                service.stopRequested = true;
                service.restartRequested = false;
                service.timedOut = false;
                e.cancelTransfers();
            }
        }
        e.setWaitingForNetwork(false);
        context.getSystemService(JobScheduler.class).cancel(NETWORK_JOB);
        context.getSystemService(NotificationManager.class).cancel(2);
        context.getSystemService(NotificationManager.class).cancel(WAITING_NOTE);
        e.log("Download paused. Resume when you are ready");
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network);
        createChannel(this);
    }

    private static void createChannel(Context context) {
        context.getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, context.getString(R.string.downloads), NotificationManager.IMPORTANCE_LOW));
    }

    /** Android drops pending jobs on force-stop. Restore a still-requested download on next launch. */
    static void restorePending(Context context) {
        LibraryEngine e = LibraryEngine.get(context);
        if (!e.waitingForNetwork() || isRunning()) return;
        if (e.pausedByUser() || e.waiting().isEmpty()) {
            e.setWaitingForNetwork(false);
            context.getSystemService(JobScheduler.class).cancel(NETWORK_JOB);
            context.getSystemService(NotificationManager.class).cancel(WAITING_NOTE);
            return;
        }
        int type = e.mobileDataAllowed() ? JobInfo.NETWORK_TYPE_ANY : JobInfo.NETWORK_TYPE_UNMETERED;
        JobInfo pending = context.getSystemService(JobScheduler.class).getPendingJob(NETWORK_JOB);
        if (pending == null || pending.getNetworkType() != type) schedule(context, e);
    }

    private static void schedule(Context context, LibraryEngine e) {
        JobInfo next = new JobInfo.Builder(NETWORK_JOB, new ComponentName(context, DownloadService.class))
                .setRequiredNetworkType(e.mobileDataAllowed() ? JobInfo.NETWORK_TYPE_ANY : JobInfo.NETWORK_TYPE_UNMETERED)
                .build();
        e.setWaitingForNetwork(true);
        if (context.getSystemService(JobScheduler.class).schedule(next) == JobScheduler.RESULT_SUCCESS) {
            notifyWaiting(context, e);
        } else {
            e.setWaitingForNetwork(false);
            context.getSystemService(NotificationManager.class).cancel(WAITING_NOTE);
            e.log("Download stopped: could not schedule a retry");
        }
    }

    private static void notifyWaiting(Context context, LibraryEngine e) {
        String waiting = context.getString(LibraryEngine.network(context).waitingMessage(e.mobileDataAllowed()));
        createChannel(context);
        context.getSystemService(NotificationManager.class).notify(WAITING_NOTE,
                notification(context, waiting, -1, R.string.stop_waiting));
        e.log(waiting);
    }

    static void policyChanged(Context context) {
        DownloadService service = instance;
        if (service != null) service.checkNetwork(LibraryEngine.network(context));
        restorePending(context);
    }

    private void checkNetwork(DownloadNetwork route) {
        synchronized (controls) {
            if (!worker || stopRequested) return;
            LibraryEngine e = LibraryEngine.get(this);
            if (route.allows(e.mobileDataAllowed())) return;
            defer = stopRequested = true;
            e.cancelTransfers(); // also interrupts an in-flight Internet Archive transfer
        }
    }

    private static Notification notification(Context c, String text, int pct, int action) {
        PendingIntent pause = PendingIntent.getBroadcast(c, 0, new Intent(c, PauseReceiver.class),
                PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(c, CHANNEL)
                .setContentTitle(c.getString(R.string.app_name))
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(NotificationIntents.downloads(c))
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, c.getString(action), pause).build())
                .setOngoing(true);
        if (pct >= 0) b.setProgress(100, pct, false);
        return b.build();
    }

    private Notification note(String text, int pct) {
        lastText = text;
        lastPercent = pct;
        return notification(this, text, pct, R.string.pause);
    }

    private void updateNote(String text, int pct) {
        synchronized (controls) {
            if (destroyed || stopRequested || (pct == lastPercent && text.equals(lastText))) return;
            getSystemService(NotificationManager.class).notify(1, note(text, pct));
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        LibraryEngine e = LibraryEngine.get(this);
        String blocked;
        synchronized (controls) {
            if (android.os.Build.VERSION.SDK_INT >= 29) startForeground(1, note(getString(R.string.starting), -1), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(1, note(getString(R.string.starting), -1));
            synchronized (e) {
                blocked = blocked(this, e);
                if (blocked == null) {
                    // A user start can take over a scheduled download without starting a second worker.
                    if (job != null) {
                        jobFinished(job, false);
                        job = null;
                    } else if (e.waitingForNetwork()) getSystemService(JobScheduler.class).cancel(NETWORK_JOB);
                    e.setWaitingForNetwork(false);
                    e.setPausedByUser(false);
                    e.setPausedByLimit(false);
                    getSystemService(NotificationManager.class).cancel(2);
                    getSystemService(NotificationManager.class).cancel(WAITING_NOTE);
                    latestStartId = startId;
                    if (worker) {
                        // The old worker may still be writing its resume data.
                        restartRequested = true;
                        return START_NOT_STICKY;
                    }
                    submit(e, intent);
                }
            }
        }
        if (blocked != null) {
            e.log(blocked);
            android.widget.Toast.makeText(this, blocked, android.widget.Toast.LENGTH_LONG).show();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelfResult(startId);
        }
        return START_NOT_STICKY;
    }

    /** Also checked before dismissing the catalogue, so waiting for another operation keeps the cart. */
    static String blocked(Context context, LibraryEngine e) {
        if (PackServerService.isRunning()) return context.getString(R.string.stop_before_download);
        if (e.isRechecking()) return context.getString(R.string.check_wait);
        if (e.isMoving() || LibraryMoveService.isRunning()) return context.getString(R.string.move_wait);
        if (ImportService.isRunning()) return context.getString(R.string.import_wait);
        if (e.moveCleanupDeferred()) return e.recoveryMessage();
        if (!e.storageAvailable()) return e.moveNeedsRecovery() ? e.recoveryMessage()
                : context.getString(R.string.storage_needed, e.storageName());
        return null;
    }

    private void submit(LibraryEngine e, Intent intent) {
        stopRequested = timedOut = restartRequested = defer = false;
        worker = true;
        Context app = getApplicationContext();
        TorrentWork.shared.download(() -> run(e, intent), () -> restorePending(app));
    }

    @Override public boolean onStartJob(JobParameters params) {
        LibraryEngine e = LibraryEngine.get(this);
        synchronized (controls) {
            synchronized (e) {
                if (!e.waitingForNetwork() || e.pausedByUser() || e.waiting().isEmpty()) {
                    e.setWaitingForNetwork(false);
                    getSystemService(NotificationManager.class).cancel(WAITING_NOTE);
                    return false;
                }
                if (worker || blocked(this, e) != null
                        || !LibraryEngine.network(this).allows(e.mobileDataAllowed())) {
                    jobFinished(params, true); // retry with Android's backoff, not a live service
                    return true;
                }
                job = params;
                getSystemService(NotificationManager.class).cancel(WAITING_NOTE);
                getSystemService(NotificationManager.class).notify(1, note(getString(R.string.resuming), -1));
                submit(e, null);
                return true;
            }
        }
    }

    @Override public boolean onStopJob(JobParameters params) {
        synchronized (controls) {
            if (job == null) return false;
            job = null;
            stopRequested = true;
            restartRequested = false;
            LibraryEngine e = LibraryEngine.get(this);
            e.cancelTransfers();
            getSystemService(NotificationManager.class).cancel(1);
            boolean retry = e.waitingForNetwork() && !e.pausedByUser() && !e.waiting().isEmpty();
            if (retry) notifyWaiting(this, e);
            return retry;
        }
    }

    private void run(LibraryEngine e, Intent intent) {
        try {
            synchronized (controls) {
                if (stopRequested) return;
                // Only this worker may clear cancellation: the previous service may still have been
                // unwinding a web-seed transfer when this start was queued.
                e.cancel = false;
            }
            if (BuildConfig.DEBUG && intent != null) {
                e.testWebSeedOnly = intent.getBooleanExtra("webSeedOnly", false);
                e.testPeers.clear();
                String peer = intent.getStringExtra("directPeer");
                if (peer != null && peer.lastIndexOf(':') > 0)
                    e.testPeers.add(new TcpEndpoint(peer.substring(0, peer.lastIndexOf(':')), Integer.parseInt(peer.substring(peer.lastIndexOf(':') + 1))));
            }
            download(e);
        } finally {
            synchronized (controls) {
                if (restartRequested && !destroyed && !e.pausedByUser() && !e.waiting().isEmpty()) {
                    submit(e, intent);
                } else {
                    worker = false;
                    if (!destroyed) finishDownload(e);
                }
            }
        }
    }

    private void finishDownload(LibraryEngine e) {
        boolean retry = defer && !timedOut && !e.pausedByUser() && !e.waiting().isEmpty();
        if (job != null) {
            e.setWaitingForNetwork(retry);
            getSystemService(NotificationManager.class).cancel(1);
            if (retry) notifyWaiting(this, e);
            jobFinished(job, retry);
            job = null;
        } else if (latestStartId != 0) {
            if (retry) schedule(this, e);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelfResult(latestStartId);
            latestStartId = 0;
        }
    }

    private void download(LibraryEngine e) {
        String finalMessage = null;
        try {
            checkNetwork(LibraryEngine.network(this));
            if (stopRequested) return;
            e.start();
            long lastDone = -1, lastProgress = System.currentTimeMillis(), lastFallback = 0;
            boolean checked = false;
            Set<String> attempted = new HashSet<>();
            while (!stopRequested) {
                if (e.waiting().isEmpty() && !e.pausedModules().isEmpty()) {
                    // Every subject left was paused one by one: nothing to fetch, so stop like a manual pause.
                    e.setPausedByUser(true);
                    e.log("All remaining subjects are paused");
                    break;
                }
                TorrentStatus s = e.status();
                if (s == null) break;
                boolean checking = s.state() == TorrentStatus.State.CHECKING_FILES || s.state() == TorrentStatus.State.CHECKING_RESUME_DATA;
                if (!checking && !checked) { checked = true; e.unverifyIncomplete(); }
                if (!checking && e.verifyDownloads(attempted, () -> stopRequested,
                        m -> updateNote(getString(R.string.check_subject, m.title(this)), -1))) {
                    if (stopRequested) break;
                    boolean good = e.waiting().isEmpty();
                    boolean pausedLeft = !e.pausedModules().isEmpty();
                    if (good && pausedLeft) e.setPausedByUser(true);
                    e.log(!good ? "Some subjects could not be checked. Download again to repair"
                            : pausedLeft ? "Downloaded and checked; the paused subjects are waiting for you"
                            : "All selected subjects downloaded and checked");
                    e.setPausedByLimit(false);
                    break;
                }
                if (!waitFor(2000)) break;
                long[] wp = e.wantedProgress();
                long done = wp[0], total = Math.max(1, wp[1]);
                int pct = (int) (100 * done / total);
                int peers = s.numPeers();
                updateNote(getString(R.string.download_note, pct, gb(total), speed(s.downloadPayloadRate()),
                        getResources().getQuantityString(R.plurals.peer_count, peers, peers)), pct);
                if (done != lastDone) { lastDone = done; lastProgress = System.currentTimeMillis(); }
                boolean stuck = !checking && System.currentTimeMillis() - lastProgress > 45_000;
                if (stuck && System.currentTimeMillis() - lastFallback > 10 * 60_000) {
                    lastFallback = System.currentTimeMillis();
                    e.log("Other copies are slow; trying the Internet Archive");
                    long[] wpWeb = e.wantedProgress();
                    long wTotal = Math.max(1, wpWeb[1]);
                    int wPct = wpWeb[1] > 0 ? (int) (100 * wpWeb[0] / wTotal) : -1;
                    updateNote(getString(R.string.fetching_archive), wPct);
                    try {
                        int n = e.fetchFromWebSeed((dBytes, tBytes, rate, file) -> {
                            long t = Math.max(1, tBytes);
                            int p = (int) Math.max(0, Math.min(100, 100 * dBytes / t));
                            updateNote(getString(R.string.download_note, p, gb(t), speed(rate),
                                    getString(R.string.internet_archive)), p);
                        });
                        e.log("Got " + n + " file(s) from the Internet Archive; checking them");
                    } catch (InterruptedException ex) {
                        throw ex;
                    } catch (Exception ex) {
                        e.log("Internet Archive copy not available (" + ex.getMessage() + "); carrying on with other copies");
                    }
                    checked = false;
                    attempted.clear();
                    lastProgress = System.currentTimeMillis();
                }
            }
        } catch (InterruptedException ex) {
            if (!stopRequested) finalMessage = "Download interrupted; you can resume it";
        } catch (Exception ex) {
            if (!stopRequested) finalMessage = "Download stopped: " + (ex.getMessage() != null ? ex.getMessage() : ex.toString());
        } finally {
            e.stop();
            if (finalMessage != null) e.log(finalMessage);
        }
    }

    static String speed(long bytesPerSecond) {
        if (bytesPerSecond >= 1_000_000) return String.format(java.util.Locale.getDefault(), "%.1f MB/s", bytesPerSecond / 1e6);
        if (bytesPerSecond >= 1_000) return String.format(java.util.Locale.getDefault(), "%.0f KB/s", bytesPerSecond / 1e3);
        return bytesPerSecond + " B/s";
    }

    /** Short waits keep pause responsive without interrupting a resume-data write. */
    private boolean waitFor(long millis) throws InterruptedException {
        long end = System.currentTimeMillis() + millis;
        while (!stopRequested && System.currentTimeMillis() < end) Thread.sleep(Math.min(250, Math.max(1, end - System.currentTimeMillis())));
        return !stopRequested;
    }

    private void notifyTimeLimit(LibraryEngine e) {
        e.setPausedByLimit(true);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setContentTitle(getString(R.string.download_paused))
                .setContentText(getString(R.string.download_limit))
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentIntent(NotificationIntents.downloads(this))
                .setAutoCancel(true)
                .build();
        getSystemService(NotificationManager.class).notify(2, n);
    }

    @Override public void onTimeout(int startId, int fgsType) {
        LibraryEngine e = LibraryEngine.get(this);
        e.log("Android's background time limit was reached; open the app to continue");
        synchronized (controls) {
            timedOut = stopRequested = true;
            restartRequested = false;
            // Android allows only a few seconds to stop. TorrentWork keeps the reservation
            // through the resume write and native shutdown, even after onDestroy.
            latestStartId = 0;
            e.setWaitingForNetwork(false);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            if (!e.pausedByUser() && !e.waiting().isEmpty()) notifyTimeLimit(e);
            e.cancelTransfers();
        }
    }

    @Override public void onDestroy() {
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
        synchronized (controls) {
            destroyed = stopRequested = true;
            restartRequested = false;
            if (worker) LibraryEngine.get(this).cancelTransfers();
            worker = false;
            if (instance == this) instance = null;
        }
        super.onDestroy();
    }
}
