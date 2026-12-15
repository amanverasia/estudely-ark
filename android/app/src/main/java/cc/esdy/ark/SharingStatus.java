package cc.esdy.ark;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

import cc.esdy.ark.ui.ArkUi;

/** One live sharing screen, with a single QR at a time. Never persist an address or password. */
final class SharingStatus {
    private final MainActivity activity;
    private final ArkUi style;
    private final LibraryWork work;
    private final Handler ui;
    private final AlertDialog dialog;
    private final TextView message, instructions, visitors;
    private final ImageView qr;
    private final LinearLayout modes;
    private int mode, addressIndex, attempts;
    private String lastPayload, lastCode;
    private List<LocalAddress.Candidate> addresses;

    SharingStatus(MainActivity activity, ArkUi style, LibraryWork work, Handler ui) {
        this.activity = activity;
        this.style = style;
        this.work = work;
        this.ui = ui;
        LinearLayout box = style.column();
        box.setPadding(style.dp(18), style.dp(6), style.dp(18), style.dp(10));
        message = style.text(activity.getString(R.string.sharing_starting), 14, style.ink, true);
        message.setTextIsSelectable(true);
        box.addView(message);
        qr = new ImageView(activity);
        qr.setAdjustViewBounds(true);
        qr.setMaxHeight(style.dp(254));
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qr.setVisibility(View.GONE);
        style.add(box, qr, 10);
        instructions = style.text("", 14, style.ink, false);
        instructions.setTextIsSelectable(true);
        style.add(box, instructions, 8);
        modes = style.column();
        style.add(box, modes, 4);
        visitors = style.text("", 12, style.muted, false);
        style.add(box, visitors, 14);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        dialog = new AlertDialog.Builder(activity).setTitle(R.string.sharing_library).setView(scroll)
                .setPositiveButton(R.string.stop_sharing, (d, w) -> PackServerService.stop(activity))
                .setNegativeButton(R.string.close, null).create();
        activity.showAlert(dialog);
        refresh();
    }

    private boolean showing() {
        return dialog.isShowing() && !activity.isDestroyed() && !activity.isFinishing();
    }

    private void refresh() {
        if (!showing()) return;
        if (!PackServerService.isRunning() && attempts++ < 5 && lastCode == null) {
            ui.postDelayed(this::refresh, 250);
            return;
        }
        if (!PackServerService.isRunning() || (lastCode != null && !lastCode.equals(PackServerService.code()))) {
            message.setText(R.string.sharing_stopped);
            lastPayload = null;
            qr.setImageBitmap(null);
            qr.setVisibility(View.GONE);
            instructions.setText("");
            visitors.setText("");
            modes.removeAllViews();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(View.GONE);
            return;
        }
        work.job(() -> {
            List<LocalAddress.Candidate> found = PackServerService.addresses(activity.getApplicationContext());
            ui.post(() -> {
                if (!showing()) return;
                if (!PackServerService.isRunning()) { refresh(); return; }
                if (!PackServerService.code().isEmpty()) {
                    if (lastCode == null) {
                        lastCode = PackServerService.code();
                        mode = PackServerService.hasBooks() ? R.string.nearby_ark_qr : R.string.nearby_app_qr;
                    }
                    if (addresses == null || !addresses.toString().equals(found.toString())) {
                        addresses = found;
                        addressIndex = 0;
                        render();
                    }
                    visitors.setText(activity.getString(R.string.nearby_visitors,
                            PackServerService.visitors(), PackServerService.idleMinutes()));
                }
                ui.postDelayed(this::refresh, ++attempts < 6 ? 500 : 2500);
            });
        });
    }

    private void option(int label) {
        if (mode != label) style.add(modes, style.button(activity.getString(label), false, v -> {
            mode = label;
            render();
            message.requestRectangleOnScreen(new android.graphics.Rect(0, 0, message.getWidth(), message.getHeight()));
        }), 6);
    }

    private void render() {
        modes.removeAllViews();
        lastPayload = null;
        qr.setImageBitmap(null);
        qr.setVisibility(View.GONE);
        instructions.setText("");
        if (addresses.isEmpty()) { message.setText(R.string.no_wifi); return; }
        LocalAddress.Candidate address = addresses.get(addressIndex);
        String url = PackServerService.url(address);
        String name = PackServerService.ssid(), key = PackServerService.password();
        String payload;
        message.setText(mode);
        message.setGravity(Gravity.CENTER_HORIZONTAL);
        qr.setContentDescription(activity.getString(mode));
        if (mode == R.string.nearby_browser_qr) {
            payload = PackServerService.room(address);
            instructions.setText(activity.getString(R.string.nearby_browser_help, payload));
        } else if (mode == R.string.nearby_wifi_qr) {
            payload = ShareQr.wifi(name, key);
            instructions.setText(activity.getString(R.string.nearby_wifi_help, name, key));
        } else if (mode == R.string.nearby_app_qr) {
            payload = url + "/app";
            instructions.setText(activity.getString(R.string.nearby_apk_help, payload));
        } else {
            payload = ShareQr.encode(address.address, PackServerService.port(), lastCode, name, key);
            instructions.setText(activity.getString(R.string.nearby_ark_help, url.substring(7), lastCode));
        }
        if (PackServerService.hasBooks()) {
            option(R.string.nearby_ark_qr);
            option(R.string.nearby_browser_qr);
        }
        if (name != null) option(R.string.nearby_wifi_qr);
        if (PackServerService.hasApk()) option(R.string.nearby_app_qr);
        if (addresses.size() > 1) style.add(modes, style.button(activity.getString(R.string.nearby_other_address),
                false, v -> { addressIndex = (addressIndex + 1) % addresses.size(); render(); }), 6);
        lastPayload = payload;
        if (payload == null || payload.isEmpty()) return;
        int pixels = Math.min(960, style.dp(280));
        work.job(() -> {
            Bitmap bitmap;
            try { bitmap = ShareQr.image(payload, pixels); }
            catch (RuntimeException e) { return; } // Manual instructions remain available.
            ui.post(() -> {
                if (!showing() || !payload.equals(lastPayload) || !lastCode.equals(PackServerService.code())) return;
                qr.setImageBitmap(bitmap);
                qr.setVisibility(View.VISIBLE);
            });
        });
    }
}
