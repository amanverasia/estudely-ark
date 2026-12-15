package cc.esdy.ark;

import android.content.Context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The phone's view of the pack: which folders of the torrent a user can pick, with sizes taken from the
 * torrent itself. Desktop-only parts (reader programs, AI runners, Organic Maps files) are left out, and the
 * map module is only the desktop vector map, which the app shows with the pack's own viewer.
 */
public final class ModuleCatalog {
    /** The ID is either a whole subject folder (as in 2.4) or the exact path of an independent book. */
    public static final class Module {
        public final String id, folder;
        private final int title, description;
        public final boolean optional;
        public long bytes;
        public int files;

        Module(String folder, int title, int description, boolean optional) {
            this.id = folder; this.folder = folder; this.title = title; this.description = description; this.optional = optional;
        }

        private Module(String path, Module subject, long size) {
            id = path; folder = subject.folder; optional = subject.optional;
            title = description = 0; bytes = size; files = 1;
        }

        public boolean isBook() { return !id.equals(folder); }
        public boolean contains(String relPath) { return isBook() ? id.equals(relPath) : relPath.startsWith(folder + "/"); }
        // The library engine survives locale changes. Resolve the labels in the current UI context.
        public String title(Context context) {
            if (isBook()) return BookCatalog.title(id);
            return title == 0 ? titleFrom(folder) : context.getString(title);
        }
        public String description(Context context) { return description == 0 ? "" : context.getString(description); }
    }

    /** Folders never offered on a phone. */
    static final String[] EXCLUDE = {
        "Shared-Readers/", "AI/", "KEYS/", "Core/05-Maps/Android-Organic-Maps/",
    };
    /** Pack files every module needs: the signed file list. */
    public static final String[] ALWAYS = {"MANIFEST.tsv", "MANIFEST.tsv.sig"};

    private static final Map<String, int[]> KNOWN = new LinkedHashMap<>();
    static {
        // folder -> {title, description}; anything else found in the torrent gets a title from its folder name.
        KNOWN.put("Core/01-General-Knowledge", new int[]{R.string.general_title, R.string.general_detail});
        KNOWN.put("Core/02-Health-and-Sanitation", new int[]{R.string.health_title, R.string.health_detail});
        KNOWN.put("Core/03-Food-and-Growing", new int[]{R.string.food_title, R.string.food_detail});
        KNOWN.put("Core/04-Repair-and-Practical-Skills", new int[]{R.string.repair_title, R.string.repair_detail});
        KNOWN.put("Core/05-Maps/Desktop-Map", new int[]{R.string.india, R.string.map_detail});
        KNOWN.put("Core/06-Education-and-Books", new int[]{R.string.cover_education, R.string.education_detail});
        KNOWN.put("Core/07-Computing-and-Documentation", new int[]{R.string.short_computing, R.string.computing_detail});
        KNOWN.put("Extras/iFixit", new int[]{R.string.ifixit_title, R.string.ifixit_detail});
        KNOWN.put("Extras/Energypedia", new int[]{R.string.energy_title, R.string.energy_detail});
    }

    /** Whole subjects only: the subject picker and USB import use this list. */
    public final List<Module> modules;
    private final Map<String, Module> byId;

    private ModuleCatalog(List<Module> modules, Map<String, Module> byId) {
        this.modules = Collections.unmodifiableList(modules);
        this.byId = Collections.unmodifiableMap(byId);
    }

    /** Builds the catalogue from (path relative to the pack folder, size) pairs. */
    public static ModuleCatalog build(List<String> relPaths, List<Long> sizes) {
        Map<String, Module> byFolder = new LinkedHashMap<>();
        for (int i = 0; i < relPaths.size(); i++) {
            String p = relPaths.get(i);
            if (excluded(p)) continue;
            String folder = folderOf(p);
            if (folder == null) continue; // top-level files (README, launchers, manifest)
            Module m = byFolder.get(folder);
            if (m == null) {
                int[] k = KNOWN.get(folder);
                m = new Module(folder, k != null ? k[0] : 0, k != null ? k[1] : 0, folder.startsWith("Extras/"));
                byFolder.put(folder, m);
            }
            m.bytes += sizes.get(i);
            m.files++;
        }
        List<Module> out = new ArrayList<>(byFolder.values());
        out.sort((a, b) -> {
            int ka = order(a.folder), kb = order(b.folder);
            return ka != kb ? Integer.compare(ka, kb) : a.folder.compareTo(b.folder);
        });
        Map<String, Module> byId = new LinkedHashMap<>();
        for (Module m : out) byId.put(m.id, m);
        for (int i = 0; i < relPaths.size(); i++) {
            String path = relPaths.get(i);
            if (!isBookPath(path)) continue;
            Module subject = byFolder.get(folderOf(path));
            if (subject != null) byId.put(path, new Module(path, subject, sizes.get(i)));
        }
        return new ModuleCatalog(out, byId);
    }

    public Module find(String id) {
        return byId.get(id);
    }

    static boolean isBookPath(String path) {
        return (path.endsWith(".zim") || path.endsWith(".pdf")) && !excluded(path)
                && !path.startsWith("Core/05-Maps/") && folderOf(path) != null;
    }

    /** Keep catalogue order even though preferences store unordered sets. Never invent a file from an ID. */
    List<Module> selection(Set<String> ids) {
        List<Module> result = new ArrayList<>();
        for (Module m : byId.values()) if (ids.contains(m.id)) result.add(m);
        return result;
    }

    boolean coversBook(Set<String> ids, String path) {
        Module book = find(path);
        return book != null && book.isBook() && (ids.contains(book.id) || ids.contains(book.folder));
    }

    /** The same readable file list for whole subjects and individual books. Never scan for extra files. */
    List<Module> booksIn(Set<String> ids) {
        List<Module> books = new ArrayList<>();
        for (Module m : byId.values()) {
            if (m.isBook() && (ids.contains(m.id) || ids.contains(m.folder))) books.add(m);
        }
        return books;
    }

    static boolean excluded(String rel) {
        for (String e : EXCLUDE) if (rel.startsWith(e)) return true;
        return false;
    }

    /** "Core/05-Maps/Desktop-Map/x" -> "Core/05-Maps/Desktop-Map"; "Core/03-Food/x.zim" -> "Core/03-Food"; top-level -> null. */
    static String folderOf(String rel) {
        int first = rel.indexOf('/');
        if (first < 0) return null;
        int end = rel.indexOf('/', first + 1);
        if (rel.startsWith("Core/05-Maps/")) end = rel.indexOf('/', end + 1);
        return end < 0 ? null : rel.substring(0, end);
    }

    private static int order(String folder) {
        int i = 0;
        for (String k : KNOWN.keySet()) { if (k.equals(folder)) return i; i++; }
        return folder.startsWith("Core/") ? 50 : 100;
    }

    static String titleFrom(String folder) {
        String last = folder.substring(folder.lastIndexOf('/') + 1).replaceFirst("^\\d+-", "");
        return last.replace('-', ' ');
    }
}
