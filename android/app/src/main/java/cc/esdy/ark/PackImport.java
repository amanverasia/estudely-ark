package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Imports a signed Estudely Ark pack from a drive or a nearby phone.
 *
 * <p>The manifest and its signature are read once into memory and the signature is checked against the key
 * built into the app ({@link SshSig#releaseKey()}); the folder's own {@code KEYS/} is never trusted. The signed
 * list must describe exactly this app's pack (same paths, same sizes as the bundled torrent). Nothing on the
 * source is ever written or deleted. Drive copies use {@code .import.part}, separate from web downloads.
 * New files are hashed, synced, read back, hashed again and only then renamed into place. A phone can reuse a
 * prefix bound to the same signed entry, even after re-pairing with a different phone.
 *
 * <p>Pure Java on purpose (no Android types) so the whole flow is unit-testable with a file-backed
 * {@link Source}.
 */
final class PackImport {
    static final int MAX_MANIFEST_BYTES = 8 << 20, MAX_SIG_BYTES = 64 << 10, MAX_ENTRIES = 20_000;
    private static final int CHUNK = 1 << 20;
    static final String IMPORT_PART = ".import.part";

    /** One row of MANIFEST.tsv: pack-relative path, exact size, expected SHA-256 (lowercase hex). */
    static final class Entry {
        final String path;
        final long bytes;
        final String sha256;

        Entry(String path, long bytes, String sha256) {
            this.path = path;
            this.bytes = bytes;
            this.sha256 = sha256;
        }
    }

    /** The verified manifest: the exact signed bytes, the armored signature and the parsed entries in order. */
    static final class Manifest {
        final byte[] bytes;
        final String signature;
        final LinkedHashMap<String, Entry> entries;
        private final Map<String, List<Entry>> subjects = new HashMap<>();

        Manifest(byte[] bytes, String signature, LinkedHashMap<String, Entry> entries) {
            this.bytes = bytes;
            this.signature = signature;
            this.entries = entries;
            for (Entry e : entries.values()) {
                String folder = ModuleCatalog.folderOf(e.path);
                if (folder != null) subjects.computeIfAbsent(folder, ignored -> new ArrayList<>()).add(e);
            }
        }

        List<Entry> filesFor(ModuleCatalog.Module m) {
            if (m.isBook()) {
                Entry book = entries.get(m.id);
                return book == null ? java.util.Collections.emptyList() : java.util.Collections.singletonList(book);
            }
            return subjects.getOrDefault(m.folder, java.util.Collections.emptyList());
        }
    }

    enum Status { NEW, PARTIAL, PRESENT, ALREADY_SAVED, MISSING_ON_SOURCE }

    /** A subject or one independent book. Present files are size-only estimates until copy re-hashes them. */
    static final class SubjectPlan {
        final ModuleCatalog.Module module;
        final List<Entry> files = new ArrayList<>();
        private final Set<String> newBooks = new HashSet<>();
        Status status = Status.NEW;
        long sourceBytes, missingBytes, partialBytes;
        int presentFiles;

        SubjectPlan(ModuleCatalog.Module module) {
            this.module = module;
        }

        private void add(Entry e, boolean present, long partial) {
            files.add(e);
            sourceBytes += e.bytes;
            if (present) presentFiles++;
            else {
                partialBytes += partial;
                missingBytes += e.bytes - partial;
            }
        }

        private void classify(Set<String> verified) {
            if (presentFiles == files.size()) {
                status = verified.contains(module.id) || verified.contains(module.folder)
                        ? Status.ALREADY_SAVED : Status.PRESENT;
            } else if (presentFiles > 0 || partialBytes > 0) status = Status.PARTIAL;
        }
    }

    static final class Summary {
        int imported, alreadySaved, failed;
        boolean cancelled, lowStorage, repeatedMismatch;
        long bytes;
    }

    /** Where the pack comes from. SAF wraps this on Android; tests use a plain folder. */
    interface Opener {
        InputStream open(String rel) throws IOException;
    }

    interface Source extends Opener {
        /** A document provider may return -1 when the length is unknown until EOF. */
        long size(String rel) throws IOException;

        boolean exists(String rel) throws IOException;
    }

    /** Called for a durable independent book or a complete subject, after installing the signed metadata. */
    interface Sink {
        void markImported(Set<String> ids) throws IOException;
    }

    /** Called from the copy thread; implementations must post to their own thread if needed. */
    interface Progress {
        void subject(String id, Status status);

        void file(String id, String rel, long done, long total);

        /** Explicit user cancellation discards the partials of this selection. */
        boolean cancelled();

        /** A system time limit or other involuntary interruption retains them. */
        default boolean interrupted() { return false; }
    }

    /** A source file whose bytes did not match the signed SHA-256. */
    static final class HashMismatchException extends IOException {
        HashMismatchException(String message) {
            super(message);
        }
    }

    private PackImport() {}

    // ---- manifest ----

    /** Reads MANIFEST.tsv and MANIFEST.tsv.sig (bounded) and verifies the signature with the app's key. */
    static Manifest readAndVerify(Opener src, byte[] releaseKey) throws Exception {
        byte[] bytes = readBounded(src, "MANIFEST.tsv", MAX_MANIFEST_BYTES);
        String sig = new String(readBounded(src, "MANIFEST.tsv.sig", MAX_SIG_BYTES), StandardCharsets.US_ASCII);
        SshSig.verify(bytes, sig, releaseKey, SshSig.NAMESPACE);
        return parse(bytes, sig);
    }

    private static byte[] readBounded(Opener src, String rel, int max) throws IOException {
        try (InputStream in = src.open(rel)) {
            return BoundedInput.read(in, rel, max);
        }
    }

    /** Strict parse and validation of the signed manifest text. */
    static Manifest parse(byte[] bytes, String signature) throws IOException {
        String text = decodeUtf8(bytes);
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
        Map<String, String> folded = new HashMap<>(); // lower-case path -> original, for case-only duplicates
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            if (line.trim().isEmpty() || line.startsWith("#")) continue;
            String[] f = line.split("\t", -1);
            if (f.length != 3) throw new IOException("MANIFEST.tsv line " + (i + 1) + " should have three tab-separated fields");
            String path = f[0];
            validatePath(path, i + 1);
            long size;
            try {
                size = Long.parseLong(f[1]);
            } catch (NumberFormatException e) {
                throw new IOException("MANIFEST.tsv line " + (i + 1) + " has an invalid size");
            }
            if (size < 0) throw new IOException("MANIFEST.tsv line " + (i + 1) + " has a negative size");
            String hash = f[2];
            if (!hash.matches("[0-9a-f]{64}")) throw new IOException("MANIFEST.tsv line " + (i + 1) + " has an invalid SHA-256");
            if (entries.size() >= MAX_ENTRIES) throw new IOException("MANIFEST.tsv lists more than " + MAX_ENTRIES + " files");
            if (entries.containsKey(path)) throw new IOException("MANIFEST.tsv lists " + path + " twice");
            String previous = folded.put(path.toLowerCase(Locale.ROOT), path);
            if (previous != null) throw new IOException("MANIFEST.tsv lists " + previous + " and " + path + ", which differ only by case");
            entries.put(path, new Entry(path, size, hash));
        }
        if (entries.isEmpty()) throw new IOException("MANIFEST.tsv lists no files");
        return new Manifest(bytes, signature, entries);
    }

    /** Rejects anything that could escape the pack folder or is not a plain relative path. */
    static void validatePath(String path, int line) throws IOException {
        if (path.isEmpty()) throw new IOException("MANIFEST.tsv line " + line + " has an empty path");
        if (path.getBytes(StandardCharsets.UTF_8).length > 1024) throw new IOException("MANIFEST.tsv line " + line + " has a path longer than 1024 bytes");
        if (path.startsWith("/") || path.indexOf('\\') >= 0) throw new IOException("MANIFEST.tsv line " + line + " has an invalid path: " + path);
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c == 0x7f) throw new IOException("MANIFEST.tsv line " + line + " has a control character in a path");
        }
        String[] segments = path.split("/", -1);
        if (segments[0].indexOf(':') >= 0) throw new IOException("MANIFEST.tsv line " + line + " has a drive letter in a path");
        for (String s : segments) {
            if (s.isEmpty() || s.equals(".") || s.equals(".."))
                throw new IOException("MANIFEST.tsv line " + line + " has an invalid path segment in " + path);
        }
    }

    private static String decodeUtf8(byte[] bytes) throws IOException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("MANIFEST.tsv is not valid UTF-8");
        }
    }

    /**
     * The signed list must describe exactly this app's pack: every entry exists in the torrent with the same
     * size, and every torrent file (except the manifest, its signature and the public key) is listed.
     */
    static void checkCompatible(Manifest m, Map<String, Long> torrentFiles) throws IOException {
        for (Entry e : m.entries.values()) {
            Long size = torrentFiles.get(e.path);
            if (size == null) throw new IOException("This folder is a different Ark release: " + e.path + " is not part of this app's pack");
            if (size != e.bytes) throw new IOException("This folder is a different Ark release: " + e.path + " has a different size");
        }
        for (Map.Entry<String, Long> t : torrentFiles.entrySet()) {
            String path = t.getKey();
            if (path.equals("MANIFEST.tsv") || path.equals("MANIFEST.tsv.sig") || path.equals("KEYS/allowed_signers")) continue;
            if (!m.entries.containsKey(path)) throw new IOException("This folder is incomplete: " + path + " is missing from MANIFEST.tsv");
        }
    }

    // ---- planning ----

    /**
     * Drives offer whole subjects. A phone offers every complete shared subject and, immediately
     * after it, each available ZIM/PDF. A partial share offers only the available books. The
     * untrusted list can narrow the signed catalogue but cannot introduce a book or split a map.
     */
    static List<SubjectPlan> plan(Manifest m, ModuleCatalog catalog, File packDir, Source src, Set<String> verified) throws IOException {
        PhonePartials partials = src instanceof HttpPackSource ? new PhonePartials(packDir) : null;
        if (src instanceof HttpPackSource http) http.loadList();
        List<SubjectPlan> out = new ArrayList<>();
        for (ModuleCatalog.Module module : catalog.modules) {
            SubjectPlan p = new SubjectPlan(module);
            List<SubjectPlan> books = new ArrayList<>();
            boolean sourceOk = true;
            for (Entry e : m.filesFor(module)) {
                boolean shared = false;
                try {
                    if (src.exists(e.path)) {
                        long size = src.size(e.path);
                        shared = size == e.bytes || (partials == null && size == -1);
                    }
                } catch (IOException ignored) {
                    // A drive may not allow access to every folder.
                }
                if (!shared) {
                    sourceOk = false;
                    if (partials != null) continue;
                }
                boolean present = SubjectFiles.readable(packDir, e.path, e.bytes) != null;
                long partial = present || partials == null ? 0 : partials.available(e);
                p.add(e, present, partial);
                ModuleCatalog.Module book = catalog.find(e.path);
                if (book == null || !book.isBook()) continue;
                if (!verified.contains(module.id) && !verified.contains(book.id)) p.newBooks.add(book.id);
                if (partials == null) continue;
                SubjectPlan child = new SubjectPlan(book);
                child.add(e, present, partial);
                child.classify(verified);
                books.add(child);
            }
            if (!p.files.isEmpty() && (sourceOk || partials == null)) {
                if (sourceOk) p.classify(verified);
                else p.status = Status.MISSING_ON_SOURCE;
                out.add(p);
            }
            out.addAll(books);
        }
        return out;
    }

    /** New and resumable picks, with a whole subject taking precedence over its books. */
    static Set<String> defaultSelection(List<SubjectPlan> plans) {
        Set<String> ids = new LinkedHashSet<>();
        for (SubjectPlan p : plans) if (p.status == Status.NEW || p.status == Status.PARTIAL) ids.add(p.module.id);
        for (SubjectPlan p : plans) if (p.module.isBook() && ids.contains(p.module.folder)) ids.remove(p.module.id);
        return ids;
    }

    /** Use the same non-overlapping rows for totals, free-space checks and the actual copy. */
    static List<SubjectPlan> select(List<SubjectPlan> plans, Set<String> ids) {
        Map<String, SubjectPlan> chosen = new LinkedHashMap<>();
        for (SubjectPlan p : plans) if (ids.contains(p.module.id)) chosen.put(p.module.id, p);
        chosen.values().removeIf(p -> p.module.isBook() && chosen.containsKey(p.module.folder));
        return new ArrayList<>(chosen.values());
    }

    static long partialBytes(File packDir) {
        return new PhonePartials(packDir).bytes();
    }

    /** Call from a worker while the library is idle. Never touches torrent or drive stages. */
    static void clearPartials(File packDir) throws IOException {
        new PhonePartials(packDir).clear();
    }

    // ---- copying ----

    /**
     * Copies the given plans (everything except {@link Status#ALREADY_SAVED} and {@link Status#MISSING_ON_SOURCE}).
     * The caller has already checked free space and that nothing else uses the library.
     */
    static Summary copy(Manifest m, List<SubjectPlan> plans, Source src, File packDir, Progress progress, Sink sink)
            throws IOException, InterruptedException {
        Summary summary = new Summary();
        if (plans.isEmpty()) return summary;
        PhonePartials partials = null;
        if (src instanceof HttpPackSource) {
            Set<String> ids = new HashSet<>();
            for (SubjectPlan plan : plans) ids.add(plan.module.id);
            plans = select(plans, ids);
            partials = new PhonePartials(packDir);
        }
        FileCopy copy = new FileCopy(src, packDir, partials, progress);
        try {
            copy.checkStopped();
            if (partials != null) partials.prune(m, plans);
            int mismatches = 0;
            boolean aborted = false, manifestReady = false;
            for (SubjectPlan plan : plans) {
                copy.checkStopped();
                if (plan.status == Status.ALREADY_SAVED) {
                    summary.alreadySaved++;
                    continue;
                }
                if (aborted || plan.status == Status.MISSING_ON_SOURCE) {
                    summary.failed++;
                    continue;
                }
                progress.subject(plan.module.id, plan.status);
                int before = summary.imported;
                boolean publishing = false;
                try {
                    for (int i = 0; i < plan.files.size(); i++) {
                        Entry e = plan.files.get(i);
                        copy.copyFile(e, plan.module.id);
                        summary.bytes += e.bytes;
                        // Checkpoint independent books before starting the next file. The final subject
                        // commit folds them away. Map assets never have individual catalogue IDs.
                        boolean complete = i == plan.files.size() - 1;
                        if (!complete && !plan.newBooks.contains(e.path)) continue;
                        copy.checkStopped();
                        publishing = true;
                        if (!manifestReady) {
                            writeManifestFiles(m, packDir);
                            manifestReady = true;
                            copy.checkStopped();
                        }
                        sink.markImported(java.util.Collections.singleton(complete ? plan.module.id : e.path));
                        publishing = false;
                        // Count a completed selection once, or just the books saved before a stop.
                        summary.imported = complete ? before + 1 : summary.imported + 1;
                    }
                } catch (HashMismatchException e) {
                    copy.checkStopped();
                    mismatches++;
                    summary.failed++;
                    if (mismatches >= 2) {
                        // Return the existing summary: earlier books have already been committed.
                        summary.repeatedMismatch = true;
                        aborted = true;
                    }
                } catch (IOException e) {
                    copy.checkStopped(); // disconnect() can unblock a read after a stop request
                    summary.failed++;
                    summary.lowStorage = e instanceof LowStorage
                            || (packDir.isDirectory() && packDir.getUsableSpace() < LibraryMover.MARGIN_BYTES);
                    // A failed library commit, insufficient space or an expired phone session affects all picks.
                    aborted = publishing || summary.lowStorage || partials != null;
                }
            }
        } catch (InterruptedException stop) {
            summary.cancelled = true;
            if (partials != null && progress.cancelled()) {
                for (SubjectPlan plan : plans) for (Entry e : plan.files) partials.discard(e);
            }
        }
        return summary;
    }

    private static final class LowStorage extends IOException {}

    private static void checkSpace(File packDir, long remaining) throws LowStorage {
        if (remaining > packDir.getUsableSpace() - LibraryMover.MARGIN_BYTES) throw new LowStorage();
    }

    /** One buffer per job, including prefix hashing, local adoption and read-back. */
    private static final class FileCopy {
        private final Source src;
        private final File packDir;
        private final PhonePartials partials;
        private final Progress progress;
        private final byte[] buffer = new byte[CHUNK];

        FileCopy(Source src, File packDir, PhonePartials partials, Progress progress) {
            this.src = src;
            this.packDir = packDir;
            this.partials = partials;
            this.progress = progress;
        }

        void checkStopped() throws InterruptedException {
            if (progress.cancelled() || progress.interrupted() || Thread.currentThread().isInterrupted())
                throw new InterruptedException();
        }

        private MessageDigest hash(File file, long expected) throws IOException, InterruptedException {
            MessageDigest md = sha256();
            long count = 0;
            try (InputStream in = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                for (int n; (n = in.read(buffer)) != -1; ) {
                    checkStopped();
                    if (n > expected - count) throw new HashMismatchException("File grew during verification");
                    md.update(buffer, 0, n);
                    count += n;
                }
            }
            if (count != expected) throw new HashMismatchException("File shrank during verification");
            return md;
        }

        void copyFile(Entry e, String id) throws IOException, InterruptedException {
            checkStopped();
            File target = new File(packDir, e.path);
            checkContained(packDir, target);
            if (target.isFile() && target.length() == e.bytes && hex(hash(target, e.bytes).digest()).equals(e.sha256)) {
                if (partials != null) partials.discard(e);
                progress.file(id, e.path, e.bytes, e.bytes);
                return;
            }
            if (!src.exists(e.path)) throw new IOException("Missing source file");
            long sourceSize = src.size(e.path);
            if (sourceSize != -1 && sourceSize != e.bytes) throw new IOException("Unexpected source size");
            File parent = target.getParentFile();
            if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) throw new IOException("Cannot create folder");
            File part = partials != null ? partials.prepare(e) : new File(parent, target.getName() + IMPORT_PART);
            checkContained(packDir, part);
            try {
                // A drive never resumes an unverified prefix. Reclaim only our own interrupted stage.
                if (partials == null) Files.deleteIfExists(part.toPath());
                transfer(e, id, part);
                // Check the actual disk contents independently of the bytes hashed as they arrived.
                if (!hex(hash(part, e.bytes).digest()).equals(e.sha256))
                    throw new HashMismatchException("File changed while being written");
                checkStopped();
                checkSpace(packDir, 0);
                // Fail closed if this volume cannot replace atomically; never delete the old target first.
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                LibraryMover.syncDirectory(parent);
                if (partials != null) LibraryMover.syncDirectory(part.getParentFile());
            } catch (IOException | InterruptedException | RuntimeException ex) {
                if (partials == null || ex instanceof HashMismatchException || part.length() == 0)
                    Files.deleteIfExists(part.toPath());
                throw ex;
            }
        }

        private void transfer(Entry e, String id, File part) throws IOException, InterruptedException {
            long offset = partials == null ? 0 : part.length();
            while (true) {
                checkStopped();
                // A same-length damaged target was free in the preview but needs a full replacement.
                checkSpace(packDir, e.bytes - offset);
                // Hash before connecting; a multi-GB prefix may take longer than a socket timeout.
                MessageDigest md = offset > 0 ? hash(part, offset) : sha256();
                checkStopped();
                boolean complete = offset > 0 && offset == e.bytes;
                try (InputStream in = complete ? null : src instanceof HttpPackSource http
                        ? http.openFile(e, offset) : src.open(e.path);
                     FileChannel out = FileChannel.open(part.toPath(), StandardOpenOption.CREATE,
                             StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    checkStopped();
                    if (in instanceof HttpPackSource.Response response && response.offset != offset) {
                        offset = 0; // full 200 instead of a valid 206
                        md.reset();
                    }
                    if (offset == 0) out.truncate(0);
                    if (out.size() != offset) throw new HashMismatchException("Staged file changed");
                    out.position(offset);
                    if (offset > 0) progress.file(id, e.path, offset, e.bytes);
                    try {
                        if (in != null) stream(e, id, offset, in, Channels.newOutputStream(out), md);
                    } finally {
                        out.force(true);
                    }
                }
                if (hex(md.digest()).equals(e.sha256)) return;
                if (offset == 0) throw new HashMismatchException("File does not match its SHA-256");
                // A previously interrupted prefix is untrusted. Try a clean copy once, never a loop
                // of repeated retries against a corrupt sender.
                Files.delete(part.toPath());
                offset = 0;
            }
        }

        private void stream(Entry e, String id, long done, InputStream in, OutputStream out, MessageDigest md)
                throws IOException, InterruptedException {
            long nextCheck = done;
            while (true) {
                checkStopped();
                int n = in.read(buffer);
                if (n <= 0) break;
                checkStopped();
                if (n > e.bytes - done) throw new HashMismatchException("Source longer than expected");
                if (done >= nextCheck) {
                    checkSpace(packDir, e.bytes - done);
                    nextCheck = done + (partials == null ? CHUNK : 32L * CHUNK);
                }
                md.update(buffer, 0, n);
                out.write(buffer, 0, n);
                done += n;
                progress.file(id, e.path, done, e.bytes);
            }
            if (done != e.bytes) throw new IOException("Source ended early");
        }
    }

    /** Persists the verified manifest and signature into {@code packDir} so sharing and re-checks work offline. */
    static void writeManifestFiles(Manifest m, File packDir) throws IOException {
        writeAtomic(packDir, "MANIFEST.tsv", m.bytes);
        writeAtomic(packDir, "MANIFEST.tsv.sig", m.signature.getBytes(StandardCharsets.US_ASCII));
    }

    private static void writeAtomic(File packDir, String name, byte[] content) throws IOException {
        if (!packDir.isDirectory() && !packDir.mkdirs()) throw new IOException("Could not create " + packDir.getName());
        File target = new File(packDir, name);
        checkContained(packDir, target);
        if (target.isFile() && target.length() == content.length
                && java.util.Arrays.equals(Files.readAllBytes(target.toPath()), content)) return;
        File part = new File(packDir, name + IMPORT_PART);
        checkContained(packDir, part);
        checkSpace(packDir, content.length);
        try {
            try (FileChannel out = FileChannel.open(part.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
                Channels.newOutputStream(out).write(content);
                out.force(true);
            }
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(part.toPath());
        }
        LibraryMover.syncDirectory(packDir);
    }

    /** Defence in depth: the final path must stay under the pack folder and have no symlinked parent. */
    private static void checkContained(File packDir, File target) throws IOException {
        if (Files.isSymbolicLink(packDir.toPath()) || (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(target.toPath(), LinkOption.NOFOLLOW_LINKS)))
            throw new IOException("Invalid library destination");
        Path root = packDir.getCanonicalFile().toPath();
        Path resolved = target.getCanonicalFile().toPath();
        if (!resolved.startsWith(root) || resolved.equals(root)) throw new IOException("Refusing to write outside the library");
        for (File p = target.getParentFile(); p != null && !p.equals(packDir); p = p.getParentFile()) {
            if (Files.isSymbolicLink(p.toPath())) throw new IOException("Refusing to write through a link");
        }
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static String hex(byte[] bytes) {
        String digits = "0123456789abcdef";
        char[] out = new char[bytes.length * 2];
        int i = 0;
        for (byte b : bytes) {
            out[i++] = digits.charAt((b & 255) >>> 4);
            out[i++] = digits.charAt(b & 15);
        }
        return new String(out);
    }
}
