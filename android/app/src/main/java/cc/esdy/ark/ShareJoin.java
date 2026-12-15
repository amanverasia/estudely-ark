package cc.esdy.ark;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.List;

/**
 * One user-initiated connection. Retain the handle during inspection AND import; close it on
 * cancellation or completion. Open each HTTP connection on the returned Network, never bind the
 * process. Needs ACCESS_NETWORK_STATE and, for hotspots, CHANGE_NETWORK_STATE, ACCESS_WIFI_STATE,
 * CHANGE_WIFI_STATE and the runtime permissions described by {@link ShareHotspot}.
 *
 * Android 10+ releases the specifier with the request. Android 8/9 temporarily switches the phone's
 * Wi-Fi; forgetting the new configuration and restoring the old connection are best-effort on close.
 * If the process is killed, a legacy saved network may need forgetting in Wi-Fi settings. On failure
 * the user can join manually, then use the existing address and code flow.
 */
@SuppressWarnings("deprecation")
final class ShareJoin implements AutoCloseable {
    interface Callback {
        void connected(Network network);
        void failed(String reason);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context app;
    private final String host;
    private final Runnable timeout = () -> fail(R.string.ark_join_unavailable);
    private Callback callback;
    private ConnectivityManager connectivity;
    private WifiManager wifi;
    private boolean registered, closed;
    private Network selected;
    private int previous = -1, temporary = -1, legacyTarget = -1;

    private ShareJoin(Context context, ShareQr qr, Callback callback) {
        app = context.getApplicationContext();
        host = qr.host;
        this.callback = callback;
    }

    /**
     * Exactly one asynchronous result on the main thread unless cancelled. Start from visible UI:
     * Android 10+ can show a system consent sheet. With no SSID, only observe existing LAN links.
     */
    static ShareJoin start(Context context, ShareQr qr, Callback callback) {
        ShareJoin join = new ShareJoin(context, qr, callback);
        join.main.post(() -> join.request(qr));
        return join;
    }

    private void request(ShareQr qr) {
        if (closed) return;
        connectivity = app.getSystemService(ConnectivityManager.class);
        if (connectivity == null) {
            fail(R.string.ark_join_unavailable);
            return;
        }
        NetworkRequest.Builder request = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        try {
            if (qr.ssid == null) {
                request.addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET);
                connectivity.registerNetworkCallback(request.build(), events, main);
            } else {
                wifi = app.getSystemService(WifiManager.class);
                if (wifi == null || !wifi.isWifiEnabled()) {
                    fail(R.string.ark_join_enable_wifi);
                    return;
                }
                if (Build.VERSION.SDK_INT >= 29) {
                    request.setNetworkSpecifier(new WifiNetworkSpecifier.Builder()
                            .setSsid(qr.ssid).setWpa2Passphrase(qr.password).build());
                } else if (!joinLegacy(qr)) {
                    return;
                }
                connectivity.requestNetwork(request.build(), events, main);
            }
            registered = true;
            main.postDelayed(timeout, qr.ssid == null ? 5_000 : 60_000);
        } catch (SecurityException denied) {
            fail(qr.ssid == null ? R.string.ark_join_unavailable : ShareHotspot.permissionError());
        } catch (RuntimeException unavailable) {
            fail(R.string.ark_join_unavailable);
        }
    }

    /** On 8/9, never replace a saved network or remove one we did not create. */
    private boolean joinLegacy(ShareQr qr) {
        if (app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            fail(R.string.ark_hotspot_location);
            return false;
        }
        previous = currentId();
        List<WifiConfiguration> known = wifi.getConfiguredNetworks();
        if (known == null) {
            fail(R.string.ark_join_unavailable);
            return false;
        }
        for (WifiConfiguration saved : known) {
            if (!ShareLink.sameSsid(saved.SSID, qr.ssid)) continue;
            if (previous >= 0 && previous == saved.networkId) {
                legacyTarget = previous;
                return true;
            }
            fail(R.string.ark_join_saved);
            return false;
        }
        WifiConfiguration config = new WifiConfiguration();
        config.SSID = "\"" + qr.ssid + "\"";
        config.preSharedKey = "\"" + qr.password + "\"";
        config.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
        int id = wifi.addNetwork(config);
        if (id < 0) {
            fail(R.string.ark_join_unavailable);
            return false;
        }
        for (WifiConfiguration saved : known) {
            if (saved.networkId == id) {
                fail(R.string.ark_join_saved);
                return false;
            }
        }
        temporary = legacyTarget = id;
        if (wifi.enableNetwork(id, true)) return true;
        fail(R.string.ark_join_unavailable);
        return false;
    }

    private int currentId() {
        WifiInfo current = wifi.getConnectionInfo();
        return current == null ? -1 : current.getNetworkId();
    }

    private final ConnectivityManager.NetworkCallback events = new ConnectivityManager.NetworkCallback() {
        // Since API 26 a new Network gets its link properties after onAvailable. Wait for an address;
        // the old Wi-Fi may also fire callbacks while Android 8/9 is switching to the temporary network.
        @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
            if (closed || (selected != null && !selected.equals(network))) return;
            try {
                if (legacyTarget >= 0 && currentId() != legacyTarget) {
                    if (selected != null) close();
                    return;
                }
            } catch (RuntimeException denied) {
                fail(ShareHotspot.permissionError());
                return;
            }
            for (LinkAddress address : properties.getLinkAddresses()) {
                if (!ShareLink.onLink(host, address.getAddress(), address.getPrefixLength())) continue;
                if (selected == null) {
                    selected = network;
                    main.removeCallbacks(timeout);
                    Callback listener = callback;
                    callback = null; // Do not retain the requesting Activity for a long service import.
                    listener.connected(network);
                }
                return;
            }
            if (selected != null) close();
        }

        @Override public void onUnavailable() { fail(R.string.ark_join_unavailable); }

        @Override public void onLost(Network network) {
            // A bound request on a lost network fails normally. Never retry over the default route.
            if (network.equals(selected)) close();
        }
    };

    private void fail(int reason) {
        Callback listener = callback;
        close();
        if (listener != null) listener.failed(app.getString(reason));
    }

    @Override public void close() {
        if (Looper.myLooper() != main.getLooper()) {
            main.post(this::close);
            return;
        }
        if (closed) return;
        closed = true;
        callback = null;
        main.removeCallbacks(timeout);
        if (registered) {
            try {
                connectivity.unregisterNetworkCallback(events);
            } catch (RuntimeException ignored) {
                // Android may have already released an unavailable request.
            }
        }
        if (temporary < 0) return;
        boolean restore = false;
        try {
            int current = currentId();
            restore = previous >= 0 && (current == temporary || current == -1);
        } catch (RuntimeException ignored) {
            // Still attempt to forget the temporary network if permission to read state was revoked.
        }
        try {
            wifi.removeNetwork(temporary);
        } catch (RuntimeException ignored) {}
        try {
            // Leave a different network chosen by the user alone.
            if (restore && wifi.isWifiEnabled()) wifi.enableNetwork(previous, true);
        } catch (RuntimeException ignored) {}
    }
}
