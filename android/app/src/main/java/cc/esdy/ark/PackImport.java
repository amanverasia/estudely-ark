package cc.esdy.ark;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Imports an existing signed Estudely Ark pack from a USB drive, SD card or any folder Android can read.
 *
 * <p>The manifest and its signature are read once into memory and the signature is checked against the key
 * built into the app ({@link SshSig#releaseKey()}); the folder's own {@code KEYS/} is never trusted. The signed
 * list must describe exactly this app's pack (same paths, same sizes as the bundled torrent). Nothing on the
 * source is ever written or deleted, and every destination file is written as {@code .part}, hashed, synced,
 * read back, hashed again and only then renamed into place. There is no journal: a crash leaves at most
 * disposable {@code .part} files, and the next import re-hashes complete files and adopts them.
 *
 * <p>Pure Java on purpose (no Android types) so the whole flow is unit-testable with a file-backed
 * {@link Source}.
 */
final class PackImport {
    static final int MAX_MANIFEST_BYTES = 8 << 20, MAX_SIG_BYTES = 64 << 10, MAX_ENTRIES = 20_000;
    private static final int CHUNK = 1 << 20;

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

        Manifest(byte[] bytes, String signature, LinkedHashMap<String, Entry> entries) {
            this.bytes = bytes;
            this.signature = signature;
            this.entries = entries;
        }
    }

    enum Status { NEW, PARTIAL, PRESENT, ALREADY_SAVED, MISSING_ON_SOURCE }

    /** What importing one subject would do, computed before anything is written. */
    static final class SubjectPlan {
        final ModuleCatalog.Module module;
        final List<Entry> files = new ArrayList<>();
        Status status = Status.NEW;
        long sourceBytes, missingBytes;
        int presentFiles;

        SubjectPlan(ModuleCatalog.Module module) {
            this.module = module;
        }
    }

    static final class Summary {
        int imported, alreadySaved, failed;
        boolean cancelled;
        long bytes;
    }

    /** Where the pack comes from. SAF wraps this on Android; tests use a plain folder. */
    interface Source {
        InputStream open(String rel) throws IOException;

        long size(String rel) throws IOException;

        boolean exists(String rel) throws IOException;
    }

    /** Called after every file of a subject is durably in place. */
    interface Sink {
        void markImported(Set<String> ids) throws IOException;
    }

    /** Called from the copy thread; implementations must post to their own thread if needed. */
    interface Progress {
        void subject(String id, Status status);

        void file(String id, String rel, long done, long total);

        boolean cancelled();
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
    static Manifest readAndVerify(Source src, byte[] releaseKey) throws Exception {
        byte[] bytes = readBounded(src, "MANIFEST.tsv", MAX_MANIFEST_BYTES);
        String sig = new String(readBounded(src, "MANIFEST.tsv.sig", MAX_SIG_BYTES), StandardCharsets.US_ASCII);
        SshSig.verify(bytes, sig, releaseKey, SshSig.NAMESPACE);
        return parse(bytes, sig);
    }

    private static byte[] readBounded(Source src, String rel, int max) throws IOException {
        try (InputStream in = src.open(rel)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int total = 0;
            for (int n; (n = in.read(buf)) > 0; ) {
                total += n;
                if (total > max) throw new IOException(rel + " is larger than expected");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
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

    /** Groups the manifest by catalogue subject and checks what is already on this phone. */
    static List<SubjectPlan> plan(Manifest m, ModuleCatalog catalog, File packDir, Source src, Set<String> verified) throws IOException {
        Map<ModuleCatalog.Module, SubjectPlan> plans = new LinkedHashMap<>();
        for (ModuleCatalog.Module module : catalog.modules) plans.put(module, new SubjectPlan(module));
        for (Entry e : m.entries.values()) {
            ModuleCatalog.Module module = null;
            for (ModuleCatalog.Module candidate : plans.keySet()) {
                if (candidate.contains(e.path)) {
                    module = candidate;
                    break;
                }
            }
            if (module == null) continue; // not something the app can show or read
            plans.get(module).files.add(e);
        }
        List<SubjectPlan> out = new ArrayList<>();
        for (SubjectPlan p : plans.values()) {
            if (p.files.isEmpty()) continue;
            boolean sourceOk = true;
            for (Entry e : p.files) {
                p.sourceBytes += e.bytes;
                File target = new File(packDir, e.path);
                if (target.isFile() && target.length() == e.bytes) p.presentFiles++;
                else p.missingBytes += e.bytes;
                try {
                    if (!src.exists(e.path) || src.size(e.path) != e.bytes) sourceOk = false;
                } catch (IOException ex) {
                    sourceOk = false;
                }
            }
            if (!sourceOk) p.status = Status.MISSING_ON_SOURCE;
            else if (p.presentFiles == p.files.size())
                p.status = verified.contains(p.module.id) ? Status.ALREADY_SAVED : Status.PRESENT;
            else if (p.presentFiles > 0) p.status = Status.PARTIAL;
            else p.status = Status.NEW;
            out.add(p);
        }
        return out;
    }

    // ---- copying ----

    /**
     * Copies the given plans (everything except {@link Status#ALREADY_SAVED} and {@link Status#MISSING_ON_SOURCE}).
     * The caller has already checked free space and that nothing else uses the library.
     */
    static Summary copy(Manifest m, List<SubjectPlan> plans, Source src, File packDir, Progress progress, Sink sink)
            throws IOException, InterruptedException {
        Summary summary = new Summary();
        int mismatches = 0;
        for (SubjectPlan plan : plans) {
            if (progress.cancelled()) {
                summary.cancelled = true;
                return summary;
            }
            if (plan.status == Status.ALREADY_SAVED) {
                summary.alreadySaved++;
                continue;
            }
            if (plan.status == Status.MISSING_ON_SOURCE) {
                summary.failed++;
                continue;
            }
            progress.subject(plan.module.id, plan.status);
            try {
                for (Entry e : plan.files) {
                    copyFile(src, packDir, e, plan.module.id, progress);
                    summary.bytes += e.bytes;
                }
                writeManifestFiles(m, packDir);
                sink.markImported(java.util.Collections.singleton(plan.module.id));
                summary.imported++;
            } catch (HashMismatchException e) {
                mismatches++;
                summary.failed++;
                androidLog(e);
                if (mismatches >= 2) throw new IOException("Two files did not match their SHA-256; the drive may be damaged. Import stopped.", e);
            } catch (InterruptedException e) {
                summary.cancelled = true;
                return summary;
            } catch (IOException e) {
                summary.failed++;
                androidLog(e);
            }
        }
        return summary;
    }

    /** One file: reuse a matching target, otherwise copy to .part, hash, sync, read back, rename. */
    private static void copyFile(Source src, File packDir, Entry e, String id, Progress progress)
            throws IOException, InterruptedException {
        File target = new File(packDir, e.path);
        checkContained(packDir, target);
        if (target.isFile() && target.length() == e.bytes && LibraryMover.hashFile(target).equals(e.sha256)) {
            progress.file(id, e.path, e.bytes, e.bytes);
            return;
        }
        if (!src.exists(e.path)) throw new IOException(e.path + " is missing from the drive");
        long sourceSize = src.size(e.path);
        if (sourceSize != e.bytes) throw new IOException(e.path + " on the drive is " + sourceSize + " bytes, expected " + e.bytes);
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Could not create " + parent.getName());
        File part = new File(parent, target.getName() + ".part");
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IOException("SHA-256 is unavailable", ex);
        }
        long done = 0;
        try (InputStream in = src.open(e.path); FileOutputStream out = new FileOutputStream(part)) {
            byte[] buf = new byte[CHUNK];
            for (int n; (n = in.read(buf)) > 0; ) {
                if (progress.cancelled()) throw new InterruptedException("cancelled");
                md.update(buf, 0, n);
                out.write(buf, 0, n);
                done += n;
                if (done > e.bytes) throw new IOException(e.path + " on the drive is longer than expected");
                progress.file(id, e.path, done, e.bytes);
            }
            if (done != e.bytes) throw new IOException(e.path + " on the drive ended after " + done + " of " + e.bytes + " bytes");
            out.getFD().sync();
        } catch (IOException | InterruptedException | RuntimeException ex) {
            if (!part.delete()) part.deleteOnExit();
            throw ex;
        }
        String digest = hex(md.digest());
        if (!digest.equals(e.sha256)) {
            if (!part.delete()) part.deleteOnExit();
            throw new HashMismatchException(e.path + " does not match its SHA-256");
        }
        // Read the finished file back: catches silent card corruption after the write.
        if (!LibraryMover.hashFile(part).equals(digest)) {
            if (!part.delete()) part.deleteOnExit();
            throw new HashMismatchException(e.path + " changed while being written");
        }
        try {
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.deleteIfExists(target.toPath());
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        LibraryMover.syncDirectory(parent);
    }

    /** Persists the verified manifest and signature into {@code packDir} so sharing and re-checks work offline. */
    private static void writeManifestFiles(Manifest m, File packDir) throws IOException {
        writeAtomic(packDir, "MANIFEST.tsv", m.bytes);
        writeAtomic(packDir, "MANIFEST.tsv.sig", m.signature.getBytes(StandardCharsets.US_ASCII));
    }

    private static void writeAtomic(File packDir, String name, byte[] content) throws IOException {
        if (!packDir.isDirectory() && !packDir.mkdirs()) throw new IOException("Could not create " + packDir.getName());
        File target = new File(packDir, name);
        checkContained(packDir, target);
        if (target.isFile() && target.length() == content.length
                && java.util.Arrays.equals(Files.readAllBytes(target.toPath()), content)) return;
        File part = new File(packDir, name + ".part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write(content);
            out.getFD().sync();
        } catch (IOException | RuntimeException ex) {
            if (!part.delete()) part.deleteOnExit();
            throw ex;
        }
        try {
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.deleteIfExists(target.toPath());
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        LibraryMover.syncDirectory(packDir);
    }

    /** Defence in depth: the final path must stay under the pack folder and have no symlinked parent. */
    private static void checkContained(File packDir, File target) throws IOException {
        Path root = packDir.getCanonicalFile().toPath();
        Path resolved = target.getCanonicalFile().toPath();
        if (!resolved.startsWith(root) || resolved.equals(root)) throw new IOException("Refusing to write outside the library: " + target);
        for (File p = target.getParentFile(); p != null && !p.equals(packDir); p = p.getParentFile()) {
            if (Files.isSymbolicLink(p.toPath())) throw new IOException("Refusing to write through a link: " + p);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void androidLog(Throwable t) {
        System.err.println("PackImport: " + t);
    }
}
