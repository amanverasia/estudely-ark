package cc.esdy.ark;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** One foreground GPS fix per explicit request. No cached, fused or network provider fallback. */
final class MapGps {
    private final Context context;
    private final Consumer<MapPoint.Fix> found;
    private final IntConsumer status;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> fail(R.string.places_gps_no_fix);
    private LocationManager manager;
    private LocationListener active;

    MapGps(Context context, Consumer<MapPoint.Fix> found, IntConsumer status) {
        this.context = context;
        this.found = found;
        this.status = status;
    }

    boolean waiting() { return active != null; }

    void request() {
        stop();
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            fail(R.string.places_gps_denied);
            return;
        }
        manager = context.getSystemService(LocationManager.class);
        try {
            if (manager == null || !manager.getAllProviders().contains(LocationManager.GPS_PROVIDER)) {
                fail(R.string.places_gps_missing);
                return;
            }
            if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                fail(R.string.places_gps_off);
                return;
            }
            // A fresh listener also distinguishes a queued callback from a cancelled request.
            active = new LocationListener() {
                @Override public void onLocationChanged(Location location) {
                    if (this != active || !location.hasAccuracy()
                            || !LocationManager.GPS_PROVIDER.equals(location.getProvider())) return;
                    MapPoint.Fix fix = MapPoint.Fix.recent(location.getLatitude(), location.getLongitude(),
                            location.getAccuracy(), location.getElapsedRealtimeNanos(), SystemClock.elapsedRealtimeNanos());
                    if (fix == null) return;
                    stop();
                    found.accept(fix);
                }

                @Override public void onProviderDisabled(String provider) {
                    if (this == active) fail(R.string.places_gps_off);
                }

                // Abstract on Android 8–10.
                @Override public void onProviderEnabled(String provider) {}
                @Override public void onStatusChanged(String provider, int state, Bundle extras) {}
            };
            status.accept(R.string.places_gps_waiting);
            main.postDelayed(timeout, 90_000);
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, active, Looper.getMainLooper());
        } catch (SecurityException denied) {
            fail(R.string.places_gps_denied);
        } catch (IllegalArgumentException unavailable) {
            fail(R.string.places_gps_missing);
        }
    }

    private void fail(int message) {
        stop();
        status.accept(message);
    }

    void stop() {
        main.removeCallbacks(timeout);
        LocationListener listener = active;
        active = null;
        if (listener != null) {
            try { manager.removeUpdates(listener); }
            catch (SecurityException ignored) { /* Permission was revoked while waiting. */ }
        }
    }
}
