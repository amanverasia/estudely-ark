package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Each preference commit installs the new values and their raw before-image together. An untouched
 * or already reconciled file has no undo keys. The one atomic rename decides whether to undo the
 * marked files or just discard their before-images. Neither recovery path needs the pack or codec.
 */
final class RestoreJournal {
    enum Area {
        MARKS("bookmarks"), PDF("pdf-positions"), LIBRARY("library"), STUDY("study");

        final String name;
        Area(String name) { this.name = name; }

        Map<String, ?> personal(Map<String, ?> all) {
            return this == LIBRARY ? PortableData.libraryFields(all) : all;
        }
    }

    interface Preferences {
        Map<String, ?> read(Area area);
        /** Like SharedPreferences.commit(): false means published in memory but not saved to disk. */
        boolean write(Area area, Set<String> remove, Map<String, ?> put);
    }

    // Reserved in these private stores. Even an empty before-image needs a marker.
    private static final String COUNT = "ark:restore:count", OLD = "ark:restore:old:";
    private final Preferences preferences;
    private final File directory;
    private final Path pending, committed;

    RestoreJournal(File directory, Preferences preferences) {
        this.directory = directory;
        this.preferences = preferences;
        pending = directory.toPath().resolve("restore.pending");
        committed = directory.toPath().resolve("restore.committed");
    }

    Map<Area, Map<String, ?>> snapshot() {
        Map<Area, Map<String, ?>> saved = new EnumMap<>(Area.class);
        for (Area area : Area.values()) saved.put(area, area.personal(preferences.read(area)));
        return saved;
    }

    /** Caller holds all personal edit monitors from the stale-preview check through reconciliation. */
    void restore(Map<Area, Map<String, ?>> before, Map<Area, Map<String, ?>> after) throws IOException {
        if (!absent(pending) || !absent(committed)) throw new IOException("Previous restore needs recovery");
        PortableStore.Change[] changes = new PortableStore.Change[Area.values().length + 1];
        int index = 0;
        for (Area area : Area.values()) {
            Map<String, ?> old = before.get(area), next = after.get(area);
            Map<String, ?> current = preferences.read(area);
            if (!area.personal(current).equals(old)) throw new PortableStore.Changed();
            if (!area.personal(next).equals(next)) throw new IOException("Unexpected library setting");
            for (String key : current.keySet())
                if (key == null || COUNT.equals(key) || key.startsWith(OLD))
                    throw new IOException("Unexpected restore data");
            Map<String, Object> staged = new HashMap<>(next);
            staged.put(COUNT, old.size());
            old.forEach((key, value) -> staged.put(OLD + key, value));
            changes[index++] = undo -> {
                boolean saved = undo ? preferences.write(area, staged.keySet(), old)
                        : preferences.write(area, old.keySet(), staged);
                if (!saved) throw new IOException("Could not save personal data");
            };
        }
        changes[index] = undo -> {
            if (!undo) Files.move(pending, committed, StandardCopyOption.ATOMIC_MOVE);
        };

        Files.createFile(pending);
        try {
            LibraryMover.syncDirectory(directory);
            PortableStore.commit(changes);
        } catch (PortableStore.RollbackFailed failure) {
            // Retain the decision even if all undo tags are already gone from the in-memory views.
            reconcile(true);
            throw failure;
        } catch (IOException | RuntimeException failure) {
            clear(pending);
            throw failure;
        }
        // The rename is the commit point. Cleanup failure cannot turn success into a rollback.
        finish(false);
    }

    /** Called once on a fresh process, before any other edits. Normally just two file checks. */
    void recover() {
        if (absent(pending) && absent(committed)) return;
        boolean undo = Files.isRegularFile(pending, LinkOption.NOFOLLOW_LINKS);
        if (!undo && !Files.isRegularFile(committed, LinkOption.NOFOLLOW_LINKS)) {
            for (Area area : Area.values())
                if (preferences.read(area).containsKey(COUNT))
                    throw new IllegalStateException("Cannot read restore decision");
            return;
        }
        // The atomic rename consumes pending. If the destination was obstructed and the process
        // died during rollback, pending is still authoritative; never clear the obstruction here.
        finish(undo);
    }

    private void finish(boolean undo) {
        boolean synced = true;
        try { LibraryMover.syncDirectory(directory); }
        catch (IOException | SecurityException failure) { synced = false; }
        if (reconcile(undo) && synced) clear(undo ? pending : committed);
    }

    private boolean reconcile(boolean undo) {
        boolean saved = true;
        for (Area area : Area.values()) {
            Map<String, ?> all = preferences.read(area);
            if (!all.containsKey(COUNT)) continue;
            Set<String> remove = new HashSet<>();
            remove.add(COUNT);
            Map<String, Object> old = new HashMap<>();
            for (Map.Entry<String, ?> row : all.entrySet()) {
                if (!row.getKey().startsWith(OLD)) continue;
                remove.add(row.getKey());
                old.put(row.getKey().substring(OLD.length()), row.getValue());
            }
            if (undo) {
                if (!Integer.valueOf(old.size()).equals(all.get(COUNT)) || !area.personal(old).equals(old))
                    throw new IllegalStateException("Invalid personal data undo record");
                remove.addAll(area.personal(all).keySet());
            }
            // A false commit still reconciles memory. Subsequent edits persist without the undo
            // keys, so the next launch can retry failed disk writes without reverting later edits.
            saved &= preferences.write(area, remove, undo ? old : Collections.emptyMap());
        }
        return saved;
    }

    private static boolean absent(Path path) {
        return Files.notExists(path, LinkOption.NOFOLLOW_LINKS);
    }

    private void clear(Path marker) {
        try {
            Files.delete(marker);
            LibraryMover.syncDirectory(directory);
        } catch (IOException | SecurityException ignored) {
            // All stores are reconciled. A leftover marker makes the next startup retry harmlessly.
        }
    }
}
