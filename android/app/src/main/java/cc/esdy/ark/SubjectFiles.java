package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Only the catalogued files of phone subjects and their unfinished copies belong in Manage storage. */
final class SubjectFiles {
    private static final String[] SUFFIXES = {"", ".part"};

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

    static Map<String, Long> leftovers(File pack, ModuleCatalog catalog, List<String> paths, Set<String> selected) {
        Map<String, Long> sizes = new HashMap<>();
        for (String path : paths) {
            if (path == null) continue; // torrent padding
            String id = ModuleCatalog.folderOf(path);
            if (id == null || selected.contains(id) || selected.contains(path) || catalog.find(id) == null) continue;
            for (String suffix : SUFFIXES) {
                File file = new File(pack, path + suffix);
                if (file.isFile()) sizes.merge(id, file.length(), Long::sum);
            }
        }
        return sizes;
    }

    static void remove(File pack, List<String> paths, ModuleCatalog.Module module, Set<String> keep) throws IOException {
        for (String path : paths) {
            if (path == null || !module.contains(path) || keep.contains(path)) continue;
            for (String suffix : SUFFIXES) {
                File file = new File(pack, path + suffix);
                if (file.exists() && !file.delete()) throw new IOException("Could not remove " + file.getName());
            }
        }
    }
}
