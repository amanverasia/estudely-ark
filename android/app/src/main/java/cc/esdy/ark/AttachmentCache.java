package cc.esdy.ark;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Serialize extraction and cleanup. The reader lock protects handoff and deletion, never a large copy. */
final class AttachmentCache {
    private static final long MAX_AGE_MS = 24 * 60 * 60 * 1000L;
    private static final int HASH_BYTES = 32;
    private static final String SUFFIX = ".sha256";
    private static final Object WRITERS = new Object();
    private static final Map<File, Integer> readers = new HashMap<>();
    private final File dir;
    private final long limit;

    AttachmentCache(File cache) { this(cache, 128L << 20); } // Disk, independent of the page bitmap limit.

    AttachmentCache(File cache, long limit) {
        dir = new File(cache, "zim-pdf");
        this.limit = limit;
    }

    File file(String archive, String entry) { return new File(dir, Bookmark.cacheName(archive, entry)); }

    interface Source { InputStream open() throws IOException; }

    private static boolean regular(File file) {
        return Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    private static File marker(File file) { return new File(file.getPath() + SUFFIX); }

    private static long lastUse(File file) {
        File proof = marker(file);
        return regular(proof) ? proof.lastModified() : file.lastModified(); // Legacy copies have no marker.
    }

    private static String stamp(File file) throws IOException {
        BasicFileAttributes a = Files.readAttributes(file.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!a.isRegularFile()) throw new IOException("Invalid attachment file");
        return a.fileKey() + ":" + a.size() + ":" + a.lastModifiedTime();
    }

    // Keep the stable filename used by saved page positions. Bind the small validation record
    // to the pinned edition, source file, exact attachment key, length and extracted bytes.
    private static byte[] seal(File file, String archive, byte[] digest) throws IOException {
        String id = EditionPlan.CURRENT.manifest + ":" + archive + ":" + file.getName() + ":" + stamp(file);
        MessageDigest hash = PackImport.sha256();
        hash.update(id.getBytes(StandardCharsets.UTF_8));
        return hash.digest(digest);
    }

    private static boolean valid(File file, String archive, byte[] digest) throws IOException {
        File proof = marker(file);
        return digest != null && digest.length == HASH_BYTES && regular(proof) && proof.length() == HASH_BYTES
                && Arrays.equals(seal(file, archive, digest), Files.readAllBytes(proof.toPath()));
    }

    /** The intent carries the digest of the worker's validated copy, not just a reusable path. */
    static boolean acquire(File file, File archive, byte[] digest) {
        synchronized (readers) {
            try {
                if (Files.isSymbolicLink(file.getParentFile().toPath()) || !valid(file, stamp(archive), digest)) return false;
                readers.merge(file, 1, Integer::sum);
                return true;
            } catch (IOException unavailable) { return false; }
        }
    }

    static void release(File file) {
        synchronized (readers) {
            readers.computeIfPresent(file, (key, count) -> count == 1 ? null : count - 1);
        }
    }

    /** Called on the worker for links, search results, bookmarks and study cards alike. */
    byte[] prepare(File file, File archive, long size, Source source) throws IOException {
        synchronized (WRITERS) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (!dir.equals(file.getParentFile()) || Files.isSymbolicLink(dir.toPath())
                    || (!dir.isDirectory() && !dir.mkdirs())) throw new IOException("Attachment storage unavailable");
            if (size <= 0 || size > limit - HASH_BYTES) throw new IOException("Invalid or oversized PDF");
            String version = stamp(archive);
            long now = System.currentTimeMillis();
            if (regular(file) && file.length() == size && regular(marker(file)) && lastUse(file) >= now - MAX_AGE_MS) {
                byte[] digest;
                try (InputStream in = new FileInputStream(file)) { digest = transfer(in, null, size); }
                if (valid(file, version, digest)) {
                    if (!marker(file).setLastModified(now)) throw new IOException("Cannot refresh cached PDF");
                    trim(file, 0);
                    return digest;
                }
            }
            if (!remove(file)) throw new IOException("Another reader is using this PDF");
            trim(null, size + HASH_BYTES);
            File tmp = File.createTempFile("zim-pdf-", ".tmp", dir);
            try {
                byte[] digest;
                try (InputStream in = source.open(); OutputStream out = new FileOutputStream(tmp)) {
                    digest = transfer(in, out, size);
                }
                if (!version.equals(stamp(archive))) throw new IOException("Archive changed during extraction");
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE);
                Files.write(marker(file).toPath(), seal(file, version, digest), StandardOpenOption.CREATE_NEW);
                return digest;
            } catch (IOException failed) {
                remove(file);
                throw failed;
            } finally {
                Files.deleteIfExists(tmp.toPath());
            }
        }
    }

    private static byte[] transfer(InputStream in, OutputStream out, long size) throws IOException {
        MessageDigest hash = PackImport.sha256();
        byte[] buffer = new byte[64 * 1024];
        while (size > 0) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int n = in.read(buffer, 0, (int) Math.min(buffer.length, size));
            if (n <= 0) throw new IOException("Truncated PDF");
            hash.update(buffer, 0, n);
            if (out != null) out.write(buffer, 0, n);
            size -= n;
        }
        if (in.read() != -1) throw new IOException("PDF length changed");
        return hash.digest();
    }

    void clean() throws IOException {
        synchronized (WRITERS) {
            if (Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) trim(null, 0);
        }
    }

    private static boolean remove(File file) throws IOException {
        synchronized (readers) {
            if (readers.containsKey(file)) return false;
            Files.deleteIfExists(marker(file).toPath());
            Files.deleteIfExists(file.toPath());
            return true;
        }
    }

    private boolean room(long used, long needed) {
        return used <= limit - needed && (needed == 0 || dir.getUsableSpace() >= needed);
    }

    private void trim(File keep, long needed) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) throw new IOException("Cannot read attachment cache");
        List<File> copies = new ArrayList<>();
        long used = 0, cutoff = System.currentTimeMillis() - MAX_AGE_MS;
        for (File f : files) {
            if (!regular(f)) continue;
            String name = f.getName();
            // No live writer can own a temporary file while we hold WRITERS.
            if (name.startsWith("zim-pdf-") && name.endsWith(".tmp")) Files.deleteIfExists(f.toPath());
            else if (name.endsWith(".pdf" + SUFFIX)) {
                File pdf = new File(dir, name.substring(0, name.length() - SUFFIX.length()));
                if (!regular(pdf)) Files.deleteIfExists(f.toPath());
            } else if (name.endsWith(".pdf")) {
                if (!f.equals(keep) && lastUse(f) < cutoff && remove(f)) continue;
                used += f.length() + marker(f).length();
                if (!f.equals(keep)) copies.add(f);
            }
        }
        if (room(used, needed)) return;
        copies.sort(Comparator.comparingLong(AttachmentCache::lastUse));
        for (File f : copies) {
            if (room(used, needed)) break;
            long bytes = f.length() + marker(f).length();
            if (remove(f)) used -= bytes;
        }
        if (needed > 0 && !room(used, needed)) throw new IOException("Not enough space for this PDF");
    }
}
