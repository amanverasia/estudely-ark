package cc.esdy.ark;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.nio.ByteBuffer;
import java.util.Collections;

/** One decoder per scan, confined to the image reader thread. No color conversion or JPEGs. */
final class QrFrame {
    private final QRCodeReader reader = new QRCodeReader();
    private byte[] y;

    /** YUV_420_888 guarantees a one-byte Y pixel stride, but rows can include padding (except the last). */
    String decode(ByteBuffer plane, int width, int height, int stride) {
        if (width <= 0 || height <= 0 || stride < width
                || (long) (height - 1) * stride + width > plane.remaining()) return null;
        if (y == null || y.length != width * height) y = new byte[width * height];
        ByteBuffer data = plane.duplicate();
        int start = data.position();
        for (int row = 0; row < height; row++) {
            data.position(start + row * stride);
            data.get(y, row * width, width);
        }
        PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(y, width, height, 0, 0, width, height, false);
        try {
            // QR finder patterns work in any orientation, independent of display rotation.
            return reader.decode(new BinaryBitmap(new HybridBinarizer(source)),
                    Collections.singletonMap(DecodeHintType.TRY_HARDER, Boolean.TRUE)).getText();
        } catch (ReaderException unreadable) {
            return null;
        } finally {
            reader.reset();
        }
    }
}
