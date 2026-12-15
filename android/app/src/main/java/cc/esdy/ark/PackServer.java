package cc.esdy.ark;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static cc.esdy.ark.RoomText.Label.*;

/**
 * A temporary, local, read-only server. Pairing and the browser QR lead to the same token-scoped
 * allowlist. The only public download is an APK explicitly supplied by the sharing service.
 * Request strings are map keys, never filesystem paths. The receiver still verifies the signed pack.
 */
final class PackServer implements Closeable {
    private static final int MAX_LINE = 8 * 1024, MAX_HEADERS = 64, MAX_PAIR_ATTEMPTS = 5;
    private static final int MAX_CLIENTS = 12, MAX_VISITORS = 256;
    private static final long RECENT = TimeUnit.MINUTES.toNanos(5), STALLED = TimeUnit.SECONDS.toNanos(30);
    private static final String CODE_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final String APK_NAME = "Estudely-Ark.apk";
    // Stable wire responses. The receiving app displays these in its own language.
    static final String WRONG_CODE = "Wrong code";
    static final String SHARING_STOPPED = "Too many wrong codes. Sharing stopped.";

    private final ServerSocket socket;
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    private final ScheduledExecutorService maintenance = Executors.newSingleThreadScheduledExecutor();
    private final Map<String, File> files = new LinkedHashMap<>();
    private final byte[] manifest, signature, listing;
    private final String code, token, base;
    private final File apk;
    private final boolean apkOnly;
    private final ReadingRoom room;
    private final RoomText english, hindi;
    private volatile boolean running = true;
    private int pairFailures;
    private final Object activityLock = new Object();
    // Track accepted sockets even before the first request line and while queued.
    private final Set<Client> clients = new HashSet<>();
    private final Map<InetAddress, Long> recent = new LinkedHashMap<>();
    private int activeRequests;
    private long lastActivityNanos = System.nanoTime();

    PackServer(int port, Map<String, File> files, byte[] manifest, byte[] signature, String code) throws IOException {
        this(port, files, manifest, signature, code, null);
    }

    PackServer(int port, Map<String, File> files, byte[] manifest, byte[] signature, String code, File apk)
            throws IOException {
        this(port, files, manifest, signature, code, apk, null);
    }

    PackServer(int port, Map<String, File> files, byte[] manifest, byte[] signature, String code, File apk,
               Context context) throws IOException {
        this(port, files, manifest, signature, code, apk, context, RoomArchive.Kiwix::new);
    }

    PackServer(int port, Map<String, File> shared, byte[] manifest, byte[] signature, String code, File apk,
               Context context, RoomArchive.Opener opener) throws IOException {
        this.manifest = manifest;
        this.signature = signature;
        this.code = code;
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        token = PackImport.hex(random);
        base = "/s/" + token;
        this.apk = apk == null ? null : selectedFile(apk);
        Map<String, Long> sizes = new LinkedHashMap<>();
        StringBuilder list = new StringBuilder();
        for (Map.Entry<String, File> e : shared.entrySet()) {
            String name = e.getKey();
            PackImport.validatePath(name, 0);
            File file = selectedFile(e.getValue());
            files.put(name, file);
            long length = file.length();
            sizes.put(name, length);
            list.append(name).append('\t').append(length).append('\n');
        }
        apkOnly = apk != null && files.isEmpty();
        listing = list.toString().getBytes(StandardCharsets.UTF_8);
        english = new RoomText(context, "en");
        hindi = context == null ? english : new RoomText(context, "hi");
        room = new ReadingRoom(base + "/", files, sizes, opener, () -> !running);
        socket = new ServerSocket(port, 8, InetAddress.getByName("0.0.0.0"));
        maintenance.scheduleWithFixedDelay(this::reap, 5, 5, TimeUnit.SECONDS);
        new Thread(this::acceptLoop, "ark-pack-server").start();
    }

    private static File selectedFile(File file) throws IOException {
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile() || !file.canRead())
            throw new IOException("Unavailable shared file");
        return file.getCanonicalFile();
    }

    /** Recheck before opening, including replacement of an ancestor by a symlink during the session. */
    static boolean available(File file) throws IOException {
        return file != null && file.isFile() && file.canRead() && !Files.isSymbolicLink(file.toPath())
                && file.equals(file.getCanonicalFile());
    }

    int port() { return socket.getLocalPort(); }
    String code() { return code; }
    String token() { return token; }
    boolean isRunning() { return running; }

    /** Distinct successful local peers over five minutes, including transfers still in progress. */
    int visitorCount() {
        synchronized (activityLock) {
            if (!running) return 0;
            expireVisitors(System.nanoTime());
            Set<InetAddress> visitors = new HashSet<>(recent.keySet());
            for (Client c : clients) if (c.visiting) visitors.add(c.peer);
            return visitors.size();
        }
    }

    private void expireVisitors(long now) {
        recent.values().removeIf(time -> now - time >= RECENT);
    }

    /** Prevents new requests from starting once the service has decided to stop for inactivity. */
    boolean beginIdleShutdown(long idleLimitMillis) {
        synchronized (activityLock) {
            if (activeRequests != 0
                    || System.nanoTime() - lastActivityNanos <= TimeUnit.MILLISECONDS.toNanos(idleLimitMillis))
                return false;
            running = false;
            return true;
        }
    }

    boolean hasActiveRequest() {
        synchronized (activityLock) { return activeRequests > 0; }
    }

    static String newCode() {
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder(6);
        for (int i = 0; i < 6; i++) sb.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
        return sb.toString();
    }

    static boolean localPeer(InetAddress address) {
        return address.isLoopbackAddress() || (address instanceof Inet4Address
                && (address.isSiteLocalAddress() || address.isLinkLocalAddress()));
    }

    private static boolean allowed(Socket client) throws IOException {
        InetAddress peer = client.getInetAddress();
        if (!localPeer(peer)) return false;
        if (peer.isLoopbackAddress()) return true;
        NetworkInterface link = NetworkInterface.getByInetAddress(client.getLocalAddress());
        return link != null && LocalAddress.interfaceKind(link.getName()) != null;
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket accepted = socket.accept();
                boolean submitted = false;
                try {
                    if (!allowed(accepted)) continue;
                    synchronized (activityLock) {
                        if (!running || clients.size() >= MAX_CLIENTS) continue;
                        Client client = new Client(accepted);
                        clients.add(client);
                        workers.execute(client);
                        submitted = true;
                    }
                } finally {
                    if (!submitted) accepted.close();
                }
            } catch (IOException | SecurityException e) {
                if (!running || socket.isClosed()) return;
                try { Thread.sleep(250); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** Socket read timeout alone cannot release a worker blocked on a stalled download. */
    private void reap() {
        long now = System.nanoTime();
        synchronized (activityLock) {
            expireVisitors(now);
            for (Client c : clients) if (now - c.progress > STALLED) c.disconnect();
        }
    }

    private final class Client extends OutputStream implements Runnable {
        final Socket socket;
        final InetAddress peer;
        volatile long progress = System.nanoTime();
        private OutputStream output;
        boolean visiting, stopAfterReply;

        Client(Socket socket) {
            this.socket = socket;
            peer = socket.getInetAddress();
        }

        void disconnect() {
            try { socket.close(); } catch (IOException ignored) { }
        }

        @Override public void write(int b) throws IOException { output.write(b); }
        @Override public void write(byte[] data, int start, int length) throws IOException {
            output.write(data, start, length);
            progress = System.nanoTime();
        }
        @Override public void flush() throws IOException { output.flush(); }

        @Override public void run() {
            boolean active = false;
            try {
                socket.setSoTimeout(5_000);
                InputStream in = new BufferedInputStream(socket.getInputStream());
                output = socket.getOutputStream();
                String requestLine = line(in);
                if (requestLine == null) return;
                synchronized (activityLock) {
                    if (!running) return;
                    activeRequests++;
                    active = true;
                }
                String[] parts = requestLine.split(" ", 3);
                if (parts.length < 2) {
                    RoomResponse.text(400, "Bad request").send(this, false, null);
                    return;
                }
                Map<String, String> headers = new LinkedHashMap<>();
                for (int i = 0; i <= MAX_HEADERS; i++) {
                    String header = line(in);
                    if (header == null) break;
                    if (i == MAX_HEADERS) throw new IOException("Too many headers");
                    int colon = header.indexOf(':');
                    if (colon > 0) headers.put(header.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            header.substring(colon + 1).trim());
                }
                boolean head = "HEAD".equals(parts[0]);
                RoomText text = RoomText.prefersHindi(headers.get("accept-language")) ? hindi : english;
                try (RoomResponse response = route(parts[0], parts[1], in, headers, text)) {
                    synchronized (activityLock) {
                        if (!running) return;
                        visiting = response.status == 200;
                    }
                    response.send(this, head, headers.get("range"));
                }
            } catch (IOException | RuntimeException ignored) {
                // No request, query, peer or exception details in logs. Disconnects are routine.
            } finally {
                disconnect();
                synchronized (activityLock) {
                    clients.remove(this);
                    if (active) activeRequests--;
                    if (visiting && running) {
                        lastActivityNanos = System.nanoTime();
                        recent.remove(peer);
                        if (recent.size() >= MAX_VISITORS) recent.remove(recent.keySet().iterator().next());
                        recent.put(peer, lastActivityNanos);
                    }
                }
                if (stopAfterReply) PackServer.this.close();
            }
        }

        private RoomResponse route(String method, String raw, InputStream in, Map<String, String> headers, RoomText t)
                throws IOException {
            if ("POST".equals(method) && "/pair".equals(raw)) {
                if (apkOnly) return RoomResponse.text(403, t.get(USE_THE_FULL_ADDRESS));
                return pair(in, headers.get("content-length"));
            }
            boolean head = "HEAD".equals(method);
            if (!head && !"GET".equals(method)) return RoomResponse.text(405, "Only GET and HEAD");
            String path;
            try { path = decodePath(raw); }
            catch (IOException e) { return RoomResponse.text(400, "Bad request"); }
            if (path.startsWith("/app") && available(apk)) {
                if (path.equals("/app") || path.equals("/app/"))
                    return RoomPages.app(t, APK_NAME, apk.length());
                if (path.equals("/app/" + APK_NAME))
                    return RoomResponse.file(apk, "application/vnd.android.package-archive", APK_NAME, head);
            }
            if (apkOnly || !(path.equals(base) || path.startsWith(base + "/")))
                return RoomResponse.text(403, t.get(USE_THE_FULL_ADDRESS));
            String rel = path.equals(base) ? "" : path.substring(base.length() + 1);
            if (rel.equals("MANIFEST.tsv")) return RoomResponse.download(rel, manifest);
            if (rel.equals("MANIFEST.tsv.sig")) return RoomResponse.download(rel, signature);
            if (rel.equals("list")) return RoomResponse.download(rel, listing);
            File file = files.get(rel);
            if (available(file)) return RoomResponse.file(file, "application/octet-stream", rel, head);
            int q = raw.indexOf('?');
            return room.serve(t, rel, q < 0 ? null : raw.substring(q + 1), head, apk != null);
        }

        private RoomResponse pair(InputStream in, String length) throws IOException {
            int size;
            try { size = Integer.parseInt(length); }
            catch (NumberFormatException ignored) { size = 0; }
            byte[] body = new byte[size > 0 && size <= 64 ? size : 0];
            for (int at = 0; at < body.length; ) {
                int n = in.read(body, at, body.length - at);
                if (n < 0) return RoomResponse.text(400, "Bad request");
                at += n;
            }
            String given = new String(body, StandardCharsets.UTF_8).trim().toUpperCase(Locale.ROOT);
            synchronized (activityLock) {
                if (pairFailures >= MAX_PAIR_ATTEMPTS) return RoomResponse.text(403, SHARING_STOPPED);
                if (!given.isEmpty() && given.equals(code)) return RoomResponse.text(200, token);
                stopAfterReply = ++pairFailures >= MAX_PAIR_ATTEMPTS;
                return RoomResponse.text(403, stopAfterReply ? SHARING_STOPPED : WRONG_CODE);
            }
        }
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
        return decode(q >= 0 ? raw.substring(0, q) : raw);
    }

    static String decode(String raw) throws IOException {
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
        String hex = "0123456789ABCDEF";
        StringBuilder sb = new StringBuilder();
        for (byte b : path.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '/' || c == '.' || c == '-' || c == '_') sb.append((char) c);
            else sb.append('%').append(hex.charAt(c >> 4)).append(hex.charAt(c & 15));
        }
        return sb.toString();
    }

    @Override public void close() {
        synchronized (activityLock) {
            if (maintenance.isShutdown()) return;
            running = false;
            try { socket.close(); } catch (IOException ignored) { }
            // Interrupting a thread alone cannot unblock a socket read or write.
            for (Client client : clients) client.disconnect();
            clients.clear();
            recent.clear();
            workers.shutdownNow();
            // A native search can still be returning. Dispose under the archive lock, off the service thread.
            maintenance.execute(room::close);
            maintenance.shutdown();
        }
    }
}
