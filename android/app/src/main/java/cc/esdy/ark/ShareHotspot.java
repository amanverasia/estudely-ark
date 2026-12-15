package cc.esdy.ark;

import android.content.Context;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * One local-only hotspot reservation, held by the sharing service until Stop or idle shutdown.
 * Call after explaining and obtaining Nearby Wi-Fi devices (33+, neverForLocation) or fine location
 * (26–32; request coarse alongside fine). Android also requires CHANGE_WIFI_STATE. No tethering.
 * Android chooses the credentials and may temporarily disconnect ordinary Wi-Fi. Only WPA2-compatible
 * reservations can be represented by both our Wi-Fi QR and the receiver's network request.
 */
final class ShareHotspot implements AutoCloseable {
    interface Callback {
        void started(String ssid, String password);
        /** Also delivered if Android or the user stops a previously started hotspot. */
        void failed(String reason);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context app;
    private final Runnable timeout = () -> fail(R.string.ark_hotspot_unavailable);
    private Callback callback;
    private WifiManager.LocalOnlyHotspotReservation reservation;

    private ShareHotspot(Context context, Callback callback) {
        app = context.getApplicationContext();
        this.callback = callback;
    }

    /** Callbacks are always asynchronous on the main thread, including permission or hardware errors. */
    static ShareHotspot start(Context context, Callback callback) {
        ShareHotspot hotspot = new ShareHotspot(context, callback);
        hotspot.main.post(hotspot::request);
        return hotspot;
    }

    private void request() {
        if (callback == null) return;
        WifiManager wifi = app.getSystemService(WifiManager.class);
        if (wifi == null) {
            fail(R.string.ark_hotspot_unavailable);
            return;
        }
        main.postDelayed(timeout, 30_000);
        try {
            wifi.startLocalOnlyHotspot(new WifiManager.LocalOnlyHotspotCallback() {
                @Override public void onStarted(WifiManager.LocalOnlyHotspotReservation opened) {
                    accept(opened);
                }

                @Override public void onStopped() { fail(R.string.ark_hotspot_stopped); }

                @Override public void onFailed(int reason) {
                    switch (reason) {
                        case ERROR_INCOMPATIBLE_MODE: fail(R.string.ark_hotspot_busy); break;
                        case ERROR_TETHERING_DISALLOWED: fail(R.string.ark_hotspot_disallowed); break;
                        case ERROR_NO_CHANNEL: fail(R.string.ark_hotspot_no_channel); break;
                        default: fail(R.string.ark_hotspot_unavailable);
                    }
                }
            }, main);
        } catch (SecurityException denied) {
            fail(permissionError());
        } catch (RuntimeException unavailable) {
            fail(R.string.ark_hotspot_unavailable);
        }
    }

    @SuppressWarnings("deprecation")
    private void accept(WifiManager.LocalOnlyHotspotReservation opened) {
        // There is no public cancellation handle while the start request is pending.
        if (callback == null) {
            release(opened);
            return;
        }
        main.removeCallbacks(timeout);
        reservation = opened;
        String ssid = null, password = null;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                SoftApConfiguration ap = opened.getSoftApConfiguration();
                // WPA3 transition mode also accepts WPA2, unlike SAE-only or an open network.
                if (ap != null && (ap.getSecurityType() == SoftApConfiguration.SECURITY_TYPE_WPA2_PSK
                        || ap.getSecurityType() == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE_TRANSITION)) {
                    ssid = ap.getSsid();
                    password = ap.getPassphrase();
                }
            } else {
                WifiConfiguration ap = opened.getWifiConfiguration();
                if (ap != null) {
                    ssid = unquote(ap.SSID);
                    password = unquote(ap.preSharedKey);
                }
            }
        } catch (RuntimeException unavailable) {
            fail(R.string.ark_hotspot_unavailable);
            return;
        }
        if (!ShareQr.validCredentials(ssid, password)) {
            fail(R.string.ark_hotspot_unsupported);
            return;
        }
        callback.started(ssid, password);
    }

    // Some pre-Android 11 devices return client-style quoted values rather than raw AP strings.
    private static String unquote(String value) {
        return value != null && value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1, value.length() - 1) : value;
    }

    static int permissionError() {
        return Build.VERSION.SDK_INT >= 33 ? R.string.ark_hotspot_nearby : R.string.ark_hotspot_location;
    }

    private void fail(int reason) {
        Callback listener = callback;
        if (listener == null) return;
        close();
        listener.failed(app.getString(reason));
    }

    private static void release(WifiManager.LocalOnlyHotspotReservation opened) {
        if (opened == null) return;
        try {
            opened.close();
        } catch (RuntimeException ignored) {
            // The framework may already have stopped the reservation.
        }
    }

    @Override public void close() {
        if (Looper.myLooper() != main.getLooper()) {
            main.post(this::close);
            return;
        }
        callback = null;
        main.removeCallbacks(timeout);
        release(reservation);
        reservation = null;
    }
}
