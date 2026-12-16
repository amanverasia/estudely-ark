package cc.esdy.ark;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Recovery for libraries predating the limits. The ZIP is just a container: every entry
 * is an independently checked v1 backup. Ark never needs to read or extract an archive. */
final class PortableParts {
    private final ZipOutputStream zip;
    private PortableData part = new PortableData();
    private long bytes;
    private int number, highlights, members;

    private PortableParts(ZipOutputStream zip) { this.zip = zip; }

    static void write(PortableData data, OutputStream destination) throws IOException {
        data.validate();
        try (ZipOutputStream zip = new ZipOutputStream(destination)) {
            new PortableParts(zip).split(data);
        }
    }

    private void split(PortableData data) throws IOException {
        // The bounded non-bookmark sections fit together. Keep them in the first file only.
        part.history.addAll(data.history);
        part.pages.putAll(data.pages);
        part.settings.putAll(data.settings);
        part.study.putAll(data.study);
        bytes = PortableFile.checkSize(part);
        for (Map.Entry<String, String> mark : data.marks.entrySet()) {
            String id = mark.getKey(), note = data.notes.get(id);
            Set<String> hits = data.highlights.get(id);
            int count = hits == null ? 0 : hits.size();
            long cost = BookmarkBudget.row(id, mark.getValue());
            if (note != null) cost += BookmarkBudget.row(id, note);
            if (hits != null) cost += 8L + id.length() + BookmarkBudget.entries(hits);
            if (part.marks.size() >= PortableFile.MARKS || highlights + count > PortableFile.MEMBERS
                    || bytes + cost > PortableFile.MAX_BYTES) flush();
            part.marks.put(id, mark.getValue());
            if (note != null) part.notes.put(id, note);
            if (hits != null) part.highlights.put(id, hits);
            highlights += count;
            bytes += cost;
        }
        for (Map.Entry<String, Set<String>> list : data.lists.entrySet()) {
            String name = list.getKey();
            long header = BookmarkBudget.list(name);
            if (list.getValue().isEmpty()) addMember(name, header, null, null);
            for (String id : list.getValue()) addMember(name, header, id, data.marks.get(id));
        }
        flush();
    }

    private void addMember(String name, long header, String id, String value) throws IOException {
        // A list can itself exceed one file. Repeat just the referenced place as needed,
        // so restoring a later part never creates dangling references or overwrites a note.
        long reference = id == null ? 0 : 4L + id.length();
        boolean newList = !part.lists.containsKey(name);
        boolean newMark = id != null && !part.marks.containsKey(id);
        long cost = reference + (newList ? header : 0) + (newMark ? BookmarkBudget.row(id, value) : 0);
        if ((newList && part.lists.size() >= PortableFile.LISTS)
                || (newMark && part.marks.size() >= PortableFile.MARKS)
                || (id != null && members >= PortableFile.MEMBERS) || bytes + cost > PortableFile.MAX_BYTES) {
            flush();
            cost = header + reference + (id == null ? 0 : BookmarkBudget.row(id, value));
        }
        Set<String> list = part.lists.computeIfAbsent(name, key -> new LinkedHashSet<>());
        if (id != null) {
            part.marks.putIfAbsent(id, value);
            list.add(id);
            members++;
        }
        bytes += cost;
    }

    private void flush() throws IOException {
        zip.putNextEntry(new ZipEntry("Estudely-Ark-" + ++number + ".arkbackup"));
        BufferedOutputStream entry = new BufferedOutputStream(zip);
        PortableFile.write(part, entry);
        entry.flush();
        zip.closeEntry();
        part = new PortableData();
        bytes = PortableFile.checkSize(part);
        highlights = members = 0;
    }
}
