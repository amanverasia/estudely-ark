package cc.esdy.ark;

import static cc.esdy.ark.PortableData.require;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * .arkbackup v1: ARK-DATA, version, then counted sections in the order below and a SHA-256
 * of all preceding bytes (corruption check, not authentication). Integers/counts/byte lengths
 * are big-endian int32, times are int64 milliseconds, strings are length-prefixed UTF-8.
 * No Java object deserialization, compression, file contents or device paths.
 */
final class PortableFile {
    static final int MAX_BYTES = 8 << 20;
    private static final long MAGIC = 0x41524b2d44415441L; // ARK-DATA
    private static final int VERSION = 1, DIGEST = 32;
    static final int MARKS = 5000, LISTS = 512, MEMBERS = 50000;
    private static final int SETTINGS = 32, STUDY = 501;
    private static final int FIELD = 64 << 10;

    private PortableFile() {}

    /** Only a structurally valid snapshot that outgrew one file can be saved in parts. */
    static final class TooLarge extends IOException {
        final PortableData snapshot;
        TooLarge(PortableData snapshot) { this.snapshot = snapshot; }
    }

    static byte[] encode(PortableData data) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        write(data, bytes);
        return bytes.toByteArray();
    }

    static void write(PortableData data, OutputStream destination) throws IOException {
        data.validate();
        MessageDigest digest = sha256();
        try {
            writePayload(new DataOutputStream(new DigestOutputStream(destination, digest)), data);
        } catch (CapacityExceeded full) {
            throw new TooLarge(data);
        }
        destination.write(digest.digest());
    }

    /** Exact v1 size, including the checksum, without allocating another file in RAM. */
    static int checkSize(PortableData data) throws IOException {
        DataOutputStream out = new DataOutputStream(new OutputStream() {
            @Override public void write(int b) {}
            @Override public void write(byte[] bytes, int offset, int length) {}
        });
        writePayload(out, data);
        return out.size() + DIGEST;
    }

    private static final class CapacityExceeded extends IOException {}

    private static void capacity(boolean fits) throws IOException {
        if (!fits) throw new CapacityExceeded();
    }

    private static void writePayload(DataOutputStream out, PortableData data) throws IOException {
        out.writeLong(MAGIC);
        out.writeInt(VERSION);
        writeMap(out, data.marks, MARKS);
        writeMap(out, data.notes, MARKS);
        writeSets(out, data.highlights, MARKS, Highlight.MAX_PER_PLACE);
        writeSets(out, data.lists, LISTS, MARKS);
        out.writeInt(data.history.size());
        for (ReadingHistory.Entry row : data.history) {
            out.writeLong(row.updatedAt);
            write(out, row.archivePath);
            write(out, row.archiveTitle);
            write(out, row.entryPath);
            write(out, row.title);
        }
        out.writeInt(data.pages.size());
        for (Map.Entry<String, Integer> row : data.pages.entrySet()) {
            write(out, row.getKey());
            out.writeInt(row.getValue());
        }
        writeMap(out, data.settings, SETTINGS);
        writeMap(out, data.study, STUDY);
        capacity(out.size() <= MAX_BYTES - DIGEST);
    }

    static PortableData read(InputStream source) throws IOException {
        byte[] bytes = BoundedInput.read(source, "Ark backup", MAX_BYTES);
        int size = bytes.length - DIGEST;
        require(size >= 12);
        MessageDigest digest = sha256();
        digest.update(bytes, 0, size);
        require(MessageDigest.isEqual(digest.digest(), Arrays.copyOfRange(bytes, size, bytes.length)));
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes, 0, size));
        require(in.readLong() == MAGIC && in.readInt() == VERSION);
        PortableData data = new PortableData();
        readMap(in, data.marks, MARKS);
        readMap(in, data.notes, MARKS);
        readSets(in, data.highlights, MARKS, Highlight.MAX_PER_PLACE);
        readSets(in, data.lists, LISTS, MARKS);
        for (int n = count(in, ReadingHistory.MAX); n > 0; n--)
            data.history.add(new ReadingHistory.Entry(in.readLong(), text(in), text(in), text(in), text(in)));
        for (int n = count(in, PdfPositions.MAX); n > 0; n--)
            require(data.pages.put(text(in), in.readInt()) == null);
        readMap(in, data.settings, SETTINGS);
        readMap(in, data.study, STUDY);
        require(in.read() == -1);
        data.validate();
        return data;
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static void writeMap(DataOutputStream out, Map<String, String> rows, int max) throws IOException {
        capacity(rows.size() <= max);
        out.writeInt(rows.size());
        for (Map.Entry<String, String> row : rows.entrySet()) {
            write(out, row.getKey());
            write(out, row.getValue());
        }
    }

    private static void readMap(DataInputStream in, Map<String, String> rows, int max) throws IOException {
        for (int n = count(in, max); n > 0; n--)
            require(rows.put(text(in), text(in)) == null);
    }

    private static void writeSets(DataOutputStream out, Map<String, Set<String>> groups, int max, int groupMax)
            throws IOException {
        capacity(groups.size() <= max);
        out.writeInt(groups.size());
        int remaining = MEMBERS;
        for (Map.Entry<String, Set<String>> row : groups.entrySet()) {
            write(out, row.getKey());
            int size = row.getValue().size();
            capacity(size <= groupMax && size <= remaining);
            remaining -= size;
            out.writeInt(size);
            for (String value : row.getValue()) write(out, value);
        }
    }

    private static void readSets(DataInputStream in, Map<String, Set<String>> groups, int max, int groupMax)
            throws IOException {
        int remaining = MEMBERS;
        for (int n = count(in, max); n > 0; n--) {
            Set<String> values = new LinkedHashSet<>();
            require(groups.put(text(in), values) == null);
            int size = count(in, Math.min(groupMax, remaining));
            remaining -= size;
            for (int i = 0; i < size; i++) require(values.add(text(in)));
        }
    }

    private static int count(DataInputStream in, int max) throws IOException {
        int n = in.readInt();
        require(n >= 0 && n <= max);
        return n;
    }

    private static String text(DataInputStream in) throws IOException {
        int length = count(in, FIELD);
        require(length <= in.available()); // Always a bounded ByteArrayInputStream.
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static void write(DataOutputStream out, String value) throws IOException {
        require(value.length() <= FIELD);
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        require(bytes.length <= FIELD);
        capacity(out.size() + 4 + bytes.length <= MAX_BYTES - DIGEST);
        require(value.equals(new String(bytes, StandardCharsets.UTF_8))); // Reject unpaired surrogates.
        out.writeInt(bytes.length);
        out.write(bytes);
    }
}
