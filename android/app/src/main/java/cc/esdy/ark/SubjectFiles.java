package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Only the catalogued files of phone subjects and their unfinished copies belong in Manage storage. */
final class SubjectFiles {
    private static final String[] SUFFIXES = {"", ".part"};

    private SubjectFiles() {}

    static Map<String, Long> leftovers(File pack, ModuleCatalog catalog, List<String> paths, Set<String> selected) {
        Map<String, Long> sizes = new HashMap<>();
        for (String path : paths) {
            if (path == null) continue; // torrent padding
            String id = ModuleCatalog.folderOf(path);
            if (id == null || selected.contains(id) || catalog.find(id) == null) continue;
            for (String suffix : SUFFIXES) {
                File file = new File(pack, path + suffix);
                if (file.isFile()) sizes.merge(id, file.length(), Long::sum);
            }
        }
        return sizes;
    }

    static void remove(File pack, List<String> paths, ModuleCatalog.Module module) throws IOException {
        for (String path : paths) {
            if (path == null || !module.contains(path)) continue;
            for (String suffix : SUFFIXES) {
                File file = new File(pack, path + suffix);
                if (file.exists() && !file.delete()) throw new IOException("Could not remove " + file.getName());
            }
        }
    }
}
