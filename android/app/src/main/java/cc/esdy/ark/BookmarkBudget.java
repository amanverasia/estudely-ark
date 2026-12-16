package cc.esdy.ark;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

/** Exact v1 wire costs of the four bookmark sections, excluding their fixed count words.
 * Preference prefixes are local only. Place IDs and encoded highlights are always ASCII. */
final class BookmarkBudget {
    int marks, lists;
    long members, highlights, bytes;
    private boolean invalid;

    BookmarkBudget() {}

    BookmarkBudget(Map<String, ?> saved) {
        saved.forEach((key, value) -> count(key, value, 1));
    }

    private BookmarkBudget(BookmarkBudget source) {
        marks = source.marks;
        lists = source.lists;
        members = source.members;
        highlights = source.highlights;
        bytes = source.bytes;
        invalid = source.invalid;
    }

    BookmarkBudget after(Map<String, ?> saved, Map<String, ?> changes) {
        BookmarkBudget next = new BookmarkBudget(this);
        changes.forEach((key, value) -> {
            next.count(key, saved.get(key), -1);
            next.count(key, value, 1);
        });
        return next;
    }

    private void count(String key, Object value, int sign) {
        if (value == null) return;
        boolean isList = key.startsWith(Bookmarks.LIST);
        if (isList || key.startsWith(Bookmarks.HIGHLIGHTS)) {
            if (!(value instanceof Set<?> items)) { invalid = true; return; }
            long cost = entries(items);
            if (cost < 0) { invalid = true; return; }
            if (isList) {
                lists += sign;
                members += sign * (long) items.size();
                bytes += sign * (list(key.substring(Bookmarks.LIST.length())) + cost);
            } else {
                highlights += sign * (long) items.size();
                bytes += sign * (8L + key.length() - Bookmarks.HIGHLIGHTS.length() + cost);
            }
        } else if (!(value instanceof String text)) {
            invalid = true;
        } else if (key.startsWith(Bookmarks.NOTE)) {
            bytes += sign * row(key.substring(Bookmarks.NOTE.length()), text);
        } else if (key.indexOf(':') < 0) {
            marks += sign;
            bytes += sign * row(key, text);
        }
    }

    static long row(String id, String text) {
        return 8L + id.length() + text.getBytes(StandardCharsets.UTF_8).length;
    }

    static long list(String name) {
        return 8L + name.getBytes(StandardCharsets.UTF_8).length;
    }

    static long entries(Set<?> values) {
        long bytes = 0;
        for (Object value : values) {
            if (!(value instanceof String text)) return -1;
            bytes += 4L + text.length();
        }
        return bytes;
    }

    boolean shrinks(BookmarkBudget before) {
        return marks <= before.marks && lists <= before.lists && members <= before.members
                && highlights <= before.highlights && bytes <= before.bytes;
    }

    Bookmarks.Change check(BookmarkBudget before, int otherBytes) {
        // Allow an older over-limit library to shrink over many edits, without letting it grow.
        if (shrinks(before)) return Bookmarks.Change.SAVED;
        if (invalid) return Bookmarks.Change.UNREADABLE;
        if (marks > PortableFile.MARKS) return Bookmarks.Change.MARKS_FULL;
        if (lists > PortableFile.LISTS) return Bookmarks.Change.LISTS_FULL;
        if (members > PortableFile.MEMBERS) return Bookmarks.Change.MEMBERS_FULL;
        if (highlights > PortableFile.MEMBERS) return Bookmarks.Change.HIGHLIGHTS_FULL;
        if (bytes + otherBytes > PortableFile.MAX_BYTES) return Bookmarks.Change.BYTES_FULL;
        return Bookmarks.Change.SAVED;
    }
}
