package cc.esdy.ark;

import android.Manifest;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.os.Build;

/** No Wi-Fi permissions for an existing LAN. The map and scanner explain their own permissions. */
final class SharingPrompts {
    private static final int WIFI = 45, NOTICE = 46;
    private final MainActivity activity;
    private Runnable afterPermission;

    SharingPrompts(MainActivity activity) { this.activity = activity; }

    private boolean allowed(String permission) {
        return activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean canUseHotspot() {
        return Build.VERSION.SDK_INT >= 33 ? allowed(Manifest.permission.NEARBY_WIFI_DEVICES)
                : allowed(Manifest.permission.ACCESS_FINE_LOCATION);
    }

    void hotspot(Runnable start) {
        if (canUseHotspot()) { start.run(); return; }
        boolean nearby = Build.VERSION.SDK_INT >= 33;
        activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.nearby_hotspot)
                .setMessage(nearby ? R.string.nearby_wifi_permission : R.string.nearby_location_permission)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.next, (d, w) -> {
                    afterPermission = start;
                    activity.requestPermissions(nearby ? new String[]{Manifest.permission.NEARBY_WIFI_DEVICES}
                            : new String[]{Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION}, WIFI);
                }).create());
    }

    void notifications(Runnable start) {
        if (Build.VERSION.SDK_INT < 33 || allowed(Manifest.permission.POST_NOTIFICATIONS)) { start.run(); return; }
        activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.nearby_notice)
                .setMessage(R.string.nearby_notice_detail)
                .setNegativeButton(R.string.nearby_skip, (d, w) -> start.run())
                .setPositiveButton(R.string.next, (d, w) -> {
                    afterPermission = start;
                    activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTICE);
                }).setOnCancelListener(d -> start.run()).create());
    }

    void result(int request) {
        if (request != WIFI && request != NOTICE) return;
        Runnable next = afterPermission;
        afterPermission = null;
        if (request == WIFI && !canUseHotspot()) activity.toast(activity.getString(R.string.nearby_denied));
        else if (next != null && !activity.isFinishing() && !activity.isDestroyed()) next.run();
    }
}
