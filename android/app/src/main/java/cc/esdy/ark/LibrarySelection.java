package cc.esdy.ark;

import java.util.HashSet;
import java.util.Set;

/** Selection operations that never silently discard a saved subject when adding another one. */
final class LibrarySelection {
    private LibrarySelection() {}

    static Set<String> add(Set<String> selected, Set<String> verified, Set<String> additions) {
        Set<String> merged = new HashSet<>(selected);
        merged.addAll(verified);
        merged.addAll(additions);
        return merged;
    }

    /**
     * An explicit upgrade queues the whole subject once. Keep already verified books readable (and
     * removable independently of the upgrade) until the full subject passes its own check.
     */
    static void foldBooks(ModuleCatalog catalog, Set<String> selected, Set<String> verified) {
        verified.retainAll(selected);
        selected.removeIf(id -> {
            ModuleCatalog.Module m = catalog.find(id);
            return m != null && m.isBook() && selected.contains(m.folder)
                    && (verified.contains(m.folder) || !verified.contains(id));
        });
        verified.retainAll(selected);
    }

    /** Subjects the torrent should fetch or keep now: everything selected except the paused ones. */
    static Set<String> active(Set<String> selected, Set<String> paused) {
        Set<String> out = new HashSet<>(selected);
        out.removeAll(paused);
        return out;
    }

    /** Changing the queue while a sharing job winds down must never add unverified subjects to it. */
    static Set<String> sharing(Set<String> selected, Set<String> verified) {
        Set<String> out = new HashSet<>(verified);
        out.retainAll(selected);
        return out;
    }

    /** Subjects still to download right now: selected, not yet checked, not paused. */
    static Set<String> waiting(Set<String> selected, Set<String> verified, Set<String> paused) {
        Set<String> out = active(selected, paused);
        out.removeAll(verified);
        return out;
    }

    /** Only an incomplete, selected subject can be paused; anything else drops out of the paused set. */
    static Set<String> prunePaused(Set<String> paused, Set<String> selected, Set<String> verified) {
        Set<String> out = new HashSet<>(paused);
        out.retainAll(selected);
        out.removeAll(verified);
        return out;
    }

    /**
     * Resuming one subject while every download is paused: that subject resumes, and every other
     * incomplete subject is paused individually so it does not start along with it.
     */
    static Set<String> resumeOnly(String id, Set<String> selected, Set<String> verified) {
        Set<String> out = new HashSet<>(selected);
        out.removeAll(verified);
        out.remove(id);
        return out;
    }
}
