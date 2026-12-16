package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public class StudyScheduleTest {
    private final Bookmark source = Bookmark.of("Core/Guide.pdf", "", 8, "Guide", "");

    @Test public void oneDayMeansNextLocalDateEvenWhenTheDayIsShortOrLong() {
        ZoneId zone = ZoneId.of("America/New_York");
        for (LocalDate day : List.of(LocalDate.of(2026, 3, 8), LocalDate.of(2026, 11, 1))) {
            LocalDate tomorrow = day.plusDays(1);
            assertEquals(day.getMonthValue() == 3 ? 23 : 25,
                    Duration.between(day.atStartOfDay(zone), tomorrow.atStartOfDay(zone)).toHours());
            StudyCard card = StudyCard.create(source, "Q", "A").review(day, true);
            assertFalse(card.due(day));
            assertTrue(card.due(tomorrow));
            assertTrue(card.due(tomorrow.plusYears(5)));
        }
    }

    @Test public void rollbackDoesNotStrandReviewsOrEraseTheOtherDaysGoal() throws IOException {
        Instant at = Instant.parse("2026-12-15T01:00:00Z");
        LocalDate east = at.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate();
        LocalDate west = at.atZone(ZoneId.of("Pacific/Honolulu")).toLocalDate();
        assertEquals(east.minusDays(1), west);
        StudyCard card = StudyCard.create(source, "Q", "A").review(east, true);
        assertTrue(card.due(west));
        card = card.review(west, true).quiz(west, "A");
        StudyCard restored = StudyCard.read(card.id, card.value());
        assertEquals(west.plusDays(2), restored.nextReview());
        assertTrue(restored.studiedOn(west));
        assertTrue(restored.studiedOn(east));
        assertFalse(restored.studiedOn(west.minusDays(1)));
    }

    @Test public void successfulIntervalsGrowThenCapAndAMissStartsAgain() throws IOException {
        LocalDate day = LocalDate.of(2028, 2, 28);
        StudyCard card = StudyCard.create(source, "Q", "A");
        assertTrue(card.due(day));
        for (int gap : new int[]{1, 2, 4, 8, 16, 32, 64, 128, 256, 365, 365}) {
            card = card.review(day, true);
            card = StudyCard.read(card.id, card.value());
            assertEquals(day.plusDays(gap), card.nextReview());
            day = card.nextReview();
            assertFalse(card.due(day.minusDays(1)));
            assertTrue(card.due(day));
        }
        card = card.review(day, false);
        assertTrue(card.due(day));
        assertEquals(day.plusDays(1), card.review(day, true).nextReview());
    }

    @Test public void quizUsesUnicodeAndSpaceNormalizationWithoutRescheduling() {
        LocalDate day = LocalDate.of(2026, 12, 15);
        StudyCard card = StudyCard.create(source, "Q", "Café में\nपानी").review(day, true);
        card = card.quiz(day, " \t CAFE\u0301  में\u00a0पानी ").quiz(day, "Cafe में पानी");
        assertEquals(2, card.quizzes);
        assertEquals(1, card.correct);
        assertTrue(card.studiedOn(day));
        assertEquals(1, card.reviews);
        assertEquals(day.plusDays(1), card.nextReview());
        assertFalse(card.due(day));
        StudyCard fresh = card.reset();
        assertEquals(card.id, fresh.id);
        assertEquals(card.answer, fresh.answer);
        assertEquals(0, fresh.reviews + fresh.correct + fresh.quizzes);
        assertFalse(fresh.studiedOn(day));
        assertTrue(fresh.due(day));
    }

    @Test public void finiteRoundsReachUntouchedCardsBeforeRepeatsAndQuizIncludesFutureCards() throws IOException {
        LocalDate day = LocalDate.of(2026, 12, 15);
        Map<String, String> rows = new HashMap<>();
        for (int i = 0; i < StudyDeck.ROUND + 2; i++) {
            StudyCard card = StudyCard.create(source, "Question " + i, "Answer");
            rows.put(card.id, card.value());
        }
        StudyDeck deck = StudyDeck.read(rows);
        List<String> first = deck.round(day, false);
        assertEquals(StudyDeck.ROUND, new HashSet<>(first).size());
        String missed = first.get(0);
        for (String id : first) rows.put(id, deck.cards.get(id).review(day, !id.equals(missed)).value());
        deck = StudyDeck.read(rows);
        List<String> second = deck.round(day, false);
        assertEquals(3, second.size());
        assertEquals(missed, second.get(2));
        for (String id : second) rows.put(id, deck.cards.get(id).review(day, true).value());
        deck = StudyDeck.read(rows);
        assertTrue(deck.round(day, false).isEmpty());
        assertEquals(StudyDeck.ROUND, new HashSet<>(deck.round(day, true)).size());
    }

    @Test public void repeatedAgainCyclesThroughEveryMissEvenAcrossReloadsAndUnequalHistories() throws IOException {
        LocalDate today = LocalDate.of(2026, 12, 15);
        Map<String, String> rows = new HashMap<>();
        int count = StudyDeck.ROUND * 2 + 3;
        for (int i = 0; i < count; i++) {
            StudyCard card = StudyCard.create(source, "Same question", "Answer " + i);
            for (int n = 0; n < i; n++) card = card.review(today.minusDays(1), false);
            rows.put(card.id, card.review(today, false).value());
        }
        List<String> offered = new ArrayList<>();
        for (int n = 0; n < 8; n++) {
            StudyDeck deck = StudyDeck.read(rows);
            List<String> round = deck.round(today, false);
            assertEquals(StudyDeck.ROUND, new HashSet<>(round).size());
            offered.addAll(round);
            for (String id : round) rows.put(id, deck.cards.get(id).review(today, false).value());
        }
        for (int start = 0; start + count <= offered.size(); start++)
            assertEquals(rows.keySet(), new HashSet<>(offered.subList(start, start + count)));
    }

    @Test public void newDayAndQuizDoNotPushUnreviewedDueCardsBehindTodaysMisses() throws IOException {
        LocalDate today = LocalDate.of(2026, 12, 15);
        Map<String, String> rows = new HashMap<>();
        for (int i = 0; i < StudyDeck.ROUND + 3; i++) {
            StudyCard card = StudyCard.create(source, "Earlier " + i, "A").review(today, false);
            rows.put(card.id, card.value());
        }
        StudyCard fresh = StudyCard.create(source, "Z", "A");
        rows.put(fresh.id, fresh.value());
        assertEquals(fresh.id, StudyDeck.read(rows).round(today, false).get(0));
        rows.put(fresh.id, fresh.quiz(today, "A").value());
        assertEquals(fresh.id, StudyDeck.read(rows).round(today, false).get(0));

        LocalDate tomorrow = today.plusDays(1);
        StudyDeck deck = StudyDeck.read(rows);
        List<String> first = deck.round(tomorrow, false);
        assertFalse(first.contains(fresh.id)); // Yesterday's misses are overdue.
        for (String id : first) rows.put(id, deck.cards.get(id).review(tomorrow, false).value());
        List<String> second = StudyDeck.read(rows).round(tomorrow, false);
        HashSet<String> unseen = new HashSet<>(rows.keySet());
        unseen.removeAll(first);
        assertEquals(unseen, new HashSet<>(second.subList(0, unseen.size())));
    }
}
