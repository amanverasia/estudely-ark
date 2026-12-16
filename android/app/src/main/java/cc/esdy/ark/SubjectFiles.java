package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Only the catalogued files of phone subjects and their unfinished copies belong in Manage storage. */
final class SubjectFiles {
    private static final String[] STAGES = {".part", PackImport.IMPORT_PART};

    private SubjectFiles() {}

    /** Resolve only a catalogue path, checking each component in case storage has changed since verification. */
    static File readable(File pack, String path, Long expectedBytes) {
        if (expectedBytes == null || Files.isSymbolicLink(pack.toPath())) return null;
        File file = pack;
        for (String part : path.split("/")) {
            file = new File(file, part);
            if (Files.isSymbolicLink(file.toPath())) return null;
        }
        return file.isFile() && file.canRead() && file.length() == expectedBytes ? file : null;
    }

    /** A missing or wrong file is a repair candidate. A failed storage read must abort the check. */
    static File forCheck(File pack, String path, long expectedBytes) throws IOException {
        File file = pack;
        try {
            if (Files.isSymbolicLink(pack.toPath())) return null;
            BasicFileAttributes attrs = null;
            for (String part : path.split("/")) {
                file = new File(file, part);
                attrs = Files.readAttributes(file.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isSymbolicLink()) return null;
            }
            return attrs != null && attrs.isRegularFile() && attrs.size() == expectedBytes ? file : null;
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    static Map<String, Long> leftovers(File pack, ModuleCatalog catalog, List<String> paths, Set<String> selected) {
        Map<String, Long> sizes = new HashMap<>();
        for (String path : paths) {
            if (path == null) continue; // torrent padding
            String id = ModuleCatalog.folderOf(path);
            if (id == null || selected.contains(id) || selected.contains(path) || catalog.find(id) == null) continue;
            File file = regular(pack, path);
            if (file != null) sizes.merge(id, file.length(), Long::sum);
        }
        return sizes;
    }

    /** Only consider sibling stages of known phone files. Phone-to-phone copies have their own store. */
    static long stages(File pack, ModuleCatalog catalog, List<String> paths, boolean discard) throws IOException {
        long total = 0;
        for (String path : paths) {
            if (path == null) continue;
            String folder = ModuleCatalog.folderOf(path);
            if (folder == null ? !java.util.Arrays.asList(ModuleCatalog.ALWAYS).contains(path)
                    : catalog.find(folder) == null) continue;
            for (String suffix : STAGES) {
                File file = regular(pack, path + suffix);
                if (file == null) continue;
                total += file.length();
                if (discard) Files.deleteIfExists(file.toPath());
            }
        }
        return total;
    }

    /** Best effort: cleanup failure should not invalidate a good book. Manage storage can retry. */
    static void removeVerifiedStage(File pack, String path) {
        for (String suffix : STAGES) {
            File file = regular(pack, path + suffix);
            if (file != null) file.delete();
        }
    }

    private static File regular(File pack, String path) {
        File file = new File(pack, path);
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return null;
        for (File parent = file.getParentFile(); parent != null; parent = parent.getParentFile()) {
            if (Files.isSymbolicLink(parent.toPath())) return null;
            if (parent.equals(pack)) return file;
        }
        return null;
    }

    static void remove(File pack, List<String> paths, ModuleCatalog.Module module, Set<String> keep) throws IOException {
        for (String path : paths) {
            if (path == null || !module.contains(path) || keep.contains(path)) continue;
            File target = regular(pack, path);
            if (target != null) Files.deleteIfExists(target.toPath());
            for (String suffix : STAGES) {
                File file = regular(pack, path + suffix);
                if (file != null) Files.deleteIfExists(file.toPath());
            }
        }
    }
}
