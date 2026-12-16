package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One web-seed batch, while the torrent is stopped. A .part is a checkpoint, never proof of completion. */
final class WebSeedFetch {
    private static final int ATTEMPTS = 5;
    private static final long SPACE_INTERVAL = 4L << 20;

    interface Request { HttpURLConnection open() throws IOException; }
    interface Sleep { void sleep(long millis) throws InterruptedException; }
    interface Progress {
        void checkActive() throws IOException;
        void update(long position, int received) throws IOException;
    }

    private final File pack;
    private final BooleanSupplier cancelled;
    private final Consumer<HttpURLConnection> connection;
    private final Consumer<String> log;
    private final Sleep sleep;
    private final byte[] buffer = new byte[1 << 16];

    WebSeedFetch(File pack, BooleanSupplier cancelled, Consumer<HttpURLConnection> connection,
                 Consumer<String> log, Sleep sleep) {
        this.pack = pack;
        this.cancelled = cancelled;
        this.connection = connection;
        this.log = log;
        this.sleep = sleep;
    }

    /** The two metadata files are pinned independently; neither can list its own digest. */
    static PackImport.Entry expected(PackImport.Manifest target, String path, long size) throws IOException {
        PackImport.Entry entry = target.entries.get(path);
        if (path.equals("MANIFEST.tsv"))
            entry = new PackImport.Entry(path, target.bytes.length, EditionPlan.CURRENT.manifest);
        if (path.equals("MANIFEST.tsv.sig"))
            entry = new PackImport.Entry(path, target.signature.getBytes(StandardCharsets.US_ASCII).length,
                    EditionPlan.CURRENT.signature);
        if (entry == null || entry.bytes != size) throw new IOException("No matching signed entry for " + path);
        return entry;
    }

    /** Only transport errors, transient statuses and short bodies get backoff. */
    private static final class Retry extends IOException {
        Retry(IOException cause) { super(cause.getMessage(), cause); }
        Retry(String message) { super(message); }
    }

    /** Returns the only offset at which this response can be written. The probe requests just byte zero. */
    static long responseOffset(HttpURLConnection c, long have, long size, boolean probe) throws IOException {
        if (have < 0 || have >= size || (probe && have != 0)) throw new IOException("Invalid web seed offset");
        int code;
        try { code = c.getResponseCode(); } catch (IOException e) { throw new Retry(e); }
        if (code == 408 || code == 429 || code >= 500) throw new Retry("HTTP " + code);
        if (code != 200 && code != 206) throw new IOException("HTTP " + code);
        String range = c.getHeaderField("Content-Range");
        String length = c.getHeaderField("Content-Length");
        String encoding = c.getHeaderField("Content-Encoding");
        if (encoding != null && !"identity".equalsIgnoreCase(encoding))
            throw new IOException("Unexpected web seed encoding");
        long last = probe ? 0 : size - 1;
        boolean whole = code == 200 && range == null;
        boolean partial = code == 206 && (probe || have > 0)
                && ("bytes " + have + "-" + last + "/" + size).equalsIgnoreCase(range);
        if (!whole && !partial) throw new IOException("Invalid web seed range");
        long bytes = whole ? size : last - have + 1;
        if (length != null && (!Long.toString(bytes).equals(length) || c.getHeaderField("Transfer-Encoding") != null))
            throw new IOException("Invalid web seed length");
        return whole ? 0 : have;
    }

    private void checkCancelled() throws InterruptedException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new InterruptedException("cancelled");
    }

    private void check(Progress progress) throws IOException, InterruptedException {
        checkCancelled();
        progress.checkActive();
    }

    private void reserve(long remaining) throws IOException {
        // The old torrent file still occupies its blocks until the atomic move. Only the stage counts.
        if (remaining > pack.getUsableSpace() - LibraryMover.MARGIN_BYTES)
            throw new IOException("Not enough space for the web seed copy");
    }

    void fetch(PackImport.Entry file, Request request, Progress progress) throws IOException, InterruptedException {
        check(progress);
        File out = new File(pack, file.path), part = new File(pack, file.path + ".part");
        File parent = out.getParentFile();
        for (File dir = parent; dir != null; dir = dir.getParentFile()) {
            if (Files.isSymbolicLink(dir.toPath())) throw new IOException("Invalid library folder");
            if (dir.equals(pack)) break;
        }
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create library folder");
        boolean restarted = false;
        for (int attempt = 1; ; attempt++) {
            check(progress);
            if (Files.isSymbolicLink(out.toPath()) || Files.isSymbolicLink(part.toPath())
                    || (part.exists() && !part.isFile()))
                throw new IOException("Invalid web seed destination");
            if (part.exists() && out.exists() && Files.isSameFile(part.toPath(), out.toPath()))
                throw new IOException("Web seed stage aliases the library file");
            long have = part.length();
            if (have > file.bytes) {
                Files.delete(part.toPath());
                have = 0;
            }
            progress.update(have, 0);
            reserve(file.bytes - have);
            long offset = have;
            if (have < file.bytes) {
                try {
                    offset = receive(request, part, have, file.bytes, progress);
                } catch (Retry failure) {
                    check(progress);
                    if (attempt >= ATTEMPTS) throw new IOException(file.path + ": " + failure.getMessage(), failure);
                    log.accept("Connection dropped (" + failure.getMessage() + "); resuming " + out.getName());
                    for (int left = 3000 * attempt; left > 0; left -= 250) {
                        check(progress);
                        sleep.sleep(250);
                    }
                    continue;
                }
            }
            check(progress);
            if (!matches(part, file, progress)) {
                check(progress);
                Files.delete(part.toPath());
                progress.update(0, 0);
                // A saved prefix may be bad. Allow one clean restart inside the same attempt budget.
                if (offset == 0 || restarted || attempt >= ATTEMPTS)
                    throw new IOException(file.path + " does not match its SHA-256");
                restarted = true;
                continue;
            }
            check(progress);
            Files.move(part.toPath(), out.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            LibraryMover.syncDirectory(parent);
            return;
        }
    }

    private long receive(Request request, File part, long have, long size, Progress progress)
            throws IOException, InterruptedException {
        HttpURLConnection c;
        try { c = request.open(); } catch (IOException e) { throw new Retry(e); }
        connection.accept(c);
        try {
            check(progress);
            c.setInstanceFollowRedirects(true);
            c.setUseCaches(false);
            c.setConnectTimeout(30_000);
            c.setReadTimeout(60_000);
            c.setRequestProperty("Accept-Encoding", "identity");
            if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
            long offset = responseOffset(c, have, size, false);
            check(progress);
            // A 200 ignored our Range. Require space for the whole response before touching the prefix.
            reserve(size - offset);
            InputStream body;
            try { body = c.getInputStream(); } catch (IOException e) { throw new Retry(e); }
            try (InputStream in = body;
                 FileChannel stage = FileChannel.open(part.toPath(), StandardOpenOption.CREATE,
                         StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                if (stage.size() != have) throw new IOException("Web seed stage changed");
                stage.position(offset);
                OutputStream output = Channels.newOutputStream(stage);
                long done = offset, checked = offset;
                while (done < size) {
                    checkCancelled();
                    int n = read(in, size - done);
                    checkCancelled();
                    if (done == offset || done - checked >= SPACE_INTERVAL || n == size - done) {
                        check(progress);
                        reserve(size - done);
                        checked = done;
                    }
                    if (done == 0 && have > 0) {
                        stage.truncate(0);
                        progress.update(0, 0);
                    }
                    output.write(buffer, 0, n);
                    done += n;
                    progress.update(done, n);
                }
                stage.force(true);
            }
            return offset;
        } finally {
            connection.accept(null);
            c.disconnect();
        }
    }

    /** Hold back the final block until clean EOF. Even a failed EOF read must not leave a complete stage. */
    private int read(InputStream in, long remaining) throws IOException, InterruptedException {
        int n;
        boolean extra;
        try {
            n = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            checkCancelled();
            extra = n == remaining && in.read() != -1;
        } catch (IOException e) { throw new Retry(e); }
        if (n <= 0) throw new Retry("Web seed response ended early");
        if (n > remaining || extra) throw new IOException("Web seed response too long");
        return n;
    }

    /** Read back the entire stage, including any prefix left by an earlier attempt or process. */
    private boolean matches(File part, PackImport.Entry file, Progress progress) throws IOException, InterruptedException {
        MessageDigest digest = PackImport.sha256();
        long left = file.bytes, checked = left;
        try (InputStream in = Files.newInputStream(part.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            while (left > 0) {
                checkCancelled();
                int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                if (n <= 0) return false;
                digest.update(buffer, 0, n);
                left -= n;
                if (checked - left >= SPACE_INTERVAL) {
                    check(progress);
                    checked = left;
                }
            }
            return in.read() == -1 && file.sha256.equals(PackImport.hex(digest.digest()));
        }
    }
}
