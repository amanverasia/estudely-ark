package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Staging on the same volume as the library, separate from the web seed's {@code <path>.part}.
 * A file's name binds it to a signed row, never a sender, URL or session. Its length is the only
 * checkpoint: after a process death even a full-length stage must still pass both hash checks.
 */
final class PhonePartials {
    private static final Pattern OWNED = Pattern.compile("[0-9a-f]{64}\\.part");
    private final File pack, dir;

    PhonePartials(File pack) {
        this.pack = pack;
        dir = new File(pack, ".ark-phone-parts");
    }

    private static String name(PackImport.Entry e) {
        String row = e.path + "\t" + e.bytes + "\t" + e.sha256;
        return PackImport.hex(PackImport.sha256().digest(row.getBytes(StandardCharsets.UTF_8))) + ".part";
    }

    private boolean linked() {
        return Files.isSymbolicLink(pack.toPath()) || Files.isSymbolicLink(dir.toPath());
    }

    long available(PackImport.Entry e) {
        if (linked() || !dir.isDirectory()) return 0;
        File file = new File(dir, name(e));
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return 0;
        long size = file.length();
        return size <= e.bytes ? size : 0;
    }

    File prepare(PackImport.Entry e) throws IOException {
        if (linked()) throw new IOException("Invalid staging folder");
        if (!dir.isDirectory() && !dir.mkdir()) throw new IOException("Cannot create staging folder");
        return new File(dir, name(e));
    }

    void discard(PackImport.Entry e) throws IOException {
        if (linked()) throw new IOException("Invalid staging folder");
        File file = new File(dir, name(e));
        if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) Files.delete(file.toPath());
    }

    long bytes() {
        if (linked()) return 0;
        File[] files = dir.listFiles();
        long bytes = 0;
        if (files != null) for (File f : files) if (ours(f)) bytes += f.length();
        return bytes;
    }

    private static boolean ours(File f) {
        return OWNED.matcher(f.getName()).matches() && Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    /** The verified manifest is always complete, even when the sender shares only one book. */
    void prune(PackImport.Manifest manifest, List<PackImport.SubjectPlan> plans) throws IOException {
        if (linked()) throw new IOException("Invalid staging folder");
        if (!dir.exists()) return;
        Map<String, Long> keep = new HashMap<>();
        for (PackImport.Entry e : manifest.entries.values()) keep.put(name(e), e.bytes);
        for (PackImport.SubjectPlan p : plans) {
            if (p.status == PackImport.Status.ALREADY_SAVED)
                for (PackImport.Entry e : p.files) keep.remove(name(e));
        }
        clean(keep);
    }

    void clear() throws IOException {
        if (linked()) throw new IOException("Invalid staging folder");
        if (dir.exists()) clean(java.util.Collections.emptyMap());
    }

    private void clean(Map<String, Long> keep) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) throw new IOException("Cannot read staging folder");
        boolean changed = false;
        for (File file : files) {
            if (!ours(file)) continue;
            long bytes = file.length();
            if (bytes == 0 || bytes > keep.getOrDefault(file.getName(), 0L)) {
                Files.delete(file.toPath());
                changed = true;
            }
        }
        if (changed) LibraryMover.syncDirectory(dir);
    }
}
