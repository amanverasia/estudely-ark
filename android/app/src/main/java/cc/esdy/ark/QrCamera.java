package cc.esdy.ark;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;

import java.util.Arrays;
import java.util.List;

/** Camera2 lifecycle on main, CPU-intensive QR recognition on a single latest-frame reader. */
final class QrCamera implements AutoCloseable {
    interface Listener {
        void read(String text);
        void unavailable();
    }

    private final TextureView preview;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::failed;
    private final QrFrame decoder = new QrFrame();
    private CameraDevice camera;
    private CameraCaptureSession session;
    private Surface surface;
    private Size size;
    private int orientation;
    private boolean continuousFocus;
    private HandlerThread thread;
    private Handler worker;
    private ImageReader reader;
    private volatile boolean closed;
    private long nextFrame;

    QrCamera(TextureView preview, Listener listener) {
        this.preview = preview;
        this.listener = listener;
    }

    void open() {
        Context context = preview.getContext();
        try {
            CameraManager manager = context.getSystemService(CameraManager.class);
            String id = manager == null ? null : chooseCamera(manager);
            SurfaceTexture texture = preview.getSurfaceTexture();
            if (id == null || texture == null
                    || context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                failed();
                return;
            }
            texture.setDefaultBufferSize(size.getWidth(), size.getHeight());
            transform();
            surface = new Surface(texture);
            main.postDelayed(timeout, 12_000);
            manager.openCamera(id, deviceEvents, main);
        } catch (CameraAccessException | RuntimeException unavailable) {
            failed();
        }
    }

    private String chooseCamera(CameraManager manager) throws CameraAccessException {
        String best = null;
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics info = manager.getCameraCharacteristics(id);
            StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) continue;
            Size supported = chooseSize(map.getOutputSizes(SurfaceTexture.class),
                    map.getOutputSizes(ImageFormat.YUV_420_888));
            if (supported == null) continue;
            best = id;
            size = supported;
            Integer degrees = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
            orientation = degrees == null ? 0 : degrees;
            continuousFocus = false;
            int[] modes = info.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            if (modes != null) for (int mode : modes) {
                if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) continuousFocus = true;
            }
            Integer lens = info.get(CameraCharacteristics.LENS_FACING);
            if (lens != null && lens == CameraCharacteristics.LENS_FACING_BACK) break;
        }
        return best;
    }

    private static Size chooseSize(Size[] display, Size[] frames) {
        if (display == null || frames == null) return null;
        List<Size> supported = Arrays.asList(display);
        Size best = null;
        long distance = Long.MAX_VALUE;
        for (Size candidate : frames) {
            long area = (long) candidate.getWidth() * candidate.getHeight();
            long delta = Math.abs(area - 1280 * 720);
            if (area <= 1920 * 1080 && delta < distance && supported.contains(candidate)) {
                distance = delta;
                best = candidate;
            }
        }
        return best;
    }

    /** TextureView already applies sensor orientation. Fit the undistorted image at the display rotation. */
    void transform() {
        int width = preview.getWidth(), height = preview.getHeight();
        if (size == null || width == 0 || height == 0 || preview.getDisplay() == null) return;
        int rotation = preview.getDisplay().getRotation() * 90;
        float w = orientation % 180 == 0 ? size.getWidth() : size.getHeight();
        float h = orientation % 180 == 0 ? size.getHeight() : size.getWidth();
        float scale = rotation % 180 == 0 ? Math.min(width / w, height / h) : Math.min(width / h, height / w);
        Matrix transform = new Matrix();
        transform.setScale(scale * w / width, scale * h / height, width / 2f, height / 2f);
        transform.postRotate(-rotation, width / 2f, height / 2f);
        preview.setTransform(transform);
    }

    private final CameraDevice.StateCallback deviceEvents = new CameraDevice.StateCallback() {
        @Override public void onOpened(CameraDevice opened) {
            if (closed) {
                opened.close(); // onPause or a rotation beat this callback.
                return;
            }
            camera = opened;
            try {
                configure();
            } catch (CameraAccessException | RuntimeException unavailable) {
                failed();
            }
        }
        @Override public void onDisconnected(CameraDevice device) {
            if (camera != device) device.close();
            failed();
        }
        @Override public void onError(CameraDevice device, int error) {
            onDisconnected(device);
        }
    };

    @SuppressWarnings("deprecation") // The SessionConfiguration overload needs Android 9.
    private void configure() throws CameraAccessException {
        thread = new HandlerThread("ark-qr");
        thread.start();
        worker = new Handler(thread.getLooper());
        reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
        reader.setOnImageAvailableListener(this::frame, worker);
        CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
        request.addTarget(surface);
        request.addTarget(reader.getSurface());
        if (continuousFocus)
            request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        camera.createCaptureSession(Arrays.asList(surface, reader.getSurface()), new CameraCaptureSession.StateCallback() {
            @Override public void onConfigured(CameraCaptureSession opened) {
                if (closed) {
                    opened.close();
                    return;
                }
                session = opened;
                try {
                    opened.setRepeatingRequest(request.build(), null, main);
                } catch (CameraAccessException | RuntimeException unavailable) {
                    failed();
                }
            }
            @Override public void onConfigureFailed(CameraCaptureSession ignored) { failed(); }
        }, main);
    }

    private void frame(ImageReader source) {
        if (closed) return;
        try (Image image = source.acquireLatestImage()) {
            long now = SystemClock.elapsedRealtime();
            if (image == null || now < nextFrame) return;
            if (nextFrame == 0) main.removeCallbacks(timeout);
            nextFrame = now + 150;
            Image.Plane y = image.getPlanes()[0];
            String text = decoder.decode(y.getBuffer(), image.getWidth(), image.getHeight(), y.getRowStride());
            if (text != null) main.post(() -> { if (!closed) listener.read(text); });
        } catch (RuntimeException unavailable) {
            main.post(this::failed);
        }
    }

    private void failed() {
        if (closed) return;
        close();
        listener.unavailable();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(timeout);
        if (session != null) session.close();
        if (camera != null) camera.close();
        if (surface != null) surface.release();
        if (reader != null) {
            reader.setOnImageAvailableListener(null, null);
            // Finish using the current plane before invalidating outstanding images.
            worker.post(reader::close);
        }
        if (thread != null) thread.quitSafely();
    }
}
