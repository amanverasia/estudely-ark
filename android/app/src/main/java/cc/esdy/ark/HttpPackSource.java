package cc.esdy.ark;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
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

    private final String base;
    /** Shared paths and sizes from the server's {@code list}, loaded once; one request instead of a HEAD per file. */
    private Map<String, Long> listed;
    private IOException listFailure;

    HttpPackSource(String base) {
        this.base = base.endsWith("/") ? base : base + "/";
    }

    private HttpURLConnection request(String rel, String method) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + PackServer.encodePath(rel)).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(30_000);
        c.setRequestMethod(method);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        return c;
    }

    private static void requireSuccess(String rel, HttpURLConnection c) throws IOException {
        int status = c.getResponseCode();
        if (status != 200) throw new IOException(rel + ": HTTP " + status + " from the sharing phone");
    }

    @Override public InputStream open(String rel) throws IOException {
        HttpURLConnection c = request(rel, "GET");
        InputStream in;
        try {
            requireSuccess(rel, c);
            in = c.getInputStream();
        } catch (IOException | RuntimeException e) {
            c.disconnect();
            throw e;
        }
        return new FilterInputStream(in) {
            @Override public void close() throws IOException {
                try {
                    super.close();
                } finally {
                    c.disconnect();
                }
            }
        };
    }

    /** Surfaces list errors before planning, which treats failed lookups as missing files. */
    void loadList() throws IOException {
        listed();
    }

    /** Loads the server's file list once. A failure is remembered so an unreachable phone is not retried per file. */
    private synchronized Map<String, Long> listed() throws IOException {
        if (listed != null) return listed;
        if (listFailure != null) throw listFailure;
        HttpURLConnection c = null;
        try {
            c = request("list", "GET");
            requireSuccess("list", c);
            String body;
            try (InputStream in = c.getInputStream()) {
                body = new String(BoundedInput.read(in, "/list response from the sharing phone",
                        MAX_LIST_BYTES), StandardCharsets.UTF_8);
            }
            Map<String, Long> map = new HashMap<>();
            for (String line : body.split("\n")) {
                int tab = line.lastIndexOf('\t');
                if (tab <= 0) continue;
                try {
                    map.put(line.substring(0, tab), Long.parseLong(line.substring(tab + 1).trim()));
                } catch (NumberFormatException ignored) {
                    // Skip a malformed line; the import verifies every file against the signed manifest anyway.
                }
            }
            listed = map;
            return map;
        } catch (IOException e) {
            listFailure = e;
            throw e;
        } finally {
            if (c != null) c.disconnect();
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
