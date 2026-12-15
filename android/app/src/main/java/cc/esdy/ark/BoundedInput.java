package cc.esdy.ark;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

final class BoundedInput {
    private BoundedInput() {}

    /** Reads through EOF or the first byte beyond the limit. The caller closes the stream. */
    static byte[] read(InputStream in, String label, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[Math.min(8192, maxBytes)];
        while (out.size() < maxBytes) {
            int count = in.read(buffer, 0, Math.min(buffer.length, maxBytes - out.size()));
            if (count == -1) return out.toByteArray();
            out.write(buffer, 0, count);
        }
        if (in.read() != -1) {
            throw new IOException(label + " is larger than expected (limit: " + maxBytes + " bytes)");
        }
        return out.toByteArray();
    }
}
