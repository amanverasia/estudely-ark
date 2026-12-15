package cc.esdy.ark;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A single inclusive HTTP byte range. */
final class ByteRange {
    private static final Pattern BYTES = Pattern.compile("bytes=([0-9]*)-([0-9]*)", Pattern.CASE_INSENSITIVE);
    final long start, end;

    private ByteRange(long start, long end) {
        this.start = start;
        this.end = end;
    }

    long length() { return end - start + 1; }
    String contentRange(long size) { return "bytes " + start + "-" + end + "/" + size; }

    /** Returns null for malformed, multiple, or unsatisfiable ranges. */
    static ByteRange parse(String header, long size) {
        if (header == null || size <= 0) return null;
        Matcher m = BYTES.matcher(header.trim());
        if (!m.matches()) return null;
        try {
            if (m.group(1).isEmpty()) {
                long suffix = Long.parseLong(m.group(2));
                return suffix == 0 ? null : new ByteRange(Math.max(0, size - suffix), size - 1);
            }
            long start = Long.parseLong(m.group(1));
            long end = m.group(2).isEmpty() ? size - 1 : Math.min(size - 1, Long.parseLong(m.group(2)));
            return start > end ? null : new ByteRange(start, end);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
