package cc.esdy.ark;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * Moves the library folder between storage locations (phone storage, SD card) without risking the only copy.
 * Plain Java (no Android), so the crash-recovery rules are unit-tested.
 *
 * Order: journal COPY -> copy into "<name>.moving" next to the target, hashing every file -> read every copied
 * file back and compare hashes (SD cards can fail silently) -> persist those hashes in the journal's storage ->
 * fsync and rename to the target -> durably switch the library -> journal DELETE -> delete the old copy.
 * Recovery verifies the active copy and every remaining file on the other volume before deleting anything.
 * When only the other volume is missing the journal stays, but the active library is usable.
 */
final class LibraryMover {
    /** Space kept free on the target beyond the library itself. */
    static final long MARGIN_BYTES = 200_000_000L;
    /** FAT32 (common on older or small SD cards) can't hold files of 4 GiB or more. */
    static final long FAT32_MAX_FILE = 4L * 1024 * 1024 * 1024 - 1;

    interface Progress {
        void update(long doneBytes, long totalBytes);
        boolean cancelled();
        default void phase(int label) { }
    }

    interface Commit {
        void run() throws IOException;
    }

    enum Phase { NONE, COPY, DELETE }

    /** DEFERRED permits use of the active library, but no new move. BLOCKED means it isn't safe to use yet. */
    enum Result { NONE, FINISHED, UNDONE, DEFERRED, BLOCKED }

    /** Persistent move record plus the hashes needed to validate a copy after a crash or power loss. */
    static final class Journal {
        final File file;
        private final File hashes, clearing;
        private final Predicate<File> mounted;

        Journal(File file, Predicate<File> mounted) {
            this.file = file;
            hashes = new File(file.getPath() + ".hashes");
            clearing = new File(file.getPath() + ".clearing");
            this.mounted = mounted;
        }

        private boolean available(File pack) {
            File root = pack.getParentFile();
            return root != null && mounted.test(root) && !Files.isSymbolicLink(root.toPath());
        }

        /** Avoid repeating a full library recheck on every resume while waiting for the same card. */
        boolean bothMounted() {
            String[] j = read();
            return j != null && available(new File(j[1])) && available(new File(j[2]));
        }

        void write(Phase phase, File from, File to) throws IOException {
            File tmp = new File(file.getPath() + ".tmp");
            writeSynced(tmp, (phase + "\n" + from.getAbsolutePath() + "\n" + to.getAbsolutePath() + "\n").getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            syncDirectory(file.getParentFile());
        }

        /** {phase, from, to} or null when no valid move is recorded. */
        String[] read() {
            try {
                if (!file.isFile()) return null;
                String[] l = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).split("\n");
                if (l.length < 3) return null;
                Phase phase = Phase.valueOf(l[0]);
                if (phase == Phase.NONE || l[1].isEmpty() || l[2].isEmpty()
                        || !new File(l[1]).isAbsolute() || !new File(l[2]).isAbsolute()) return null;
                return new String[]{l[0], l[1], l[2]};
            } catch (IOException | IllegalArgumentException e) { return null; }
        }

        void writeHashes(Map<String, String> values) throws IOException {
            StringBuilder text = new StringBuilder();
            for (Map.Entry<String, String> e : new TreeMap<>(values).entrySet()) {
                String path = Base64.getUrlEncoder().withoutPadding().encodeToString(e.getKey().getBytes(StandardCharsets.UTF_8));
                text.append(path).append('\t').append(e.getValue()).append('\n');
            }
            File tmp = new File(hashes.getPath() + ".tmp");
            writeSynced(tmp, text.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), hashes.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            syncDirectory(hashes.getParentFile());
        }

        Map<String, String> readHashes() {
            try {
                if (!hashes.isFile()) return null;
                Map<String, String> out = new HashMap<>();
                for (String line : new String(Files.readAllBytes(hashes.toPath()), StandardCharsets.UTF_8).split("\n")) {
                    if (line.isEmpty()) continue;
                    String[] parts = line.split("\t");
                    if (parts.length != 2 || !parts[1].matches("[0-9a-f]{64}")) return null;
                    String path = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
                    if (!validRelativePath(path) || out.put(path, parts[1]) != null) return null;
                }
                return out;
            } catch (IOException | IllegalArgumentException e) { return null; }
        }

        boolean isClear() {
            return Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
                    && Files.notExists(clearing.toPath(), LinkOption.NOFOLLOW_LINKS)
                    && Files.notExists(hashes.toPath(), LinkOption.NOFOLLOW_LINKS);
        }

        void clear() throws IOException {
            // Record that cleanup finished before unlinking either half of the evidence. A crash
            // between the two deletes must not leave a permanently blocked orphan hash list.
            Files.move(file.toPath(), clearing.toPath(), StandardCopyOption.ATOMIC_MOVE);
            finishClear();
        }

        private void finishClear() throws IOException {
            syncDirectory(file.getParentFile());
            Files.deleteIfExists(hashes.toPath());
            syncDirectory(file.getParentFile());
            Files.delete(clearing.toPath());
            syncDirectory(file.getParentFile());
        }
    }

    private static boolean validRelativePath(String path) {
        if (path.isEmpty() || path.startsWith("/") || path.contains("\\")) return false;
        for (String part : path.split("/")) if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
        return true;
    }

    static long treeSize(File file) throws IOException {
        rejectSymlink(file);
        if (file.isFile()) return file.length();
        File[] list = file.listFiles();
        if (list == null) throw new IOException("cannot read " + file);
        long n = 0;
        for (File f : list) n += treeSize(f);
        return n;
    }

    static long largestFile(File file) throws IOException {
        rejectSymlink(file);
        if (file.isFile()) return file.length();
        File[] list = file.listFiles();
        if (list == null) throw new IOException("cannot read " + file);
        long m = 0;
        for (File f : list) m = Math.max(m, largestFile(f));
        return m;
    }

    /**
     * Moves the folder {@code from} to {@code to} (which must not exist yet).
     * @param freeAtTarget usable bytes on the target volume
     * @param fat32 the target may be FAT32 (refuse files of 4 GiB or more)
     * @param commit switches the library to {@code to}; must be durable when it returns
     */
    static Result move(File from, File to, Journal journal, long freeAtTarget, boolean fat32,
                       Progress progress, Commit commit) throws IOException, InterruptedException {
        if (!journal.isClear()) throw new IOException("finish the interrupted library move first");
        if (!journal.available(from) || !journal.available(to)) throw new IOException("storage unavailable");
        if (!from.getName().equals(to.getName())) throw new IOException("invalid target library folder");
        if (!from.isDirectory()) throw new IOException("nothing to move");
        File staging = new File(to.getParentFile(), to.getName() + ".moving");
        if (!Files.notExists(to.toPath(), LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(staging.toPath(), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("the target already has a library or staging folder");
        long total = treeSize(from);
        if (total + MARGIN_BYTES > freeAtTarget)
            throw new IOException("not enough space: the library needs " + total + " bytes plus room to spare");
        if (fat32 && largestFile(from) > FAT32_MAX_FILE)
            throw new IOException("a file is larger than this card's file system allows (4 GB)");
        journal.write(Phase.COPY, from, to);
        Map<String, String> hashes = new HashMap<>();
        long[] done = {0};
        try {
            progress.phase(R.string.move_copy);
            byte[] buffer = new byte[1 << 20];
            copyTree(from, staging, "", hashes, done, total, progress, buffer);
            progress.phase(R.string.move_check);
            verifyTree(staging, hashes, progress, buffer);
            syncDirectories(staging);
            journal.writeHashes(hashes);
            if (progress.cancelled()) throw new InterruptedException("cancelled");
            if (!Files.notExists(to.toPath(), LinkOption.NOFOLLOW_LINKS))
                throw new IOException("the target already has a library folder");
            Files.move(staging.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
            syncDirectory(to.getParentFile());
            progress.phase(R.string.move_finish);
            if (!journal.available(from) || !journal.available(to) || !to.isDirectory())
                throw new IOException("storage unavailable");
        } catch (IOException | InterruptedException | RuntimeException e) {
            // A failed copy can itself be a card removal. Use exactly the same checks as on restart.
            try { recover(journal, from); } catch (IOException cleanup) { e.addSuppressed(cleanup); }
            throw e;
        }
        commit.run();
        journal.write(Phase.DELETE, from, to);
        return recover(journal, to);
    }

    /**
     * The durable location decides which copy is active, even if the process died between the switch
     * and writing DELETE. Check that copy first, including when the cleanup volume is disconnected.
     */
    static Result recover(Journal journal, File current) throws IOException {
        if (Files.isRegularFile(journal.clearing.toPath(), LinkOption.NOFOLLOW_LINKS)
                && Files.notExists(journal.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            journal.finishClear();
            return Result.NONE;
        }
        String[] j = journal.read();
        if (j == null) return journal.isClear() ? Result.NONE : Result.BLOCKED;
        Phase phase = Phase.valueOf(j[0]);
        File from = new File(j[1]).getAbsoluteFile(), to = new File(j[2]).getAbsoluteFile();
        File active = current == null ? null : current.getAbsoluteFile();
        if (active == null || !journal.available(active) || !Files.isDirectory(active.toPath(), LinkOption.NOFOLLOW_LINKS))
            return Result.BLOCKED;
        if (from.equals(to) || !from.getName().equals(to.getName()) || (!active.equals(from) && !active.equals(to)))
            throw new IOException("the move journal doesn't match the current library; no files were deleted");
        boolean switched = active.equals(to);
        if (!switched && phase != Phase.COPY)
            throw new IOException("the move journal is inconsistent; no files were deleted");

        Object activeKey = fileKey(active);
        Map<String, String> hashes = journal.readHashes();
        byte[] buffer = new byte[1 << 20];
        // Before the hash list is published, COPY has only written staging; the source is untouched.
        if (hashes == null) {
            if (switched || !Files.notExists(journal.hashes.toPath(), LinkOption.NOFOLLOW_LINKS))
                throw new IOException("the copied-file hashes are unavailable; no files were deleted");
        } else {
            // An empty library also produces a zero-byte record. Don't trust it for a non-empty tree.
            if (hashes.isEmpty()) checkFiles(active, "", hashes, null, new ArrayList<>(), buffer);
            try { verifyTree(active, hashes, null, buffer); }
            catch (InterruptedException impossible) { throw new IOException(impossible); }
        }

        File other = switched ? from : to;
        if (!journal.available(active) || !Objects.equals(activeKey, fileKey(active))) return Result.BLOCKED;
        if (!journal.available(other)) return Result.DEFERRED;
        try {
            File discard = other;
            if (!switched) {
                File staging = new File(to.getParentFile(), to.getName() + ".moving");
                if (Files.notExists(to.toPath(), LinkOption.NOFOLLOW_LINKS)) discard = staging;
                else if (hashes == null || !Files.notExists(staging.toPath(), LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("unexpected library on the target; no files were deleted");
            }
            List<File> checked = new ArrayList<>();
            Object discardKey = null;
            if (!Files.notExists(discard.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                rejectSymlink(discard);
                if (Files.isSameFile(discard.toPath(), active.toPath()))
                    throw new IOException("the move journal points to the active library; no files were deleted");
                discardKey = fileKey(discard);
                if (!checkFiles(discard, "", hashes, active, checked, buffer)) return Result.DEFERRED;
            }
            // A card can be swapped during a long hash pass. Recheck mounts and directory identities
            // where the filesystem supplies them, then remove only the paths we actually checked.
            if (!journal.available(active) || !Objects.equals(activeKey, fileKey(active))) return Result.BLOCKED;
            if (!journal.available(other) || (!checked.isEmpty() && !Objects.equals(discardKey, fileKey(discard))))
                return Result.DEFERRED;
            for (File f : checked) Files.delete(f.toPath());
            syncDirectory(other.getParentFile());
            if (!Files.notExists(discard.toPath(), LinkOption.NOFOLLOW_LINKS)) return Result.DEFERRED;
        } catch (IOException e) {
            if (!journal.available(active)) return Result.BLOCKED;
            if (!journal.available(other)) return Result.DEFERRED;
            throw e;
        }
        if (!journal.available(active)) return Result.BLOCKED;
        if (!journal.available(other)) return Result.DEFERRED;
        journal.clear();
        return switched ? Result.FINISHED : Result.UNDONE;
    }

    private static Object fileKey(File dir) throws IOException {
        return Files.readAttributes(dir.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
    }

    // Interrupted DELETE can leave a subset. A matching name alone proves nothing on a reinserted card.
    // For a pre-rename crash without hashes, only an exact prefix of a source file can be a partial copy.
    private static boolean checkFiles(File dir, String prefix, Map<String, String> hashes, File source,
                                      List<File> checked, byte[] buffer) throws IOException {
        rejectSymlink(dir);
        File[] children = dir.listFiles();
        if (children == null) throw new IOException("cannot read " + dir);
        for (File child : children) {
            rejectSymlink(child);
            String path = prefix + child.getName();
            if (child.isDirectory()) {
                if (!checkFiles(child, path + "/", hashes, source, checked, buffer)) return false;
                continue;
            }
            if (!child.isFile()) throw new IOException("unexpected file " + path);
            String expected;
            if (hashes != null) {
                expected = hashes.get(path);
                if (expected == null) throw new IOException("missing move record for " + path + "; no files were deleted");
            } else {
                File original = checkedFile(source, path);
                if (child.length() > original.length()) return false;
                expected = hashFile(original, child.length(), buffer);
            }
            if (!hashFile(child, Long.MAX_VALUE, buffer).equals(expected)) return false;
            checked.add(child);
        }
        checked.add(dir);
        return true;
    }

    private static void copyTree(File src, File dst, String rel, Map<String, String> hashes, long[] done, long total,
                                 Progress progress, byte[] buf) throws IOException, InterruptedException {
        rejectSymlink(src);
        Files.createDirectory(dst.toPath());
        File[] list = src.listFiles();
        if (list == null) throw new IOException("cannot read " + src);
        List<File> files = new ArrayList<>(java.util.Arrays.asList(list));
        files.sort((a, b) -> a.getName().compareTo(b.getName()));
        for (File f : files) {
            rejectSymlink(f);
            String r = rel.isEmpty() ? f.getName() : rel + "/" + f.getName();
            File out = new File(dst, f.getName());
            if (f.isDirectory()) { copyTree(f, out, r, hashes, done, total, progress, buf); continue; }
            MessageDigest md = sha256();
            try (InputStream in = new FileInputStream(f);
                 FileChannel o = FileChannel.open(out.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                for (int n; (n = in.read(buf)) > 0; ) {
                    if (progress.cancelled()) throw new InterruptedException("cancelled");
                    ByteBuffer chunk = ByteBuffer.wrap(buf, 0, n);
                    while (chunk.hasRemaining()) o.write(chunk);
                    md.update(buf, 0, n);
                    done[0] += n;
                    progress.update(done[0], total);
                }
                o.force(true);
            }
            hashes.put(r, PackImport.hex(md.digest()));
        }
    }

    private static void verifyTree(File dir, Map<String, String> hashes, Progress progress, byte[] buffer)
            throws IOException, InterruptedException {
        for (Map.Entry<String, String> e : hashes.entrySet()) {
            if (progress != null && progress.cancelled()) throw new InterruptedException("cancelled");
            File f = checkedFile(dir, e.getKey());
            if (!hashFile(f, Long.MAX_VALUE, buffer).equals(e.getValue()))
                throw new IOException("the copy of " + e.getKey() + " doesn't match the original");
        }
    }

    private static File checkedFile(File dir, String path) throws IOException {
        File f = dir;
        rejectSymlink(dir);
        for (String part : path.split("/")) {
            f = new File(f, part);
            rejectSymlink(f);
        }
        if (!f.isFile()) throw new IOException("missing library file " + path);
        return f;
    }

    private static void rejectSymlink(File f) throws IOException {
        if (Files.isSymbolicLink(f.toPath())) throw new IOException("symbolic links are not supported: " + f);
    }

    private static void writeSynced(File f, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
            out.getFD().sync();
        }
    }

    /** Linux/Android directory fsync: makes file creation, renames and journal updates durable across power loss. */
    static void syncDirectory(File dir) throws IOException {
        if (dir == null) throw new IOException("missing parent folder");
        try (FileChannel channel = FileChannel.open(dir.toPath(), StandardOpenOption.READ)) {
            channel.force(true);
        }
    }

    private static void syncDirectories(File dir) throws IOException {
        rejectSymlink(dir);
        File[] list = dir.listFiles();
        if (list == null) throw new IOException("cannot read " + dir);
        for (File f : list) if (f.isDirectory()) syncDirectories(f);
        syncDirectory(dir);
    }

    static String hashFile(File f) throws IOException {
        return hashFile(f, Long.MAX_VALUE, new byte[1 << 20]);
    }

    private static String hashFile(File f, long limit, byte[] buf) throws IOException {
        MessageDigest md = sha256();
        try (InputStream in = new FileInputStream(f)) {
            while (limit > 0) {
                int n = in.read(buf, 0, (int) Math.min(limit, buf.length));
                if (n < 0) break;
                md.update(buf, 0, n);
                limit -= n;
            }
        }
        return PackImport.hex(md.digest());
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
