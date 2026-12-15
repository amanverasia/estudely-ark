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
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Runs the {@link PackServer} and its NSD advertisement while the user shares the library with another
 * phone. The service, not the screen, owns the optional local-only hotspot and idle timer.
 */
public class PackServerService extends Service {
    static final String CHANNEL = "sharing";
    static final String ACTION_START = "cc.esdy.ark.START_SHARING";
    static final String ACTION_STOP = "cc.esdy.ark.STOP_SHARING";
    static final String EXTRA_IDS = "ids";
    static final String EXTRA_CODE = "code";
    private static final int NOTIFICATION_ID = 4;
    private static final String HOTSPOT = "hotspot", APK = "apk", IDLE = "idle";

    private static volatile boolean running;
    private static volatile String code = "";
    private static volatile int port = -1;
    private static volatile PackServer live;
    private static volatile String ssid, password;
    private static volatile boolean offeringApk, offeringBooks, creatingHotspot;
    private static volatile int idleMinutes;

    private PackServer server;
    private ShareHotspot hotspot;
    private Thread startup;
    private boolean destroyed;
    private NsdDiscovery nsd;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable idleCheck = new Runnable() {
        @Override public void run() {
            if (!running || server == null) return;
            if (!server.isRunning() || server.beginIdleShutdown(idleMinutes * 60_000L)) {
                stopSelf();
                return;
            }
            handler.postDelayed(this, 5_000);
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
        return localAddresses(c);
    }

    private static List<LocalAddress.Candidate> localAddresses(Context c) {
        List<LocalAddress.Candidate> found = LocalAddress.choose(candidates(c));
        found.removeIf(a -> !LocalAddress.privateIpv4(a.address));
        if (creatingHotspot) {
            // A concurrent Wi-Fi client can be on an entirely different network from the hotspot.
            found.removeIf(a -> a.kind != LocalAddress.Kind.HOTSPOT && a.kind != LocalAddress.Kind.OTHER);
        }
        return found;
    }

    static String url(LocalAddress.Candidate a) {
        return "http://" + a.address + ":" + port;
    }

    public static String code() {
        return code;
    }

    static String ssid() { return ssid; }
    static String password() { return password; }
    static int port() { return port; }
    static boolean hasApk() { return offeringApk; }
    static boolean hasBooks() { return offeringBooks; }
    static int idleMinutes() { return idleMinutes; }
    static String room(LocalAddress.Candidate address) {
        PackServer s = live;
        return s != null && offeringBooks ? url(address) + "/s/" + s.token() + "/" : "";
    }
    static int visitors() {
        PackServer s = live;
        return s == null ? 0 : s.visitorCount();
    }
    static boolean canOfferApk(Context c) {
        String[] splits = c.getApplicationInfo().splitSourceDirs;
        return splits == null || splits.length == 0;
    }

    public static void start(Context c, ArrayList<String> ids, String code) {
        start(c, ids, code, false, false, 10);
    }

    static void start(Context c, ArrayList<String> ids, String code, boolean hotspot, boolean apk, int minutes) {
        c.startForegroundService(new Intent(c, PackServerService.class).setAction(ACTION_START)
                .putExtra(HOTSPOT, hotspot).putExtra(APK, apk).putExtra(IDLE, minutes)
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
            int minutes = intent.getIntExtra(IDLE, 10);
            idleMinutes = minutes == 5 || minutes == 30 ? minutes : 10;
            offeringApk = intent.getBooleanExtra(APK, false) && canOfferApk(this);
            offeringBooks = !ids.isEmpty();
            creatingHotspot = intent.getBooleanExtra(HOTSPOT, false);
            if (!offeringBooks && !offeringApk) { stopSelf(); return START_NOT_STICKY; }
            File apk = offeringApk ? new File(getApplicationInfo().sourceDir) : null;
            startup = new Thread(() -> prepare(engine, ids, givenCode, apk), "ark-share-start");
            if (creatingHotspot) {
                hotspot = ShareHotspot.start(this, new ShareHotspot.Callback() {
                    @Override public void started(String name, String key) {
                        if (destroyed) return;
                        ssid = name;
                        password = key;
                        startup.start();
                    }
                    @Override public void failed(String reason) {
                        if (destroyed) return;
                        android.widget.Toast.makeText(PackServerService.this, reason, android.widget.Toast.LENGTH_LONG).show();
                        stopSelf();
                    }
                });
            } else startup.start();
        } catch (RuntimeException e) {
            failed(e);
        }
        return START_NOT_STICKY;
    }

    private void prepare(LibraryEngine engine, List<String> ids, String givenCode, File apk) {
        try {
            Map<String, File> files = NearbyOffer.files(engine.catalog, engine.verified(), new HashSet<>(ids),
                    engine.packDir(), engine.torrentIndex());
            if (Thread.currentThread().isInterrupted()) return;
            if (files.isEmpty() && apk == null) throw new IOException("No saved items to share");
            if (apk != null && !apk.isFile()) throw new IOException("This installation cannot be shared");
            byte[] manifest = readAsset("MANIFEST.tsv", PackImport.MAX_MANIFEST_BYTES);
            byte[] signature = readAsset("MANIFEST.tsv.sig", PackImport.MAX_SIG_BYTES);
            if (files.keySet().stream().anyMatch(path -> path.endsWith(".zim")))
                new org.kiwix.libkiwix.JNIKiwix(getApplicationContext());
            List<LocalAddress.Candidate> found = localAddresses(this);
            if (Thread.currentThread().isInterrupted()) return;
            PackServer opened = new PackServer(AppSettings.sharingPort(this), files, manifest, signature, givenCode, apk, this);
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
        if (destroyed) return;
        try {
            live = server;
            port = server.port();
            code = givenCode;
            if (offeringBooks) {
                nsd = new NsdDiscovery(this);
                nsd.register("Estudely Ark (" + Build.MODEL + ")", server.port());
            }
            getSystemService(NotificationManager.class).notify(NOTIFICATION_ID,
                    note(found.isEmpty() ? getString(R.string.wifi_to_share) : getString(R.string.share_address, url(found.get(0)))));
            handler.postDelayed(idleCheck, 5_000);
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

    private byte[] readAsset(String name, int limit) throws IOException {
        try (java.io.InputStream in = getAssets().open(name)) {
            return BoundedInput.read(in, name, limit);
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
        live = null;
        ssid = password = null;
        creatingHotspot = offeringApk = offeringBooks = false;
        handler.removeCallbacksAndMessages(null);
        if (nsd != null) {
            nsd.unregister();
            nsd.stopDiscovery();
        }
        if (server != null) server.close();
        if (hotspot != null) hotspot.close();
        server = null;
        running = false;
        super.onDestroy();
    }
}
