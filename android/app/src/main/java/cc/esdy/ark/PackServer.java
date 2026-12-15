package cc.esdy.ark;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * A tiny read-only HTTP server that shares chosen files of the library on the local network.
 *
 * <p>Only GET and HEAD are served, only files in an explicit allowlist, and only after the receiver posts the
 * 6-character code to {@code /pair} and gets a session token. Paths are looked up in a map; a request path is
 * never joined to the filesystem. The manifest and its signature are served too, and the receiver verifies
 * them with the key built into the app, so this server is untrusted by design.
 */
final class PackServer implements Closeable {
    private static final int MAX_LINE = 8 * 1024, MAX_HEADERS = 64, MAX_PAIR_ATTEMPTS = 5;
    private static final String CODE_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    // Stable wire responses. The receiving app displays these in its own language.
    static final String WRONG_CODE = "Wrong code";
    static final String SHARING_STOPPED = "Too many wrong codes. Sharing stopped.";

    private final ServerSocket socket;
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    private final Thread acceptor;
    private final Map<String, File> files;
    private final byte[] manifest, signature;
    private final String code, token;
    private final Map<String, Long> sizes = new LinkedHashMap<>();
    private volatile boolean running = true;
    private int pairFailures;
    private final Object activityLock = new Object();
    // Track accepted sockets even before the first request line and while queued.
    private final Set<Socket> clients = new HashSet<>();
    private int activeRequests;
    private long lastActivityNanos = System.nanoTime();

    /** Serves the given pack-relative files plus the signed manifest. Port 0 picks a free one. */
    PackServer(int port, Map<String, File> files, byte[] manifest, byte[] signature, String code) throws IOException {
        this.files = new LinkedHashMap<>(files);
        this.manifest = manifest;
        this.signature = signature;
        this.code = code;
        this.token = randomToken();
        for (Map.Entry<String, File> e : this.files.entrySet()) sizes.put(e.getKey(), e.getValue().length());
        socket = new ServerSocket(port, 8, InetAddress.getByName("0.0.0.0"));
        acceptor = new Thread(this::acceptLoop, "ark-pack-server");
        acceptor.start();
    }

    int port() {
        return socket.getLocalPort();
    }

    String code() {
        return code;
    }

    String token() {
        return token;
    }

    /** Prevents new requests from starting once the service has decided to stop for inactivity. */
    boolean beginIdleShutdown(long idleLimitMillis) {
        synchronized (activityLock) {
            if (activeRequests != 0
                    || System.nanoTime() - lastActivityNanos <= TimeUnit.MILLISECONDS.toNanos(idleLimitMillis)) {
                return false;
            }
            running = false;
            return true;
        }
    }

    boolean hasActiveRequest() {
        synchronized (activityLock) { return activeRequests > 0; }
    }

    private boolean beginRequest() {
        synchronized (activityLock) {
            if (!running) return false;
            activeRequests++;
            return true;
        }
    }

    private static String randomCode() {
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder(6);
        for (int i = 0; i < 6; i++) sb.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
        return sb.toString();
    }

    /** A fresh 6-character pairing code. */
    static String newCode() {
        return randomCode();
    }

    private static String randomToken() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        return PackImport.hex(bytes);
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = socket.accept();
                synchronized (activityLock) {
                    if (!running || clients.size() >= 12) {
                        client.close();
                        continue;
                    }
                    clients.add(client);
                    workers.execute(() -> handle(client));
                }
            } catch (IOException e) {
                if (!running || socket.isClosed()) return;
                System.err.println("PackServer: accept failed: " + e);
                try {
                    Thread.sleep(250);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private void handle(Socket client) {
        boolean active = false;
        try (Socket s = client) {
            s.setSoTimeout(5_000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String requestLine = line(in);
            if (requestLine == null) return;
            active = beginRequest();
            if (!active) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                error(out, 400, "Bad request");
                return;
            }
            String method = parts[0], rawPath = parts[1];
            Map<String, String> headers = new LinkedHashMap<>();
            for (int i = 0; i < MAX_HEADERS; i++) {
                String header = line(in);
                if (header == null || header.isEmpty()) break;
                int colon = header.indexOf(':');
                if (colon > 0) headers.put(header.substring(0, colon).trim().toLowerCase(Locale.ROOT), header.substring(colon + 1).trim());
            }
            if (method.equals("POST") && rawPath.equals("/pair")) {
                long length = 0;
                try {
                    length = Long.parseLong(headers.getOrDefault("content-length", "0"));
                } catch (NumberFormatException ignored) {
                }
                pair(in, out, length);
                return;
            }
            if (!method.equals("GET") && !method.equals("HEAD")) {
                error(out, 405, "Only GET and HEAD");
                return;
            }
            String path = decodePath(rawPath);
            if (!path.startsWith("/s/" + token)) {
                error(out, 403, "Use the full address shown on the sharing phone.");
                return;
            }
            String rel = path.substring(("/s/" + token).length());
            if (rel.startsWith("/")) rel = rel.substring(1);
            if (rel.isEmpty()) {
                index(out, method.equals("HEAD"));
                return;
            }
            if (rel.equals("MANIFEST.tsv")) {
                bytes(out, method.equals("HEAD"), "MANIFEST.tsv", manifest);
                return;
            }
            if (rel.equals("MANIFEST.tsv.sig")) {
                bytes(out, method.equals("HEAD"), "MANIFEST.tsv.sig", signature);
                return;
            }
            if (rel.equals("list")) {
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, Long> e : sizes.entrySet()) sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
                bytes(out, method.equals("HEAD"), "list", sb.toString().getBytes(StandardCharsets.UTF_8));
                return;
            }
            File file = files.get(rel);
            if (file == null || !file.isFile()) {
                error(out, 404, "Not shared", method.equals("HEAD"));
                return;
            }
            file(out, method.equals("HEAD"), rel, file, headers.get("range"));
        } catch (IOException e) {
            // Client went away (or timed out); nothing to report.
        } catch (RuntimeException e) {
            System.err.println("PackServer: request failed: " + e);
        } finally {
            synchronized (activityLock) {
                clients.remove(client);
                if (active) {
                    activeRequests--;
                    lastActivityNanos = System.nanoTime();
                }
            }
        }
    }

    private void pair(InputStream in, OutputStream out, long length) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] buf = new byte[64];
        long left = Math.min(length, 64);
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) break;
            body.write(buf, 0, n);
            left -= n;
        }
        String given = body.toString("UTF-8").trim().toUpperCase(Locale.ROOT);
        synchronized (this) {
            if (given.equals(code)) {
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: " + token.length()
                        + "\r\nConnection: close\r\n\r\n" + token).getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }
            if (++pairFailures >= MAX_PAIR_ATTEMPTS) {
                error(out, 403, SHARING_STOPPED);
                close();
                return;
            }
        }
        error(out, 403, WRONG_CODE);
    }

    private void index(OutputStream out, boolean head) throws IOException {
        StringBuilder sb = new StringBuilder("<!doctype html><meta charset=utf-8><title>Estudely Ark</title>")
                .append("<h1>Estudely Ark library</h1><p>Shared subjects and files. Tap a file to download it.</p><ul>");
        String subject = null;
        for (Map.Entry<String, Long> e : sizes.entrySet()) {
            String s = e.getKey().contains("/") ? e.getKey().substring(0, e.getKey().indexOf('/')) : "";
            if (!s.equals(subject)) {
                subject = s;
                sb.append("</ul><h2>").append(html(s)).append("</h2><ul>");
            }
            sb.append("<li><a href=\"/s/").append(token).append('/').append(encodePath(e.getKey())).append("\">")
                    .append(html(e.getKey())).append("</a> (").append(e.getValue()).append(" bytes)</li>");
        }
        sb.append("</ul><p><a href=\"/s/").append(token).append("/MANIFEST.tsv\">MANIFEST.tsv</a></p>");
        bytes(out, head, "index.html", sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void file(OutputStream out, boolean head, String name, File file, String range) throws IOException {
        long length = file.length();
        ByteRange partial = ByteRange.parse(range, length);
        if (range != null && partial == null) {
            out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + length
                    + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            return;
        }
        long start = partial == null ? 0 : partial.start;
        long count = partial == null ? length : partial.length();
        StringBuilder h = new StringBuilder();
        h.append(partial != null ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        h.append("Content-Type: application/octet-stream\r\n");
        h.append("Content-Length: ").append(count).append("\r\n");
        h.append("Accept-Ranges: bytes\r\n");
        if (partial != null) h.append("Content-Range: ").append(partial.contentRange(length)).append("\r\n");
        h.append("Content-Disposition: attachment; filename=\"").append(name.substring(name.lastIndexOf('/') + 1).replace('"', '_')).append("\"\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.US_ASCII));
        if (head) {
            out.flush();
            return;
        }
        try (InputStream in = new FileInputStream(file)) {
            long skipped = 0;
            while (skipped < start) {
                long n = in.skip(start - skipped);
                if (n <= 0) throw new IOException("could not seek");
                skipped += n;
            }
            byte[] buf = new byte[64 * 1024];
            long left = count;
            while (left > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) break;
                out.write(buf, 0, n);
                left -= n;
            }
        }
        out.flush();
    }

    private static void bytes(OutputStream out, boolean head, String name, byte[] data) throws IOException {
        String h = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: " + data.length
                + "\r\nAccept-Ranges: none\r\nContent-Disposition: attachment; filename=\"" + name + "\"\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.US_ASCII));
        if (!head) out.write(data);
        out.flush();
    }

    private static void error(OutputStream out, int status, String message) throws IOException {
        error(out, status, message, false);
    }

    /** A HEAD response carries the headers only: a body would corrupt the next response on a reused connection. */
    private static void error(OutputStream out, int status, String message, boolean head) throws IOException {
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        String reason = status == 403 ? "Forbidden" : status == 404 ? "Not Found" : status == 405 ? "Method Not Allowed" : "Bad Request";
        out.write(("HTTP/1.1 " + status + " " + reason + "\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        if (!head) out.write(body);
        out.flush();
    }

    /** Reads one CRLF or LF terminated line, bounded, as ISO-8859-1. */
    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int b; (b = in.read()) >= 0; ) {
            if (b == '\n') break;
            if (b != '\r') {
                if (out.size() >= MAX_LINE) throw new IOException("request line too long");
                out.write(b);
            }
        }
        if (out.size() == 0) return null;
        return out.toString("ISO-8859-1");
    }

    static String decodePath(String raw) throws IOException {
        int q = raw.indexOf('?');
        if (q >= 0) raw = raw.substring(0, q);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '%') {
                if (i + 2 >= raw.length()) throw new IOException("bad escape");
                int hi = Character.digit(raw.charAt(i + 1), 16), lo = Character.digit(raw.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) throw new IOException("bad escape");
                out.write((hi << 4) + lo);
                i += 2;
            } else {
                out.write(c);
            }
        }
        return out.toString("UTF-8");
    }

    static String encodePath(String path) {
        StringBuilder sb = new StringBuilder();
        for (byte b : path.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '/' || c == '.' || c == '-' || c == '_') sb.append((char) c);
            else sb.append('%').append(String.format("%02X", c));
        }
        return sb.toString();
    }

    private static String html(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    @Override public void close() {
        Socket[] pending;
        synchronized (activityLock) {
            running = false;
            pending = clients.toArray(new Socket[0]);
            clients.clear();
        }
        try { socket.close(); } catch (IOException ignored) { }
        // Interrupting a thread alone cannot unblock a socket read or write.
        for (Socket client : pending) {
            try { client.close(); } catch (IOException ignored) { }
        }
        workers.shutdownNow();
    }
}
