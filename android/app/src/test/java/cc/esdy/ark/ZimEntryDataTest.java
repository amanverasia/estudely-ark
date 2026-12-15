package cc.esdy.ark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ZimEntryDataTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void bufferLimitAcceptsExactCapAndRejectsLargerSizes() throws IOException {
        ZimEntryData.checkBufferSize(0);
        ZimEntryData.checkBufferSize(ZimEntryData.MAX_BUFFER_BYTES);
        assertThrows(ZimEntryData.TooLargeException.class,
                () -> ZimEntryData.checkBufferSize(ZimEntryData.MAX_BUFFER_BYTES + 1L));
        assertThrows(ZimEntryData.TooLargeException.class, () -> ZimEntryData.checkBufferSize(Long.MAX_VALUE));
        assertThrows(IOException.class, () -> ZimEntryData.checkBufferSize(-1));
        // Non-rewritten entries get the larger stream cap.
        ZimEntryData.checkBufferSize(ZimEntryData.MAX_BUFFER_BYTES + 1L, ZimEntryData.MAX_STREAM_BUFFER_BYTES);
        assertThrows(ZimEntryData.TooLargeException.class, () -> ZimEntryData.checkBufferSize(
                ZimEntryData.MAX_STREAM_BUFFER_BYTES + 1L, ZimEntryData.MAX_STREAM_BUFFER_BYTES));
    }

    @Test public void readsOnlyTheEntryBytes() throws IOException {
        File file = temp.newFile();
        Files.write(file.toPath(), new byte[]{9, 1, 2, 3, 9});
        try (InputStream stream = ZimEntryData.openFileSlice(file.getPath(), 1, 3, true)) {
            assertEquals(3, stream.available());
            assertEquals(1, stream.read());
            byte[] buffer = new byte[4];
            assertEquals(2, stream.read(buffer, 1, 3));
            assertArrayEquals(new byte[]{0, 2, 3, 0}, buffer);
            assertEquals(0, stream.available());
            assertEquals(-1, stream.read(buffer));
            assertEquals(-1, stream.read());
            assertEquals(0, stream.read(buffer, 0, 0));
        }
    }

    @Test public void streamsAndSkipsWithinAnEntryLargerThanTheBufferCap() throws IOException {
        File file = temp.newFile();
        long size = ZimEntryData.MAX_BUFFER_BYTES + 1L;
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            out.seek(size);
            out.write(new byte[]{42, 99});
        }
        try (InputStream stream = ZimEntryData.openFileSlice(file.getPath(), 1, size, true)) {
            assertEquals(size, stream.available());
            assertEquals(0, stream.skip(-1));
            assertEquals(size - 1, stream.skip(size - 1));
            assertEquals(42, stream.read());
            assertEquals(-1, stream.read());
        }
        try (InputStream stream = ZimEntryData.openFileSlice(file.getPath(), 1, size, true)) {
            assertEquals(size, stream.skip(Long.MAX_VALUE));
            assertEquals(-1, stream.read());
        }
    }

    @Test public void rejectsSlicesOutsideTheFileAndOverflowingLengths() throws IOException {
        String path = temp.newFile().getPath();
        assertThrows(IOException.class, () -> ZimEntryData.openFileSlice(path, -1, 0, true));
        assertThrows(IOException.class, () -> ZimEntryData.openFileSlice(path, 0, -1, true));
        assertThrows(IOException.class, () -> ZimEntryData.openFileSlice(path, 1, Long.MAX_VALUE, true));
        assertThrows(IOException.class, () -> ZimEntryData.openFileSlice(path, 0, 1, true));
    }

    @Test public void recovers32BitOffsetsOnlyWhenTheyCannotWrap() {
        long fourGiB = 1L << 32;
        assertTrue(ZimEntryData.canUseDirectOffset(fourGiB, false));
        assertFalse(ZimEntryData.canUseDirectOffset(fourGiB + 1, false));
        assertEquals(fourGiB - 1, ZimEntryData.directOffset(-1, false));
        assertTrue(ZimEntryData.canUseDirectOffset(fourGiB + 1, true));
        assertEquals(fourGiB, ZimEntryData.directOffset(fourGiB, true));
    }

    @Test public void reportsTruncationAfterOpening() throws IOException {
        File file = temp.newFile();
        Files.write(file.toPath(), new byte[]{1, 2});
        try (InputStream stream = ZimEntryData.openFileSlice(file.getPath(), 0, 2, true);
                RandomAccessFile writer = new RandomAccessFile(file, "rw")) {
            writer.setLength(1);
            assertEquals(1, stream.read(new byte[2]));
            assertThrows(EOFException.class, stream::read);
        }
    }
}
