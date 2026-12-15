package cc.esdy.ark;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** A response owns its stream, never a native archive. A disconnected reader releases it too. */
final class RoomResponse implements Closeable {
    private static final String POLICY = "default-src 'none'; base-uri 'none'; frame-ancestors 'none'; "
            + "form-action 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; "
            + "font-src 'self' data:; media-src 'self'; ";
    // Only the signed, fixed-path map viewer runs code. It creates workers for MapLibre and place search.
    private static final String MAP_POLICY = "script-src 'self' 'unsafe-inline'; worker-src 'self' blob:; "
            + "child-src blob:; connect-src 'self' blob: data:; frame-src 'none'";

    final int status;
    private final String type, disposition;
    private final long size;
    private final InputStream body;
    private final boolean seekable, viewer;

    private RoomResponse(int status, String type, String disposition, long size, InputStream body,
                         boolean seekable, boolean viewer) {
        this.status = status;
        this.type = type;
        this.disposition = disposition;
        this.size = size;
        this.body = body;
        this.seekable = seekable;
        this.viewer = viewer;
    }

    static RoomResponse text(int status, String message) {
        return bytes(status, "text/plain; charset=utf-8", null, message.getBytes(StandardCharsets.UTF_8));
    }

    static RoomResponse html(String html) {
        return html(200, html);
    }

    static RoomResponse html(int status, String html) {
        return bytes(status, "text/html; charset=utf-8", null, html.getBytes(StandardCharsets.UTF_8));
    }

    static RoomResponse download(String name, byte[] data) {
        return bytes(200, "application/octet-stream", attachment(name), data);
    }

    private static RoomResponse bytes(int status, String type, String disposition, byte[] data) {
        return new RoomResponse(status, type, disposition, data.length, new ByteArrayInputStream(data), false, false);
    }

    private static String attachment(String name) {
        String leaf = name.substring(name.lastIndexOf('/') + 1).replaceAll("[^ -~]|[\"\\\\]", "_");
        return "attachment; filename=\"" + leaf + "\"";
    }

    /** A null name means display inline. Only file-backed responses and unmodified assets support ranges. */
    static RoomResponse file(File file, String type, String name, boolean head) throws IOException {
        return new RoomResponse(200, type, name == null ? "inline" : attachment(name), file.length(),
                head ? null : new FileInputStream(file), true, type.equals("text/html"));
    }

    static RoomResponse asset(String type, long size, InputStream body) {
        return new RoomResponse(200, type, "inline", size, body, true, false);
    }

    void send(OutputStream out, boolean head, String range) throws IOException {
        ByteRange part = seekable ? ByteRange.parse(range, size) : null;
        boolean invalid = seekable && range != null && part == null;
        int code = invalid ? 416 : part == null ? status : 206;
        long length = invalid ? 0 : part == null ? size : part.length();
        StringBuilder h = new StringBuilder("HTTP/1.1 ").append(code).append(' ').append(reason(code))
                .append("\r\nContent-Type: ").append(type)
                .append("\r\nContent-Length: ").append(length)
                .append("\r\nAccept-Ranges: ").append(seekable ? "bytes" : "none")
                .append("\r\nCache-Control: no-store")
                .append("\r\nX-Content-Type-Options: nosniff")
                .append("\r\nReferrer-Policy: no-referrer")
                .append("\r\nX-DNS-Prefetch-Control: off")
                .append("\r\nContent-Security-Policy: ").append(POLICY).append(viewer ? MAP_POLICY : "script-src 'none'");
        // Browsers may implement their own inline PDF viewer as a same-origin embed.
        if ("application/pdf".equals(type)) h.append("; object-src 'self'");
        if (invalid) h.append("\r\nContent-Range: bytes */").append(size);
        if (part != null) h.append("\r\nContent-Range: ").append(part.contentRange(size));
        if (disposition != null) h.append("\r\nContent-Disposition: ").append(disposition);
        out.write(h.append("\r\nConnection: close\r\n\r\n").toString().getBytes(StandardCharsets.US_ASCII));
        if (!head && length > 0) {
            long skip = part == null ? 0 : part.start;
            while (skip > 0) {
                long n = body.skip(skip);
                if (n <= 0) throw new EOFException();
                skip -= n;
            }
            byte[] buffer = new byte[(int) Math.min(64 * 1024, length)];
            while (length > 0) {
                int n = body.read(buffer, 0, (int) Math.min(buffer.length, length));
                if (n < 0) throw new EOFException();
                out.write(buffer, 0, n);
                length -= n;
            }
        }
        out.flush();
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 206: return "Partial Content";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 413: return "Content Too Large";
            case 416: return "Range Not Satisfiable";
            case 503: return "Service Unavailable";
            default: return "Bad Request";
        }
    }

    @Override public void close() throws IOException {
        if (body != null) body.close();
    }
}
