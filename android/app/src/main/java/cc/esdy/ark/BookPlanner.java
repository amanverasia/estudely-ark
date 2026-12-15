package cc.esdy.ark;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A preview of edits to the catalogue cart. No disk access, download or readiness changes. */
final class BookPlanner {
    private static final String DOCS = "Core/07-Computing-and-Documentation/devdocs_en_";
    private static final String GIT = DOCS + "git_2026-10.zim";
    private static final String SCHOOL = "Core/06-Education-and-Books/";
    private static final String NURSING = "Core/02-Health-and-Sanitation/OpenStax/";

    // Pin the v1 titles, not search results: a different edition must not silently replace a pick.
    enum Kit {
        PYTHON(DOCS + "python_2026-10.zim", GIT, DOCS + "sqlite_2026-10.zim"),
        WEB(DOCS + "html_2026-10.zim", DOCS + "css_2026-10.zim", DOCS + "javascript_2026-10.zim", GIT),
        SCIENCE(SCHOOL + "wikipedia_en_mathematics_mini_2026-06.zim",
                SCHOOL + "wikipedia_en_physics_mini_2026-10.zim",
                SCHOOL + "wikipedia_en_chemistry_mini_2026-10.zim", SCHOOL + "phet_en_all_2026-08.zim"),
        NURSES(NURSING + "Fundamentals-of-Nursing.pdf", NURSING + "Clinical-Nursing-Skills.pdf",
                NURSING + "Nutrition-for-Nurses.pdf"),
        FOOD("Core/02-Health-and-Sanitation/zimgit-water_en_2024-08.zim",
                "Core/03-Food-and-Growing/zimgit-food-preparation_en_2025-04.zim",
                "Core/03-Food-and-Growing/gardenology.org_en_all_2026-09.zim"),
        REPAIR("Core/04-Repair-and-Practical-Skills/restarters_en_all_maxi_2026-10.zim",
                "Core/04-Repair-and-Practical-Skills/appropedia_en_all_maxi_2026-02.zim",
                "Extras/iFixit/ifixit_en_all_2025-12.zim"),
        GEOGRAPHY("Core/05-Maps/Desktop-Map", "Core/01-General-Knowledge/theworldfactbook_en_all_2026-02.zim");

        final List<String> ids;
        Kit(String... ids) { this.ids = Collections.unmodifiableList(Arrays.asList(ids)); }
    }

    enum Status { ADD, KEPT, SAVED, QUEUED, EXCLUDED, TOO_LARGE, MISSING }

    static final class Plan {
        final Map<String, Status> preview = new LinkedHashMap<>();
        final Set<String> cart = new LinkedHashSet<>();
        long totalBytes, savedBytes, queuedBytes, neededBytes;
        int additions, tooLarge, missing;
    }

    private final BookCatalog books;
    private final Set<String> saved, queued;
    private final Set<String> manual = new LinkedHashSet<>();
    final long manualBytes, metadataBytes;
    final boolean unknownSelection;

    BookPlanner(BookCatalog books, Map<String, Long> index, Set<String> saved, Set<String> queued,
                Set<String> selected) {
        this.books = books;
        this.saved = new HashSet<>(saved);
        this.queued = new HashSet<>(queued);
        long metadata = 0;
        for (String path : ModuleCatalog.ALWAYS) metadata += index.getOrDefault(path, 0L);
        metadataBytes = metadata;

        // Preserve the order of existing picks, expanding any whole subject ids in place.
        boolean unknown = false;
        long bytes = 0;
        for (String id : selected) {
            BookCatalog.Item exact = books.find(id);
            List<BookCatalog.Item> picks = exact != null ? Collections.singletonList(exact)
                    : id == null || id.isEmpty() ? Collections.emptyList() : books.search("", id);
            if (picks.isEmpty()) unknown = true;
            for (BookCatalog.Item item : picks) {
                if (covers(saved, item) || covers(queued, item)) continue;
                if (manual.add(item.id)) bytes += item.bytes;
            }
        }
        manualBytes = bytes;
        unknownSelection = unknown;
    }

    private static boolean covers(Set<String> ids, BookCatalog.Item item) {
        return ids.contains(item.id) || ids.contains(item.subject);
    }

    /** Decimal MB to exact bytes. Blank is unlimited; an invalid limit must not become unlimited. */
    static long limitBytes(String input) {
        String value = input.trim();
        if (value.isEmpty()) return Long.MAX_VALUE;
        if (!value.matches("\\p{Nd}{0,13}(?:\\.\\p{Nd}{0,6})?")) return -1;
        try {
            return new BigDecimal(value).movePointRight(6).longValueExact();
        } catch (NumberFormatException | ArithmeticException invalid) {
            return -1;
        }
    }

    /** Try whole books in the displayed order. A miss does not prevent a later, smaller book fitting. */
    Plan plan(Iterable<Kit> kits, Set<String> excluded, long limit) {
        Plan p = new Plan();
        p.cart.addAll(manual);
        p.totalBytes = manualBytes;
        // Reserve the signed list once, even if it may already be present. Only the engine checks disk.
        p.neededBytes = manualBytes + metadataBytes;
        for (Kit kit : kits) for (String id : kit.ids) {
            if (p.preview.containsKey(id)) continue;
            BookCatalog.Item item = books.find(id);
            Status status;
            if (item == null) {
                status = Status.MISSING;
                p.missing++;
            } else if (manual.contains(id)) {
                status = Status.KEPT;
            } else if (excluded.contains(id)) {
                status = Status.EXCLUDED;
            } else {
                p.totalBytes += item.bytes;
                if (covers(saved, item)) {
                    status = Status.SAVED;
                    p.savedBytes += item.bytes;
                } else if (covers(queued, item)) {
                    status = Status.QUEUED;
                    p.queuedBytes += item.bytes;
                } else if (item.bytes <= limit - p.neededBytes) {
                    status = Status.ADD;
                    p.cart.add(id);
                    p.neededBytes += item.bytes;
                    p.additions++;
                } else {
                    status = Status.TOO_LARGE;
                    p.tooLarge++;
                }
            }
            p.preview.put(id, status);
        }
        if (p.cart.isEmpty()) p.neededBytes = 0;
        return p;
    }
}
