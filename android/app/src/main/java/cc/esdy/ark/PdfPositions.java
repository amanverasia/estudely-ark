package cc.esdy.ark;

import java.util.LinkedHashMap;
import java.util.Map;

/** Most recently read PDFs first. Keep the pack name (edition), but not the phone or SD-card root. */
final class PdfPositions {
    static final int MAX = 512;
    static final String RECENT = "recent";

    private PdfPositions() {}

    static String key(String path, String packName) {
        int start = path.indexOf("/" + packName + "/");
        return start < 0 ? path : path.substring(start + 1);
    }

    /** 2.4 keyed the last page by a sanitized entry name, without the archive. Claim it once. */
    static void migrateAttachment(Map<String, Integer> pages, String key, String entry) {
        String legacy = key.substring(0, key.lastIndexOf('/') + 1) + entry.replaceAll("[^A-Za-z0-9._-]", "_");
        Integer page = pages.remove(legacy);
        if (page != null) pages.putIfAbsent(key, page);
    }

    static Map<String, Integer> read(Map<String, ?> saved, String packName) {
        Map<String, Integer> pages = new LinkedHashMap<>();
        Object recent = saved.get(RECENT);
        if (recent instanceof String) {
            for (String row : ((String) recent).split("\n")) {
                int tab = row.indexOf('\t');
                if (tab <= 0 || tab == row.length() - 1) continue;
                try {
                    int page = Integer.parseInt(row.substring(0, tab));
                    if (page > 0) pages.put(row.substring(tab + 1), page);
                } catch (NumberFormatException ignored) { }
            }
        }
        // Older versions stored an integer under each absolute path. This works even after a move.
        for (Map.Entry<String, ?> entry : saved.entrySet()) {
            if (entry.getValue() instanceof Integer && (int) entry.getValue() > 0)
                pages.putIfAbsent(key(entry.getKey(), packName), (int) entry.getValue());
        }
        return pages;
    }

    /** Page zero needs no bookmark. Pack paths are TSV fields; cached PDFs have sanitised filenames. */
    static String remember(Map<String, Integer> pages, String key, int page) {
        StringBuilder out = new StringBuilder();
        if (page > 0) out.append(page).append('\t').append(key).append('\n');
        int count = page > 0 ? 1 : 0;
        for (Map.Entry<String, Integer> entry : pages.entrySet()) {
            if (count >= MAX) break;
            if (entry.getKey().equals(key)) continue;
            out.append(entry.getValue()).append('\t').append(entry.getKey()).append('\n');
            count++;
        }
        return out.toString();
    }
}
