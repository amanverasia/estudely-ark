package cc.esdy.ark;

import static org.junit.Assert.assertEquals;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

public class LibrarySelectionTest {
    @Test public void addingKeepsAnActiveDownloadAndSavedSubjects() {
        assertEquals(Set.of("food", "map", "repair"), LibrarySelection.add(
                Set.of("food", "map"), Set.of("food"), Set.of("repair")));
    }

    @Test public void savedSubjectsAreRetainedEvenIfAbsentFromTheUiSelection() {
        assertEquals(Set.of("food", "computing", "health"), LibrarySelection.add(
                Set.of(), Set.of("food", "computing"), Set.of("health")));
    }

    @Test public void mergingIsIdempotentAndDoesNotMutateInputs() {
        Set<String> selected = new HashSet<>(Set.of("map"));
        Set<String> ready = new HashSet<>(Set.of("food"));
        Set<String> additions = new HashSet<>(Set.of("map", "repair"));
        Set<String> first = LibrarySelection.add(selected, ready, additions);
        assertEquals(first, LibrarySelection.add(first, ready, additions));
        assertEquals(Set.of("map"), selected);
        assertEquals(Set.of("food"), ready);
        assertEquals(Set.of("map", "repair"), additions);
    }

    @Test public void pausedSubjectsAreLeftOutOfTheActiveAndWaitingSets() {
        Set<String> selected = Set.of("food", "map", "repair");
        assertEquals(Set.of("food", "repair"), LibrarySelection.active(selected, Set.of("map")));
        assertEquals(Set.of("repair"), LibrarySelection.waiting(selected, Set.of("food"), Set.of("map")));
        assertEquals(Set.of(), LibrarySelection.waiting(selected, Set.of("food"), Set.of("map", "repair")));
    }

    @Test public void sharingIgnoresIncompleteAdditionsAndNoLongerSelectedSubjects() {
        assertEquals(Set.of("food"), LibrarySelection.sharing(
                Set.of("food", "map", "repair"), Set.of("food", "removed")));
        assertEquals(Set.of(), LibrarySelection.sharing(Set.of("map"), Set.of()));
    }

    @Test public void onlyIncompleteSelectedSubjectsStayPaused() {
        assertEquals(Set.of("map"), LibrarySelection.prunePaused(
                Set.of("map", "food", "gone"), Set.of("food", "map"), Set.of("food")));
    }

    @Test public void resumingOneSubjectPausesTheOtherIncompleteOnes() {
        assertEquals(Set.of("repair"), LibrarySelection.resumeOnly(
                "map", Set.of("food", "map", "repair"), Set.of("food")));
    }

    @Test public void upgradeKeepsReadableBooksUntilTheFullSubjectIsVerified() {
        String computing = "Core/07-Computing-and-Documentation", python = computing + "/python.zim",
                git = computing + "/git.zim", other = "Core/03-Food-and-Growing/water.zim";
        ModuleCatalog catalog = ModuleCatalog.build(List.of(python, git, other), List.of(8L, 9L, 2L));
        Set<String> selected = new HashSet<>(Set.of(python, git, computing, other));
        Set<String> ready = new HashSet<>(Set.of(python));
        LibrarySelection.foldBooks(catalog, selected, ready);
        assertEquals(Set.of(computing), LibrarySelection.waiting(selected, ready, Set.of(other)));
        assertEquals(Set.of(python), LibrarySelection.sharing(selected, ready));
        assertEquals(Set.of(other), LibrarySelection.prunePaused(Set.of(git, other), selected, ready));
        ready.add(computing);
        LibrarySelection.foldBooks(catalog, selected, ready);
        assertEquals(Set.of(computing, other), selected);
        assertEquals(Set.of(computing), ready);
        assertEquals(Set.of(computing), LibrarySelection.sharing(selected, ready));
    }
}
