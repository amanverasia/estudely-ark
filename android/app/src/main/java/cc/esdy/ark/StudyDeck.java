package cc.esdy.ark;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One snapshot of the study preferences. Validation and scheduling require neither books nor Android. */
final class StudyDeck {
    static final String GOAL = "goal";
    static final int ROUND = 10;
    private static final int MAX_CARDS = 500;
    static final int MAX_GOAL = MAX_CARDS;
    private static final int MAX_CONTENT = 2_000_000;
    final Map<String, StudyCard> cards = new HashMap<>();
    int goal;

    private StudyDeck() {}

    static StudyDeck read(Map<String, String> rows) throws IOException {
        if (!fits(rows)) throw new IOException("Invalid study data size");
        StudyDeck deck = new StudyDeck();
        for (Map.Entry<String, String> row : rows.entrySet()) {
            String key = row.getKey(), value = row.getValue();
            if (GOAL.equals(key)) {
                try {
                    deck.goal = Integer.parseInt(value);
                } catch (NumberFormatException invalid) {
                    throw new IOException("Invalid study goal");
                }
                if (deck.goal < 0 || deck.goal > MAX_GOAL || !value.equals(Integer.toString(deck.goal)))
                    throw new IOException("Invalid study goal");
            } else {
                deck.cards.put(key, StudyCard.read(key, value));
            }
        }
        return deck;
    }

    /** Bound private preferences and imported rows. Reserve each card's full progress fields up
     * front so completing a review cannot push a previously valid deck over its limit. */
    static boolean fits(Map<String, String> rows) {
        if (rows == null || rows.size() > MAX_CARDS + (rows.containsKey(GOAL) ? 1 : 0)) return false;
        int size = 0;
        for (Map.Entry<String, String> row : rows.entrySet()) {
            String key = row.getKey(), value = row.getValue();
            if (key == null || key.length() > 48 || value == null || value.length() > 60_000) return false;
            if (GOAL.equals(key)) continue;
            int reserved = StudyCard.reservedLength(value);
            if (reserved < 0) return false;
            size += key.length() + reserved;
            if (size > MAX_CONTENT) return false;
        }
        return true;
    }

    static Map<String, String> restore(Map<String, String> local, Map<String, String> backup,
                                       boolean replace) throws IOException {
        read(backup); // Validate even rows that a local conflict would hide.
        Map<String, String> result = new HashMap<>(backup);
        if (!replace) {
            result.putAll(local);
            read(result);
        }
        return result;
    }

    /** In a large deck, give untouched cards a turn before repeating today's misses. */
    List<StudyCard> ordered(LocalDate today) {
        List<StudyCard> result = new ArrayList<>(cards.values());
        result.sort(Comparator.comparing((StudyCard c) -> !c.due(today))
                .thenComparing(c -> c.studiedOn(today))
                .thenComparing(c -> c.lastReview == null ? today : c.nextReview())
                .thenComparing(c -> c.question, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(c -> c.id));
        return result;
    }

    ArrayList<String> round(LocalDate today, boolean quiz) {
        List<StudyCard> pool = ordered(today);
        if (quiz) Collections.shuffle(pool);
        ArrayList<String> ids = new ArrayList<>();
        List<String> misses = new ArrayList<>();
        long turns = 0;
        for (StudyCard card : pool) {
            if (ids.size() == ROUND || (!quiz && !card.due(today))) break;
            if (!quiz && card.missedOn(today)) {
                misses.add(card.id);
                turns += card.reviews;
            } else ids.add(card.id);
        }
        if (!misses.isEmpty() && ids.size() < ROUND) {
            // With a fixed set of misses each Again advances this cursor by one, even across
            // restarts. Older reviews only offset the start; they never penalize a single card.
            int slots = ROUND - ids.size();
            if (misses.size() > slots) Collections.rotate(misses, -(int) (turns % misses.size()));
            ids.addAll(misses.subList(0, Math.min(slots, misses.size())));
        }
        return ids;
    }
}
