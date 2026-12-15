package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** An offer is a subset of verified library items, never a directory listing or a reading profile. */
final class NearbyOffer {
    private NearbyOffer() {}

    static List<ModuleCatalog.Module> choices(ModuleCatalog catalog, Set<String> saved) {
        List<ModuleCatalog.Module> rows = new ArrayList<>();
        List<ModuleCatalog.Module> books = catalog.booksIn(saved);
        for (ModuleCatalog.Module subject : catalog.modules) {
            if (saved.contains(subject.id)) rows.add(subject);
            for (ModuleCatalog.Module book : books) if (book.folder.equals(subject.id)) rows.add(book);
        }
        return rows;
    }

    /** A subject includes its children. Selecting a specific book instead narrows the offer. */
    static void toggle(Set<String> picks, ModuleCatalog.Module item) {
        if (picks.remove(item.id)) return;
        if (item.isBook()) picks.remove(item.folder);
        else picks.removeIf(item::contains);
        picks.add(item.id);
    }

    /** Recheck the allowlist in the service, after permission prompts and any changes to the library. */
    static Map<String, File> files(ModuleCatalog catalog, Set<String> saved, Set<String> picks,
                                   File pack, Map<String, Long> index) throws IOException {
        Set<String> allowed = new HashSet<>();
        for (ModuleCatalog.Module item : choices(catalog, saved)) allowed.add(item.id);
        if (!allowed.containsAll(picks)) throw new IOException("An offered item is no longer verified");
        Map<String, File> files = new LinkedHashMap<>();
        for (Map.Entry<String, Long> entry : index.entrySet()) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            String path = entry.getKey();
            String folder = ModuleCatalog.folderOf(path);
            if (folder == null || (!picks.contains(path) && !picks.contains(folder))) continue;
            File file = SubjectFiles.readable(pack, path, entry.getValue());
            if (file == null) throw new IOException("An offered file is unavailable");
            files.put(path, file);
        }
        return files;
    }

    /** A valid signature alone doesn't mean that two releases use the same bytes at the same paths. */
    static boolean sameEdition(PackImport.Manifest remote, byte[] target) {
        return Arrays.equals(remote.bytes, target);
    }

    /** Only compare the offered entries. The signed manifest lists every file in the *public* pack. */
    static List<PackImport.Entry> differences(PackImport.Manifest remote, PackImport.Manifest target,
                                             PackImport.Source source) throws IOException {
        List<PackImport.Entry> changed = new ArrayList<>();
        for (PackImport.Entry file : remote.entries.values()) {
            if (!ModuleCatalog.isBookPath(file.path) && !file.path.endsWith("/india.pmtiles")) continue;
            PackImport.Entry local = target.entries.get(file.path);
            if (local != null && local.sha256.equals(file.sha256)) continue;
            if (source.exists(file.path) && source.size(file.path) == file.bytes) changed.add(file);
        }
        return changed;
    }
}
