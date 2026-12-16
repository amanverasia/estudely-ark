package cc.esdy.ark;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Editable picks only. Changing the visible search results never changes this selection. */
final class BookCatalogUiCart {
    enum Status { AVAILABLE, SELECTED, QUEUED, SAVED, UNAVAILABLE }

    private final BookCatalog books;
    private final Map<String, BookCatalog.Item> picks = new LinkedHashMap<>();
    private Set<String> saved = Collections.emptySet(), queued = Collections.emptySet();
    private Set<String> readable;

    BookCatalogUiCart(BookCatalog books) { this.books = books; }

    /** Use the engine's snapshots, including any changes while a reader or kit was open. */
    boolean refresh(Set<String> verified, Set<String> selected) {
        if (saved.equals(verified) && queued.equals(selected)) return false;
        saved = verified;
        queued = selected;
        picks.values().removeIf(item -> status(item) != Status.SELECTED);
        return true;
    }

    boolean inventory(Set<String> available) {
        if (available.equals(readable)) return false;
        readable = available;
        return true;
    }

    Status status(BookCatalog.Item item) {
        // A previously checked book stays readable while the rest of its subject downloads.
        if (saved.contains(item.id) || saved.contains(item.subject))
            return readable == null || readable.contains(item.id) ? Status.SAVED : Status.UNAVAILABLE;
        if (queued.contains(item.id) || queued.contains(item.subject)) return Status.QUEUED;
        return picks.containsKey(item.id) ? Status.SELECTED : Status.AVAILABLE;
    }

    void toggle(BookCatalog.Item item) {
        Status state = status(item);
        if (state == Status.AVAILABLE) picks.put(item.id, item);
        else if (state == Status.SELECTED) picks.remove(item.id);
    }

    /** Both saved instance state and starter kits supply a complete, possibly stale set of IDs. */
    void replace(Collection<String> ids) {
        picks.clear();
        for (String id : ids) {
            BookCatalog.Item item = books.find(id);
            if (item != null && status(item) == Status.AVAILABLE) picks.put(item.id, item);
        }
    }

    int size() { return picks.size(); }
    Set<String> ids() { return new LinkedHashSet<>(picks.keySet()); }
    List<BookCatalog.Item> items() { return new ArrayList<>(picks.values()); }

    long bytes() {
        long total = 0;
        for (BookCatalog.Item item : picks.values()) total += item.bytes;
        return total;
    }
}
