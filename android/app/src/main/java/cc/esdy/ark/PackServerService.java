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
 * phone. Foreground service with a Stop action; stops after ten minutes without a request.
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
    private NsdDiscovery nsd;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable idleCheck = new Runnable() {
        @Override public void run() {
            if (!running || server == null) return;
            if (server.idleMillis() > IDLE_LIMIT) {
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
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, PackServerService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setContentTitle("Estudely Ark")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .setOngoing(true)
                .build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Sharing", NotificationManager.IMPORTANCE_LOW));
        if (intent == null || running) return START_NOT_STICKY;
        ArrayList<String> ids = intent.getStringArrayListExtra(EXTRA_IDS);
        String givenCode = intent.getStringExtra(EXTRA_CODE);
        if (ids == null || givenCode == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIFICATION_ID, note("Starting sharing"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NOTIFICATION_ID, note("Starting sharing"));
        LibraryEngine engine = LibraryEngine.get(this);
        try {
            if (!engine.importAllowed()) throw new IOException("Finish downloads, imports or library moves first");
            Map<String, File> files = sharedFiles(engine, new HashSet<>(ids));
            if (files.isEmpty()) throw new IOException("No saved subjects to share");
            byte[] manifest = read(new File(engine.packDir(), "MANIFEST.tsv"));
            byte[] signature = read(new File(engine.packDir(), "MANIFEST.tsv.sig"));
            server = new PackServer(8080, files, manifest, signature, givenCode);
            code = givenCode;
            port = server.port();
            nsd = new NsdDiscovery(this);
            nsd.register("Estudely Ark (" + Build.MODEL + ")", server.port());
            running = true;
            List<LocalAddress.Candidate> found = addresses(this);
            getSystemService(NotificationManager.class).notify(NOTIFICATION_ID,
                    note(found.isEmpty() ? "Sharing. Connect to Wi-Fi or turn on the hotspot" : "Sharing at " + url(found.get(0))));
            handler.postDelayed(idleCheck, 30_000);
        } catch (Exception e) {
            android.util.Log.w("EstudelyArk", "share: could not start", e);
            port = -1;
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    /** The verified files of the chosen subjects, keyed by pack-relative path. */
    private static Map<String, File> sharedFiles(LibraryEngine engine, Set<String> chosen) {
        Map<String, File> out = new LinkedHashMap<>();
        Set<String> verified = engine.verified();
        for (ModuleCatalog.Module m : engine.catalog.modules) {
            if (!chosen.contains(m.id) || !verified.contains(m.id)) continue;
            for (int i = 0; i < engine.ti.files().numFiles(); i++) {
                if (engine.ti.files().padFileAt(i)) continue;
                String rel = engine.rel(i);
                if (rel == null || !m.contains(rel)) continue;
                File f = new File(engine.storageRoot(), engine.ti.files().filePath(i));
                if (f.isFile()) out.put(rel, f);
            }
        }
        return out;
    }

    private static byte[] read(File f) throws IOException {
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            return LibraryEngine.readAll(in);
        }
    }

    @Override public void onDestroy() {
        running = false;
        port = -1;
        code = "";
        handler.removeCallbacksAndMessages(null);
        if (nsd != null) {
            nsd.unregister();
            nsd.stopDiscovery();
        }
        if (server != null) server.close();
        server = null;
        super.onDestroy();
    }
}
