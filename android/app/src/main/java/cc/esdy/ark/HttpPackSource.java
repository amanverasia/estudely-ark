package cc.esdy.ark;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * A {@link PackImport.Source} backed by another phone's {@link PackServer}: reads the shared files over
 * plain HTTP on the local network. Every byte is verified later by the import pipeline against the signed
 * manifest, so the server is not trusted.
 */
final class HttpPackSource implements PackImport.Source {
    // List rows omit the hashes in the signed manifest.
    private static final int MAX_LIST_BYTES = PackImport.MAX_MANIFEST_BYTES;
    static final int MAX_PAIR_BYTES = 1 << 10;

    /** May be bound to the local-only Wi-Fi network, independently of Android's default route. */
    interface Connection {
        URLConnection open(URL url) throws IOException;
    }

    private final String base;
    private final Connection opener;
    // One worker per source. A stop can arrive from another thread, even while listed() holds its lock.
    private volatile HttpURLConnection active;
    private volatile boolean stopped;
    /** Shared paths and sizes from the server's {@code list}, loaded once; one request instead of a HEAD per file. */
    private Map<String, Long> listed;
    private IOException listFailure;

    HttpPackSource(String base) {
        this(base, URL::openConnection);
    }

    HttpPackSource(String base, Connection opener) {
        this.base = base.endsWith("/") ? base : base + "/";
        this.opener = opener;
    }

    /** Abort the current request and any subsequent attempts through this source. */
    void disconnect() {
        stopped = true;
        HttpURLConnection c = active;
        if (c != null) c.disconnect();
    }

    private void release(HttpURLConnection c) {
        if (active == c) active = null;
        c.disconnect();
    }

    @Override public InputStream open(String rel) throws IOException {
        return request(rel, 0, -1);
    }

    /** The caller may only append when the returned offset is nonzero. */
    Response openFile(PackImport.Entry file, long offset) throws IOException {
        if (offset < 0 || (offset > 0 && offset >= file.bytes)) throw new IOException("Invalid range");
        return request(file.path, offset, file.bytes);
    }

    final class Response extends FilterInputStream {
        final long offset;
        private final HttpURLConnection connection;

        Response(InputStream in, HttpURLConnection connection, long offset) {
            super(in);
            this.connection = connection;
            this.offset = offset;
        }

        @Override public void close() throws IOException {
            try {
                super.close();
            } finally {
                release(connection);
            }
        }
    }

    private Response request(String rel, long offset, long size) throws IOException {
        // A range-ignorant server can return a complete 200. For an unusable range, try one plain
        // GET instead. Never discard a saved prefix merely because a connection or a session expired.
        while (!stopped) {
            HttpURLConnection c = null;
            boolean handedOff = false;
            int status;
            try {
                URL url = new URL(base + PackServer.encodePath(rel));
                if (!(opener.open(url) instanceof HttpURLConnection http)) throw new IOException("HTTP");
                c = http;
                c.setConnectTimeout(10_000);
                c.setReadTimeout(30_000);
                c.setRequestMethod("GET");
                c.setInstanceFollowRedirects(false);
                c.setUseCaches(false);
                c.setRequestProperty("Accept-Encoding", "identity");
                if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");
                active = c;
                if (stopped) break;
                status = c.getResponseCode();
                String range = c.getHeaderField("Content-Range");
                String encoding = c.getHeaderField("Content-Encoding");
                String length = c.getHeaderField("Content-Length");
                boolean identity = encoding == null || "identity".equalsIgnoreCase(encoding);
                boolean whole = status == 200 && range == null
                        && (size < 0 || length == null || Long.toString(size).equals(length));
                boolean tail = offset > 0 && status == 206
                        && ("bytes " + offset + "-" + (size - 1) + "/" + size).equalsIgnoreCase(range)
                        && (length == null || Long.toString(size - offset).equals(length));
                if (identity && (whole || tail)) {
                    Response response = new Response(c.getInputStream(), c, tail ? offset : 0);
                    handedOff = true;
                    return response;
                }
                if (offset > 0 && (status == 200 || status == 206 || status == 400 || status == 416)) {
                    offset = 0;
                    continue;
                }
            } catch (IOException e) {
                // Platform exceptions can include the full URL (and therefore the session token).
                throw new IOException("HTTP");
            } finally {
                if (!handedOff && c != null) release(c);
            }
            throw new IOException("HTTP " + status);
        }
        throw new IOException("HTTP");
    }

    /** Distinguishes an unreachable phone from a successful but empty list. */
    void loadList() throws IOException {
        listed();
    }

    /** Loads the server's file list once. A failure is remembered so an unreachable phone is not retried per file. */
    private synchronized Map<String, Long> listed() throws IOException {
        if (listed != null) return listed;
        if (listFailure != null) throw listFailure;
        try (InputStream in = open("list")) {
            String body = new String(BoundedInput.read(in, "/list response from the sharing phone",
                    MAX_LIST_BYTES), StandardCharsets.UTF_8);
            BufferedReader rows = new BufferedReader(new StringReader(body));
            Map<String, Long> map = new HashMap<>();
            for (String line; (line = rows.readLine()) != null; ) {
                int tab = line.lastIndexOf('\t');
                if (tab <= 0) continue;
                try {
                    long size = Long.parseLong(line.substring(tab + 1).trim());
                    if (size >= 0) map.put(line.substring(0, tab), size);
                    if (map.size() > PackImport.MAX_ENTRIES) throw new IOException("Invalid list");
                } catch (NumberFormatException ignored) {
                    // Skip a malformed line; the import verifies every file against the signed manifest anyway.
                }
            }
            listed = map;
            return map;
        } catch (IOException e) {
            listFailure = e;
            throw e;
        }
    }

    @Override public long size(String rel) throws IOException {
        Long length = listed().get(rel);
        if (length == null) throw new IOException(rel + ": not shared by the other phone");
        return length;
    }

    @Override public boolean exists(String rel) {
        try {
            return listed().containsKey(rel);
        } catch (IOException e) {
            return false;
        }
    }
}
