package cc.esdy.ark;

import static org.junit.Assert.assertEquals;

import java.util.HashSet;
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
}
