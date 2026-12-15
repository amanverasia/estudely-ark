package cc.esdy.ark;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Signed file comparison. Only the target defines output paths; the other edition is read-only. */
final class EditionPlan {
    // Pins cover the exact two torrent files, including signature armour. A new target is an app release.
    static final Pin CURRENT = new Pin(SshSig.releaseKey(),
            "b7ad6a2136ffd6c93c5be2844e5e601d81f117476b1ab3fa0cb40b5b10f3a5fb",
            "d7b9532222cad6d61c67cef41cedf62d8e5a73f0d6216c530bd8986486dd3bbe");
    private static final String LIST = "MANIFEST.tsv", SIGNATURE = LIST + ".sig";

    static final class Pin {
        private final byte[] key;
        final String manifest, signature;

        Pin(byte[] key, String manifest, String signature) {
            this.key = key.clone();
            this.manifest = manifest;
            this.signature = signature;
        }

        PackImport.Manifest target(PackImport.Opener bundled, Map<String, Long> torrent) throws Exception {
            PackImport.Manifest m = PackImport.readAndVerify(bundled, key);
            byte[] sig = signatureBytes(m);
            if (!manifest.equals(hash(m.bytes)) || !signature.equals(hash(sig))
                    || torrent.getOrDefault(LIST, -1L) != m.bytes.length
                    || torrent.getOrDefault(SIGNATURE, -1L) != sig.length
                    || m.entries.containsKey(LIST) || m.entries.containsKey(SIGNATURE))
                throw new SecurityException("Wrong edition metadata");
            PackImport.checkCompatible(m, torrent);
            return m;
        }

        EditionPlan compare(PackImport.Source source, PackImport.Opener bundled, Map<String, Long> torrent,
                            BooleanSupplier cancelled) throws Exception {
            PackImport.Manifest next = target(bundled, torrent);
            PackImport.Manifest old = PackImport.readAndVerify(source, key);
            return new EditionPlan(this, old, next, source, cancelled);
        }
    }

    enum Kind { SAME, RENAMED, MISSING, REPLACED, RETIRED }

    static final class Change {
        final Kind kind;
        // RETIRED counts the old row. Every other change counts precisely one target row.
        final PackImport.Entry entry;
        final String copyFrom;

        Change(Kind kind, PackImport.Entry entry, String copyFrom) {
            this.kind = kind;
            this.entry = entry;
            this.copyFrom = copyFrom;
        }
    }

    final String sourceId;
    final Pin pin;
    final List<Change> changes;
    private final Map<Kind, Long> totals = new EnumMap<>(Kind.class);
    private final Map<String, Change> byPath = new LinkedHashMap<>();
    private final Map<String, String> aliases = new LinkedHashMap<>();
    private final PackImport.Manifest target;

    private EditionPlan(Pin pin, PackImport.Manifest old, PackImport.Manifest next, PackImport.Source source,
                        BooleanSupplier cancelled) throws InterruptedException {
        this.pin = pin;
        sourceId = hash(old.bytes);
        target = next;
        List<Change> rows = new ArrayList<>();
        Map<String, String> destinations = new HashMap<>(), available = new HashMap<>();
        Set<String> ambiguous = new HashSet<>(), same = new HashSet<>();
        for (PackImport.Entry e : next.entries.values()) {
            if (destinations.put(identity(e), e.path) != null) ambiguous.add(identity(e));
        }
        for (PackImport.Entry e : old.entries.values()) {
            if (cancelled.getAsBoolean()) throw new InterruptedException();
            String key = identity(e);
            String destination = destinations.get(key);
            if (destination == null) {
                if (!next.entries.containsKey(e.path)) rows.add(new Change(Kind.RETIRED, e, null));
                continue;
            }
            // A path reused for different content, or several possible new paths, is not a safe reader hint.
            if (!next.entries.containsKey(e.path) && !ambiguous.contains(key)
                    && ((e.path.endsWith(".zim") && destination.endsWith(".zim"))
                    || (e.path.endsWith(".pdf") && destination.endsWith(".pdf"))))
                aliases.put(e.path, destination);
            if (present(source, e)) {
                available.putIfAbsent(key, e.path);
                PackImport.Entry exact = next.entries.get(e.path);
                if (exact != null && key.equals(identity(exact))) same.add(e.path);
            }
        }
        for (PackImport.Entry e : next.entries.values()) {
            String from = same.contains(e.path) ? e.path : available.get(identity(e));
            PackImport.Entry previous = old.entries.get(e.path);
            Kind kind = from != null ? (from.equals(e.path) ? Kind.SAME : Kind.RENAMED)
                    : previous != null && !identity(previous).equals(identity(e)) ? Kind.REPLACED : Kind.MISSING;
            Change change = new Change(kind, e, from);
            rows.add(change);
            byPath.put(e.path, change);
        }
        for (Change c : rows) totals.put(c.kind, Math.addExact(bytes(c.kind), c.entry.bytes));
        changes = Collections.unmodifiableList(rows);
    }

    // Length is only a preview filter. The stager bounds the read and hashes every byte, even for SAME.
    private static boolean present(PackImport.Source source, PackImport.Entry e) {
        try {
            if (!source.exists(e.path)) return false;
            long size = source.size(e.path);
            return size == -1 || size == e.bytes;
        } catch (IOException unavailable) {
            return false;
        }
    }

    private static String identity(PackImport.Entry e) { return e.bytes + ":" + e.sha256; }

    long bytes(Kind kind) { return totals.getOrDefault(kind, 0L); }

    Change change(String targetPath) { return byPath.get(targetPath); }

    /** The drive can change between the picker and confirmation. The bundled target is held in memory. */
    void recheck(PackImport.Source source) throws Exception {
        if (!sourceId.equals(hash(PackImport.readAndVerify(source, pin.key).bytes)))
            throw new SecurityException("Source edition changed");
    }

    /** Only complete catalogue units can become ready. A map needs all of its viewer and search files. */
    boolean available(ModuleCatalog.Module module) {
        if (module == null || (!module.isBook() && !module.id.equals("Core/05-Maps/Desktop-Map"))) return false;
        List<PackImport.Entry> files = target.filesFor(module);
        if (files.isEmpty() || files.size() != module.files) return false;
        for (PackImport.Entry e : files) if (byPath.get(e.path).copyFrom == null) return false;
        return true;
    }

    Set<String> paths(ModuleCatalog catalog, Set<String> ids) throws IOException {
        if (ids.isEmpty()) throw new IOException("No items selected");
        Set<String> paths = new LinkedHashSet<>();
        for (String id : ids) {
            ModuleCatalog.Module module = catalog.find(id);
            if (!available(module)) throw new IOException("Unavailable item");
            for (PackImport.Entry e : target.filesFor(module)) paths.add(e.path);
        }
        return Collections.unmodifiableSet(paths);
    }

    /** Durable hints contain only signed pack metadata. Never copy a page, note or article from the drive. */
    Set<String> readerHints(Set<String> selectedPaths) {
        Set<String> hints = new LinkedHashSet<>();
        for (Map.Entry<String, String> alias : aliases.entrySet()) {
            String to = alias.getValue();
            if (selectedPaths.contains(to)) {
                PackImport.Entry e = target.entries.get(to);
                hints.add(sourceId + "\t" + pin.manifest + "\t" + alias.getKey() + "\t" + to
                        + "\t" + e.bytes + "\t" + e.sha256);
            }
        }
        return hints;
    }

    /** Two metadata files are always taken from the pinned target, never from the USB copy. */
    List<PackImport.Entry> outputs(Set<String> paths) throws IOException {
        if (paths.isEmpty()) throw new IOException("No files selected");
        List<PackImport.Entry> result = new ArrayList<>();
        result.add(new PackImport.Entry(LIST, target.bytes.length, pin.manifest));
        result.add(new PackImport.Entry(SIGNATURE, signatureBytes(target).length, pin.signature));
        for (String path : paths) {
            Change c = byPath.get(path);
            if (c == null || c.copyFrom == null) throw new IOException("No signed match");
            result.add(c.entry);
        }
        return result;
    }

    InputStream open(PackImport.Opener source, String output) throws IOException {
        if (LIST.equals(output)) return new ByteArrayInputStream(target.bytes);
        if (SIGNATURE.equals(output)) return new ByteArrayInputStream(signatureBytes(target));
        return source.open(byPath.get(output).copyFrom);
    }

    private static byte[] signatureBytes(PackImport.Manifest m) {
        return m.signature.getBytes(StandardCharsets.US_ASCII);
    }

    static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    static String hash(byte[] bytes) { return PackImport.hex(digest().digest(bytes)); }
}
