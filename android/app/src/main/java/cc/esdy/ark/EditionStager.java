package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Additive installation under the engine's exclusive import reservation. The commit point is one
 * durable ready-set edit, not a series of per-file readiness changes. No existing pack file is replaced.
 * On retry the signed target is the journal: re-hash both completed staging files and any published
 * files left by a crash before the edit. Never infer readiness from a filename or a stored progress bit.
 */
final class EditionStager {
    enum Phase { COPY, VERIFY, COMMIT }

    interface Progress {
        void update(Phase phase, String path, long done, long total) throws InterruptedException;
    }

    static final class Space extends IOException {}
    static final class Conflict extends IOException {
        final String path;
        Conflict(String path) { this.path = path; }
    }
    static final class Damaged extends IOException {
        final String path;
        Damaged(String path) { this.path = path; }
    }

    private static final String PART = "copy.part";
    private enum Location { PACK, CACHE, COPY }

    private static final class Slot {
        final PackImport.Entry entry;
        final File cached;
        final Location location;

        Slot(PackImport.Entry entry, File pack, File cache) throws IOException {
            this.entry = entry;
            File target = output(pack, entry.path, false);
            cached = new File(cache, EditionPlan.hash(entry.path.getBytes(StandardCharsets.UTF_8)) + ".ready");
            if (exists(target)) {
                if (target.length() != entry.bytes) throw new Conflict(entry.path);
                location = Location.PACK;
            } else if (exists(cached) && cached.length() == entry.bytes) {
                location = Location.CACHE;
            } else {
                location = Location.COPY;
            }
        }
    }

    private final EditionPlan plan;
    final File pack;
    private final File cache;
    final Set<String> paths;
    private final List<Slot> slots = new ArrayList<>();
    final long copyBytes, localBytes, stagedBytes, peakExtra;
    private final long largestCopy, verifyBytes;

    /** Read-only preview. Size-matched local and staged files get provisional credit until read-back. */
    EditionStager(EditionPlan plan, File pack, Set<String> paths) throws IOException {
        this.plan = plan;
        this.pack = pack;
        this.paths = Collections.unmodifiableSet(new LinkedHashSet<>(paths));
        cache = cacheDirectory(pack, plan.pin);
        long copy = 0, local = 0, staged = 0, largest = 0;
        for (PackImport.Entry e : plan.outputs(this.paths)) {
            Slot slot = new Slot(e, pack, cache);
            slots.add(slot);
            switch (slot.location) {
                case PACK: local = Math.addExact(local, e.bytes); break;
                case CACHE: staged = Math.addExact(staged, e.bytes); break;
                case COPY:
                    copy = Math.addExact(copy, e.bytes);
                    largest = Math.max(largest, e.bytes);
                    break;
            }
        }
        copyBytes = copy;
        localBytes = local;
        stagedBytes = staged;
        largestCopy = largest;
        peakExtra = Math.addExact(copy, LibraryMover.MARGIN_BYTES);
        verifyBytes = Math.addExact(copy, Math.addExact(local, staged));
    }

    /** Call only after explicit review. The caller holds the reservation through both callbacks. */
    void install(PackImport.Source source, long free, boolean removable, Progress progress,
                 LibraryMover.Commit prepare, LibraryMover.Commit commit) throws Exception {
        plan.recheck(source);
        EditionStager now = new EditionStager(plan, pack, paths);
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i).location != now.slots.get(i).location) throw new Conflict(slots.get(i).entry.path);
        }
        if (peakExtra > free || (removable && largestCopy > LibraryMover.FAT32_MAX_FILE)) throw new Space();
        progress.update(Phase.COPY, "", 0, copyBytes);
        prepare.run(); // Invalidate torrent resume data before any changes on disk.
        directory(pack, true);
        directory(cache, true);
        File part = new File(cache, PART);
        if (exists(part)) Files.delete(part.toPath()); // Only an interrupted, unverified partial copy.
        byte[] buffer = new byte[256 * 1024];
        long done = 0;
        for (Slot slot : slots) {
            if (slot.location != Location.COPY) continue;
            if (exists(slot.cached)) Files.delete(slot.cached.toPath()); // Wrong-length cache entry.
            try (InputStream in = plan.open(source, slot.entry.path)) {
                try (FileChannel out = FileChannel.open(part.toPath(), StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE)) {
                    stream(slot.entry, in, out, buffer, progress, done, copyBytes);
                    out.force(true);
                }
                publish(part, slot.cached);
            } finally {
                Files.deleteIfExists(part.toPath());
            }
            done += slot.entry.bytes;
        }

        // Finish verification of the entire selection before exposing even one new file at its final path.
        done = 0;
        for (Slot slot : slots) {
            File file = slot.location == Location.PACK ? output(pack, slot.entry.path, false) : slot.cached;
            if (!exists(file)) throw new Conflict(slot.entry.path);
            try (InputStream in = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                stream(slot.entry, in, null, buffer, progress, done, verifyBytes);
            } catch (Damaged damage) {
                if (slot.location == Location.PACK) throw new Conflict(slot.entry.path);
                Files.delete(file.toPath()); // Retry copies this one again. Keep the other complete files.
                LibraryMover.syncDirectory(cache);
                throw damage;
            }
            done += slot.entry.bytes;
        }

        // Last cancellation point. A process death after any rename is safe: nothing was overwritten.
        progress.update(Phase.COMMIT, "", 0, 0);
        Set<File> adopted = new LinkedHashSet<>();
        for (Slot slot : slots) {
            File target = output(pack, slot.entry.path, slot.location != Location.PACK);
            if (slot.location == Location.PACK) {
                if (!exists(target) || target.length() != slot.entry.bytes) throw new Conflict(slot.entry.path);
                adopted.add(target.getParentFile());
                continue;
            }
            if (exists(target) || !exists(slot.cached)) throw new Conflict(slot.entry.path);
            publish(slot.cached, target);
        }
        // A previous process may have died between a rename and its directory sync.
        for (File dir : adopted) LibraryMover.syncDirectory(dir);
        String[] remaining = cache.list();
        if (remaining != null && remaining.length == 0) {
            Files.delete(cache.toPath());
            LibraryMover.syncDirectory(pack);
        }
        commit.run();
    }

    /** Bound the stream by the signed length even for providers reporting an unknown or stale size. */
    private static void stream(PackImport.Entry e, InputStream in, FileChannel out, byte[] buffer,
                               Progress progress, long done, long total) throws IOException, InterruptedException {
        Phase phase = out == null ? Phase.VERIFY : Phase.COPY;
        progress.update(phase, e.path, done, total);
        MessageDigest digest = EditionPlan.digest();
        long left = e.bytes;
        while (left > 0) {
            int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (n <= 0) throw new Damaged(e.path);
            digest.update(buffer, 0, n);
            if (out != null) {
                ByteBuffer data = ByteBuffer.wrap(buffer, 0, n);
                while (data.hasRemaining()) out.write(data);
            }
            left -= n;
            done += n;
            progress.update(phase, e.path, done, total);
        }
        if (in.read() != -1 || !PackImport.hex(digest.digest()).equals(e.sha256)) throw new Damaged(e.path);
    }

    /** Same volume only. There is deliberately no delete-and-copy fallback. */
    private static void publish(File from, File to) throws IOException {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
        LibraryMover.syncDirectory(to.getParentFile());
        if (!from.getParentFile().equals(to.getParentFile())) LibraryMover.syncDirectory(from.getParentFile());
    }

    private static File cacheDirectory(File pack, EditionPlan.Pin pin) throws IOException {
        if (!Files.isDirectory(pack.getParentFile().toPath(), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Storage unavailable");
        directory(pack, false);
        File cache = new File(pack, ".ark-edition-" + pin.manifest);
        directory(cache, false);
        return cache;
    }

    /** Inspect each path component, including missing parents and the final file, without following links. */
    private static File output(File pack, String path, boolean create) throws IOException {
        directory(pack, false);
        File parent = pack;
        String[] parts = path.split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            parent = new File(parent, parts[i]);
            directory(parent, create);
        }
        return new File(parent, parts[parts.length - 1]);
    }

    private static void directory(File dir, boolean create) throws IOException {
        if (Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.notExists(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Unsafe directory");
        if (create) {
            Files.createDirectory(dir.toPath());
            LibraryMover.syncDirectory(dir.getParentFile());
        }
    }

    private static boolean exists(File file) throws IOException {
        if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return true;
        if (Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
        throw new IOException("Unsafe file");
    }

    /** Explicit cleanup only. Never recurse or touch published files, even after a failed ready-set edit. */
    static void discard(File pack, EditionPlan.Pin pin) throws IOException {
        File cache = cacheDirectory(pack, pin);
        if (Files.notExists(cache.toPath(), LinkOption.NOFOLLOW_LINKS)) return;
        File[] files = cache.listFiles();
        if (files == null) throw new IOException("Cannot read staging folder");
        for (File file : files) {
            if ((!PART.equals(file.getName()) && !file.getName().matches("[0-9a-f]{64}\\.ready")) || !exists(file))
                throw new IOException("Unexpected staging file");
        }
        for (File file : files) Files.delete(file.toPath());
        Files.delete(cache.toPath());
        LibraryMover.syncDirectory(pack);
    }
}
