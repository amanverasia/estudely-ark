package cc.esdy.ark;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.IBinder;

import java.util.ArrayList;

/**
 * Copies a chosen subset of a verified pack from a USB drive or SD card into the library.
 *
 * <p>The service re-verifies the manifest (the drive could have changed after the sheet was shown), then
 * copies with per-file SHA-256, read-back and atomic renames. It releases the persisted URI grant when it
 * ends. Progress is exposed through static fields so the activity can show it without binding.
 */
public class ImportService extends Service {
    static final String CHANNEL = "imports";
    static final String ACTION_START = "cc.esdy.ark.IMPORT_PACK";
    static final String ACTION_CANCEL = "cc.esdy.ark.CANCEL_IMPORT";
    static final String EXTRA_TREE = "tree";
    static final String EXTRA_ROOT = "root";
    static final String EXTRA_IDS = "ids";
    static final String EXTRA_HTTP = "http";
    private static final int NOTIFICATION_ID = 3;

    private static volatile boolean running, cancelRequested;
    private static volatile String progressText = "";
    private static volatile int progressPercent = -1;
    private static volatile PackImport.Summary lastSummary;

    public static boolean isRunning() {
        return running;
    }

    public static boolean isCancelRequested() {
        return cancelRequested;
    }

    public static String progressText() {
        return progressText;
    }

    public static int progressPercent() {
        return progressPercent;
    }

    /** The finished import's summary once, then null (the activity shows it in a dialog). */
    public static PackImport.Summary takeSummary() {
        PackImport.Summary s = lastSummary;
        lastSummary = null;
        return s;
    }

    public static void start(Context c, Uri tree, ArrayList<String> ids) {
        start(c, tree, tree, ids);
    }

    public static void start(Context c, Uri tree, Uri root, ArrayList<String> ids) {
        Intent i = new Intent(c, ImportService.class).setAction(ACTION_START)
                .setData(tree)
                .putExtra(EXTRA_ROOT, (root != null ? root : tree).toString())
                .putStringArrayListExtra(EXTRA_IDS, ids);
        c.startForegroundService(i);
    }

    /** Copies from another phone's PackServer over the local network; no tree grant is involved. */
    public static void startHttp(Context c, String base, ArrayList<String> ids) {
        Intent i = new Intent(c, ImportService.class).setAction(ACTION_START)
                .putExtra(EXTRA_HTTP, base)
                .putStringArrayListExtra(EXTRA_IDS, ids);
        c.startForegroundService(i);
    }

    public static void cancel(Context c) {
        cancelRequested = true;
        if (!running) return;
        c.startService(new Intent(c, ImportService.class).setAction(ACTION_CANCEL));
    }

    @Override public IBinder onBind(Intent i) {
        return null;
    }

    private Notification note(String text, int pct) {
        PendingIntent content = NotificationIntents.openMainActivity(this);
        PendingIntent cancel = PendingIntent.getService(this, 1,
                new Intent(this, ImportService.class).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(content)
                .addAction(new Notification.Action.Builder(null, getString(R.string.cancel), cancel).build())
                .setOngoing(true);
        if (pct >= 0) b.setProgress(100, pct, false);
        return b.build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            cancelRequested = true;
            return START_NOT_STICKY;
        }
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, getString(R.string.imports), NotificationManager.IMPORTANCE_LOW));
        if (android.os.Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, note(getString(R.string.prepare_import), -1), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NOTIFICATION_ID, note(getString(R.string.prepare_import), -1));
        if (running || intent == null) return START_NOT_STICKY;
        Uri tree = intent.getData();
        String rootExtra = intent.getStringExtra(EXTRA_ROOT);
        Uri root = rootExtra != null ? Uri.parse(rootExtra) : tree;
        String http = intent.getStringExtra(EXTRA_HTTP);
        ArrayList<String> ids = intent.getStringArrayListExtra(EXTRA_IDS);
        if ((tree == null && http == null) || ids == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        LibraryEngine engine = LibraryEngine.get(this);
        String blocked = null;
        synchronized (engine) {
            // Re-check at service admission and reserve the library before the copy worker can start.
            if (engine.importAllowed()) running = true;
            else if (PackServerService.isRunning()) blocked = getString(R.string.stop_before_import);
            else if (engine.isRechecking()) blocked = getString(R.string.check_wait);
            else if (engine.isMoving() || LibraryMoveService.isRunning()) blocked = getString(R.string.move_wait);
            else if (!engine.storageAvailable()) blocked = getString(R.string.storage_first);
            else blocked = getString(R.string.pause_torrent);
        }
        if (blocked != null) {
            if (tree != null) releaseTree(tree);
            android.widget.Toast.makeText(this, blocked, android.widget.Toast.LENGTH_LONG).show();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        cancelRequested = false;
        progressText = getString(R.string.preparing_import);
        progressPercent = -1;
        try {
            new Thread(() -> run(engine, tree, root, http, ids), "ark-import").start();
        } catch (RuntimeException | Error e) {
            finish(tree, null);
            throw e;
        }
        return START_NOT_STICKY;
    }

    /** Android's foreground-service limit: treat it like Cancel. */
    @Override public void onTimeout(int startId, int fgsType) {
        cancelRequested = true;
        stopSelf();
    }

    private void run(LibraryEngine engine, Uri tree, Uri root, String http, ArrayList<String> ids) {
        PackImport.Summary summary = null;
        try {
            PackImport.Source source = http != null ? new HttpPackSource(http)
                    : new SafPackSource(this, root != null ? root : tree);
            PackImport.Manifest manifest = PackImport.readAndVerify(source, SshSig.releaseKey());
            PackImport.checkCompatible(manifest, engine.torrentIndex());
            java.util.List<PackImport.SubjectPlan> plans = PackImport.plan(manifest, engine.catalog,
                    engine.packDir(), source, engine.verified());
            java.util.Set<String> chosen = new java.util.HashSet<>(ids);
            java.util.List<PackImport.SubjectPlan> wanted = new java.util.ArrayList<>();
            for (PackImport.SubjectPlan p : plans) if (chosen.contains(p.module.id)) wanted.add(p);
            engine.prepareImport();
            summary = PackImport.copy(manifest, wanted, source, engine.packDir(), new PackImport.Progress() {
                private long lastNote;
                private int lastPercent = -1;

                @Override public void subject(String id, PackImport.Status status) {
                    ModuleCatalog.Module m = engine.catalog.find(id);
                    progressText = getString(R.string.copy_subject, m == null ? id : m.title(ImportService.this));
                    notifyProgress(-1, false);
                }

                @Override public void file(String id, String rel, long done, long total) {
                    int pct = total <= 0 ? 0 : (int) Math.min(100, done * 100 / total);
                    progressPercent = pct;
                    progressText = getString(R.string.copy_file, rel.substring(rel.lastIndexOf('/') + 1), pct);
                    notifyProgress(pct, false);
                }

                @Override public boolean cancelled() {
                    return cancelRequested;
                }

                private void notifyProgress(int pct, boolean force) {
                    long now = System.currentTimeMillis();
                    if (!force && now - lastNote < 500 && pct == lastPercent) return;
                    lastNote = now;
                    lastPercent = pct;
                    getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, note(progressText, pct));
                }
            }, engine::markImported);
            if (summary.cancelled) progressText = getString(R.string.import_cancelled);
            else progressText = getResources().getQuantityString(R.plurals.imported, summary.imported, summary.imported);
        } catch (Exception e) {
            android.util.Log.w("EstudelyArk", "import failed", e);
            summary = new PackImport.Summary();
            summary.failed = 1;
            progressText = getString(R.string.import_error, e.getMessage());
        } finally {
            finish(tree, summary);
        }
    }

    private void finish(Uri tree, PackImport.Summary summary) {
        try {
            if (summary != null) lastSummary = summary;
            if (tree != null) releaseTree(tree);
        } finally {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            } finally {
                running = false;
            }
        }
    }

    private void releaseTree(Uri tree) {
        try {
            getContentResolver().releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // Nothing persisted (the picker may not offer persistable grants).
        }
        getSharedPreferences("library", MODE_PRIVATE).edit().remove("importTree").apply();
    }

    /** Releases a grant left behind by a process death mid-import. */
    static void releaseOrphan(Context c, Uri tree) {
        try {
            c.getContentResolver().releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
        }
        c.getSharedPreferences("library", Context.MODE_PRIVATE).edit().remove("importTree").apply();
    }

    static Uri savedTree(Context c) {
        String s = c.getSharedPreferences("library", Context.MODE_PRIVATE).getString("importTree", null);
        return s == null ? null : Uri.parse(s);
    }

    static void saveTree(Context c, Uri tree) {
        c.getSharedPreferences("library", Context.MODE_PRIVATE).edit().putString("importTree", tree.toString()).apply();
    }
}
