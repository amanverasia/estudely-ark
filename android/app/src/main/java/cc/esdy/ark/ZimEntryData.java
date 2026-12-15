package cc.esdy.ark;

import android.os.Process;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;

import org.kiwix.libzim.Blob;
import org.kiwix.libzim.DirectAccessInfo;
import org.kiwix.libzim.Item;

/** Opens ZIM entry data without retaining an archive handle in a WebView response. */
final class ZimEntryData {
    // HTML rewrites create several copies, so they get a tight cap.
    static final int MAX_BUFFER_BYTES = 4 * 1024 * 1024;
    // Entries served as-is but without direct file access still need one JNI copy; match PackWebClient's range cap.
    static final int MAX_STREAM_BUFFER_BYTES = 32 * 1024 * 1024;

    static final class TooLargeException extends IOException {
        TooLargeException(long limit) {
            super("This ZIM entry exceeds the " + (limit >> 20) + " MiB buffering limit.");
        }
    }

    private ZimEntryData() {}

    static InputStream open(Item item) throws IOException {
        return openPrefix(item, item.getSize());
    }

    /** WebView skips to the requested start itself but may continue reading past the requested end. */
    static InputStream openPrefix(Item item, long length) throws IOException {
        long size = item.getSize();
        if (length < 0 || length > size) throw new IOException("Invalid ZIM entry length");
        if (length == 0) return new ByteArrayInputStream(new byte[0]);
        DirectAccessInfo direct = item.getDirectAccessInformation();
        if (direct != null && direct.filename != null && !direct.filename.isEmpty()) {
            InputStream stream = openFileSlice(direct.filename, direct.offset, length, Process.is64Bit());
            if (stream != null) return stream;
        }
        // With no usable file offset, the pinned Java binding only exposes the entire blob.
        return new ByteArrayInputStream(readBuffered(item, size, MAX_STREAM_BUFFER_BYTES), 0, (int) length);
    }

    static byte[] readBuffered(Item item, long size) throws IOException {
        return readBuffered(item, size, MAX_BUFFER_BYTES);
    }

    static byte[] readBuffered(Item item, long size, long limit) throws IOException {
        checkBufferSize(size, limit);
        if (size == 0) return new byte[0];
        Blob blob = item.getData();
        try {
            // Check the native length before JNI allocates a Java array.
            long actualSize = blob.size();
            checkBufferSize(actualSize, limit);
            if (actualSize != size) throw new IOException("ZIM entry size changed");
            return blob.getData();
        } finally {
            blob.dispose();
        }
    }

    static void checkBufferSize(long size) throws IOException {
        checkBufferSize(size, MAX_BUFFER_BYTES);
    }

    static void checkBufferSize(long size, long limit) throws IOException {
        if (size < 0) throw new IOException("Invalid ZIM entry size");
        if (size > limit) throw new TooLargeException(limit);
    }

    // libkiwix 2.7.0 narrows the native offset to C long before storing it in Java.
    // On 32-bit, recover the unsigned offset only when it can identify a unique location.
    static boolean canUseDirectOffset(long fileSize, boolean wideOffsets) {
        return wideOffsets || fileSize <= (1L << Integer.SIZE);
    }

    static long directOffset(long offset, boolean wideOffsets) {
        return wideOffsets ? offset : offset & 0xffff_ffffL;
    }

    static InputStream openFileSlice(String path, long offset, long size, boolean wideOffsets) throws IOException {
        RandomAccessFile file = new RandomAccessFile(path, "r");
        boolean opened = false;
        try {
            long fileSize = file.length();
            if (!canUseDirectOffset(fileSize, wideOffsets)) return null;
            offset = directOffset(offset, wideOffsets);
            if (offset < 0 || size < 0 || offset > fileSize || size > fileSize - offset) {
                throw new IOException("ZIM entry is outside the archive file");
            }
            file.seek(offset);
            InputStream stream = new FileSlice(file, size);
            opened = true;
            return stream;
        } finally {
            if (!opened) file.close();
        }
    }

    private static final class FileSlice extends InputStream {
        private final RandomAccessFile file;
        private long remaining;

        FileSlice(RandomAccessFile file, long length) {
            this.file = file;
            remaining = length;
        }

        @Override public synchronized int read() throws IOException {
            if (remaining == 0) return -1;
            int value = file.read();
            if (value < 0) throw new EOFException("Truncated ZIM entry");
            remaining--;
            return value;
        }

        @Override public synchronized int read(byte[] bytes, int offset, int length) throws IOException {
            if (offset < 0 || length < 0 || offset > bytes.length - length) {
                throw new IndexOutOfBoundsException();
            }
            if (length == 0) return 0;
            if (remaining == 0) return -1;
            int count = file.read(bytes, offset, (int) Math.min(length, remaining));
            if (count < 0) throw new EOFException("Truncated ZIM entry");
            remaining -= count;
            return count;
        }

        @Override public synchronized long skip(long count) throws IOException {
            if (count <= 0 || remaining == 0) return 0;
            long skipped = Math.min(count, remaining);
            file.seek(file.getFilePointer() + skipped);
            remaining -= skipped;
            return skipped;
        }

        @Override public synchronized int available() {
            // WebView uses this to size Range requests. InputStream can only report an int.
            return (int) Math.min(remaining, Integer.MAX_VALUE);
        }

        @Override public synchronized void close() throws IOException {
            file.close();
        }
    }
}
