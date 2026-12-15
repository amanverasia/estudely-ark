package cc.esdy.ark;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import cc.esdy.ark.ui.ArkUi;

/** Internal activity opened only by the receive sheet. No frames or scanned credentials are saved. */
public final class QrScanActivity extends ArkActivity implements TextureView.SurfaceTextureListener, QrCamera.Listener {
    static final String EXTRA_QR = "qr";
    private static final int CAMERA_PERMISSION = 1;
    private TextureView preview;
    private TextView guidance;
    private QrCamera camera;
    private AlertDialog dialog;
    private boolean resumed, requesting, denied, wrongCode;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        setTitle(R.string.ark_scan_title);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (state != null) denied = state.getBoolean("denied");
        ArkUi ui = new ArkUi(this);
        ui.applyWindow(this);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        ArkUi.edgeToEdge(root);
        LinearLayout bar = ui.row();
        bar.setPaddingRelative(ui.dp(8), ui.dp(4), ui.dp(16), ui.dp(4));
        bar.addView(ui.iconButton("back", getString(R.string.back), v -> finish()));
        TextView title = ui.heading(getString(R.string.ark_scan_title), 17);
        title.setPaddingRelative(ui.dp(10), 0, 0, 0);
        bar.addView(title);
        root.addView(bar);
        preview = new TextureView(this);
        preview.setOpaque(false);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        preview.setSurfaceTextureListener(this);
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        frame.addView(preview);
        root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
        guidance = ui.text(getString(R.string.ark_scan_aim), 15, ui.ink, false);
        guidance.setGravity(Gravity.CENTER);
        guidance.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(16));
        guidance.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(guidance);
        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        scan();
    }

    private void scan() {
        if (!resumed || isFinishing() || isDestroyed() || dialog != null || requesting || camera != null) return;
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            unavailable();
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            AlertDialog.Builder notice = new AlertDialog.Builder(this).setTitle(R.string.ark_scan_title)
                    .setOnCancelListener(d -> finish());
            if (denied) {
                notice.setMessage(R.string.ark_scan_denied).setPositiveButton(R.string.ok, (d, w) -> finish());
            } else {
                notice.setMessage(R.string.ark_scan_rationale)
                        .setNegativeButton(R.string.cancel, (d, w) -> finish())
                        .setPositiveButton(R.string.ark_scan_continue, (d, w) -> requestCamera());
            }
            dialog = notice.show();
            return;
        }
        if (!preview.isAvailable()) return;
        camera = new QrCamera(preview, this);
        camera.open();
    }

    private void requestCamera() {
        dialog = null;
        requesting = true;
        try {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
        } catch (RuntimeException unavailable) {
            requesting = false;
            denied = true;
            scan();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request != CAMERA_PERMISSION) return;
        requesting = false;
        denied = grants.length != 1 || grants[0] != PackageManager.PERMISSION_GRANTED;
        scan();
    }

    @Override public void read(String text) {
        if (!resumed || isFinishing() || isDestroyed()) return;
        if (ShareQr.parse(text) == null) {
            if (!wrongCode) guidance.setText(R.string.ark_scan_wrong);
            wrongCode = true;
            return; // Keep scanning; never return arbitrary URLs or a standard Wi-Fi QR.
        }
        stopCamera();
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_QR, text));
        finish();
    }

    @Override public void unavailable() {
        stopCamera();
        if (!resumed || isFinishing() || isDestroyed() || dialog != null) return;
        dialog = new AlertDialog.Builder(this).setTitle(R.string.ark_scan_title)
                .setMessage(R.string.ark_scan_unavailable)
                .setPositiveButton(R.string.ok, (d, w) -> finish())
                .setOnCancelListener(d -> finish()).show();
    }

    private void stopCamera() {
        if (camera != null) camera.close();
        camera = null;
    }

    @Override protected void onPause() {
        resumed = false;
        stopCamera();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        // If Android recreates us mid-prompt, re-check the actual grant instead of hanging on a lost result.
        state.putBoolean("denied", denied || requesting);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        stopCamera();
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) { scan(); }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {}
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
        if (camera != null) camera.transform();
    }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        stopCamera();
        return true;
    }
}
