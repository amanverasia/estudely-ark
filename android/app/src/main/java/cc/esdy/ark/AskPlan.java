package cc.esdy.ark;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bound work per question, including when a whole subject adds hundreds of PDFs. */
final class AskPlan {
    static final int MAX_ARCHIVES = 32, MAX_PDFS = 12, MAX_PAGES = 72;
    final List<String> books = new ArrayList<>();
    final int pagesPerPdf;

    AskPlan(Map<String, String> titles, String focus, AskEvidence evidence) {
        Map<String, Integer> scores = new HashMap<>();
        List<String> archives = new ArrayList<>(), pdfs = new ArrayList<>();
        for (Map.Entry<String, String> book : titles.entrySet()) {
            String path = book.getKey();
            if (focus != null && !focus.equals(path)) continue;
            scores.put(path, evidence.titleScore(book.getValue()));
            if (path.endsWith(".zim")) archives.add(path);
            if (path.endsWith(".pdf")) pdfs.add(path);
        }
        Comparator<String> priority = Comparator.comparingInt((String path) -> scores.get(path)).reversed();
        archives.sort(priority);
        pdfs.sort(priority);
        int count = Math.min(MAX_PDFS, pdfs.size());
        pagesPerPdf = count == 0 ? 0 : MAX_PAGES / count;
        // Start with title matches; spread the spare PDF slots over the catalogue instead of only chapter 1–12.
        int matched = 0;
        while (matched < count && scores.get(pdfs.get(matched)) > 0) matched++;
        for (int i = 0; i < MAX_ARCHIVES; i++) {
            if (i < archives.size()) books.add(archives.get(i));
            if (i < count) {
                int index = i < matched ? i : matched + sample(i - matched, pdfs.size() - matched, count - matched);
                books.add(pdfs.get(index));
            }
        }
        books.sort(priority); // Stable: archives and PDFs alternate within each priority.
    }

    private static int sample(int i, int total, int slots) {
        return (int) ((long) i * (total - 1) / Math.max(1, slots - 1));
    }

    static List<Integer> pages(int count, int limit, List<Integer> chapters) {
        if (count <= 0 || limit <= 0) return Collections.emptyList();
        Set<Integer> pages = new LinkedHashSet<>();
        if (count > limit) {
            for (int page : chapters) {
                if (page < 0 || page >= count) continue;
                pages.add(page);
                if (pages.size() >= limit) break;
                if (page + 1 < count) pages.add(page + 1);
                if (pages.size() >= limit) break;
            }
            // Sample throughout a long book, including its last page, even if it has no outline.
            for (int i = 0; i < limit && pages.size() < limit; i++) pages.add(sample(i, count, limit));
        } else {
            for (int i = 0; i < count; i++) pages.add(i);
        }
        return new ArrayList<>(pages);
    }
}
