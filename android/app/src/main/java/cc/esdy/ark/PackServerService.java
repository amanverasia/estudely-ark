package cc.esdy.ark;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.io.File;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Runs the {@link PackServer} and its NSD advertisement while the user shares the library with another
 * phone. Foreground service with a Stop action and a ten-minute timeout between requests.
 */
public class PackServerService extends Service {
    static final String CHANNEL = "sharing";
    static final String ACTION_START = "cc.esdy.ark.START_SHARING";
    static final String ACTION_STOP = "cc.esdy.ark.STOP_SHARING";
    static final String EXTRA_IDS = "ids";
    static final String EXTRA_CODE = "code";
    private static final int NOTIFICATION_ID = 4;
    private static final long IDLE_LIMIT = 10 * 60 * 1000L;

    private static volatile boolean running;
    private static volatile String code = "";
    private static volatile int port = -1;

    private PackServer server;
    private Thread startup;
    private boolean destroyed;
    private NsdDiscovery nsd;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable idleCheck = new Runnable() {
        @Override public void run() {
            if (!running || server == null) return;
            if (server.beginIdleShutdown(IDLE_LIMIT)) {
                stopSelf();
                return;
            }
            handler.postDelayed(this, 30_000);
        }
    };

    public static boolean isRunning() {
        return running;
    }

    /**
     * Addresses another phone can use to reach this one, best first, like {@code http://192.168.1.5:8080},
     * each with what it is (Wi-Fi, this phone's hotspot...). Read live, so a change of Wi-Fi shows up.
     * Empty when not sharing or when no Wi-Fi, hotspot or other local network is up.
     */
    public static List<LocalAddress.Candidate> addresses(Context c) {
        int p = port;
        if (!running || p < 0) return new ArrayList<>();
        return LocalAddress.choose(candidates(c));
    }

    static String url(LocalAddress.Candidate a) {
        return "http://" + a.address + ":" + port;
    }

    public static String code() {
        return code;
    }

    public static void start(Context c, ArrayList<String> ids, String code) {
        c.startForegroundService(new Intent(c, PackServerService.class).setAction(ACTION_START)
                .putStringArrayListExtra(EXTRA_IDS, ids).putExtra(EXTRA_CODE, code));
    }

    public static void stop(Context c) {
        c.startService(new Intent(c, PackServerService.class).setAction(ACTION_STOP));
    }

    /** Every IPv4 address on this phone, tagged with its link type; {@link LocalAddress#choose} filters them. */
    static List<LocalAddress.Candidate> candidates(Context c) {
        List<LocalAddress.Candidate> out = new ArrayList<>();
        Set<String> known = new HashSet<>();
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        if (cm != null) {
            for (Network n : cm.getAllNetworks()) {
                LinkProperties lp = cm.getLinkProperties(n);
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (lp == null || nc == null) continue;
                LocalAddress.Kind kind = nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? LocalAddress.Kind.VPN
                        : nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? LocalAddress.Kind.WIFI
                        : nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? LocalAddress.Kind.ETHERNET
                        : nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? LocalAddress.Kind.CELLULAR
                        : LocalAddress.Kind.OTHER;
                if (lp.getInterfaceName() != null) known.add(lp.getInterfaceName());
                for (LinkAddress la : lp.getLinkAddresses())
                    if (la.getAddress() instanceof Inet4Address)
                        out.add(new LocalAddress.Candidate(lp.getInterfaceName(), la.getAddress().getHostAddress(), kind));
            }
        }
        // The phone's own hotspot and tethering interfaces are not ConnectivityManager networks.
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (known.contains(ni.getName()) || !ni.isUp() || ni.isLoopback()) continue;
                LocalAddress.Kind kind = LocalAddress.interfaceKind(ni.getName());
                if (kind == null) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (a instanceof Inet4Address) out.add(new LocalAddress.Candidate(ni.getName(), a.getHostAddress(), kind));
            }
        } catch (Exception e) {
            android.util.Log.w("EstudelyArk", "share: could not list network interfaces", e);
        }
        return out;
    }

    @Override public IBinder onBind(Intent i) {
        return null;
    }

    private Notification note(String text) {
        PendingIntent open = NotificationIntents.openMainActivity(this);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, PackServerService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, getString(R.string.stop), stop).build())
                .setOngoing(true)
                .build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, getString(R.string.sharing), NotificationManager.IMPORTANCE_LOW));
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIFICATION_ID, note(getString(R.string.start_share)), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NOTIFICATION_ID, note(getString(R.string.start_share)));
        if (running) return START_NOT_STICKY;
        if (intent == null) {
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        ArrayList<String> ids = intent.getStringArrayListExtra(EXTRA_IDS);
        String givenCode = intent.getStringExtra(EXTRA_CODE);
        if (ids == null || givenCode == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        LibraryEngine engine = LibraryEngine.get(this);
        try {
            // Reserve sharing under the same lock used to move the library or remove a subject.
            synchronized (engine) {
                if (!engine.importAllowed()) {
                    android.widget.Toast.makeText(this,
                            getString(R.string.pause_to_share),
                            android.widget.Toast.LENGTH_LONG).show();
                    stopSelf();
                    return START_NOT_STICKY;
                }
                running = true;
            }
            startup = new Thread(() -> prepare(engine, ids, givenCode), "ark-share-start");
            startup.start();
        } catch (RuntimeException e) {
            failed(e);
        }
        return START_NOT_STICKY;
    }

    private void prepare(LibraryEngine engine, List<String> ids, String givenCode) {
        try {
            Map<String, File> files = sharedFiles(engine, new HashSet<>(ids));
            if (Thread.currentThread().isInterrupted()) return;
            if (files.isEmpty()) throw new IOException("No saved subjects to share");
            byte[] manifest = read(new File(engine.packDir(), "MANIFEST.tsv"), PackImport.MAX_MANIFEST_BYTES);
            byte[] signature = read(new File(engine.packDir(), "MANIFEST.tsv.sig"), PackImport.MAX_SIG_BYTES);
            List<LocalAddress.Candidate> found = LocalAddress.choose(candidates(this));
            if (Thread.currentThread().isInterrupted()) return;
            PackServer opened = new PackServer(AppSettings.sharingPort(this), files, manifest, signature, givenCode);
            // Stop can arrive before the main-thread callback. Give onDestroy
            // ownership of the socket before posting, or close it ourselves.
            synchronized (this) {
                if (destroyed) { opened.close(); return; }
                server = opened;
                handler.post(() -> announce(givenCode, found));
            }
        } catch (Exception e) {
            handler.post(() -> { if (!destroyed) failed(e); });
        }
    }

    private void announce(String givenCode, List<LocalAddress.Candidate> found) {
        try {
            code = givenCode;
            port = server.port();
            nsd = new NsdDiscovery(this);
            nsd.register("Estudely Ark (" + Build.MODEL + ")", server.port());
            getSystemService(NotificationManager.class).notify(NOTIFICATION_ID,
                    note(found.isEmpty() ? getString(R.string.wifi_to_share) : getString(R.string.share_address, url(found.get(0)))));
            handler.postDelayed(idleCheck, 30_000);
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    private void failed(Exception e) {
        android.util.Log.w("EstudelyArk", "share: could not start", e);
        if (e instanceof java.net.BindException)
            android.widget.Toast.makeText(this, R.string.port_error, android.widget.Toast.LENGTH_LONG).show();
        port = -1;
        stopSelf();
    }

    /** The verified files of the chosen subjects, keyed by pack-relative path. */
    private static Map<String, File> sharedFiles(LibraryEngine engine, Set<String> chosen) {
        Map<String, File> out = new LinkedHashMap<>();
        chosen.retainAll(engine.verified());
        File pack = engine.packDir();
        for (String rel : engine.torrentIndex().keySet()) {
            if (Thread.currentThread().isInterrupted()) break;
            ModuleCatalog.Module m = engine.catalog.find(ModuleCatalog.folderOf(rel));
            if (m == null || !chosen.contains(m.id)) continue;
            File f = new File(pack, rel);
            if (f.isFile()) out.put(rel, f);
        }
        return out;
    }

    private static byte[] read(File f, int limit) throws IOException {
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            return BoundedInput.read(in, f.getName(), limit);
        }
    }

    @Override public void onTimeout(int startId, int fgsType) {
        stopSelf();
    }

    @Override public void onDestroy() {
        synchronized (this) {
            destroyed = true;
            if (startup != null) startup.interrupt();
        }
        port = -1;
        code = "";
        handler.removeCallbacksAndMessages(null);
        if (nsd != null) {
            nsd.unregister();
            nsd.stopDiscovery();
        }
        if (server != null) server.close();
        server = null;
        running = false;
        super.onDestroy();
    }
}
