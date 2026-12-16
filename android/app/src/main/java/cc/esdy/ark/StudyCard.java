package cc.esdy.ark;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/** A portable copy of a place, not a reference to a note, a cache file or the current storage root. */
final class StudyCard {
    static final int MAX_TEXT = 2000;
    private static final int MAX_INTERVAL = 365;
    private static final int RECENT_DAYS = 7;
    private static final int PROGRESS_SPACE = 160;
    private static final String PREFIX = "card:";
    private static final Pattern SPACE = Pattern.compile("[\\p{Z}\\s]+");

    final String id, question, answer;
    final Bookmark source;
    final int reviews, quizzes, correct;
    final LocalDate lastReview;
    final int interval;
    private final List<LocalDate> studied;

    private StudyCard(String id, Bookmark source, String question, String answer, int reviews,
                      LocalDate lastReview, int interval, int quizzes, int correct, List<LocalDate> studied) {
        this.id = id;
        this.source = source;
        this.question = question;
        this.answer = answer;
        this.reviews = reviews;
        this.lastReview = lastReview;
        this.interval = interval;
        this.quizzes = quizzes;
        this.correct = correct;
        this.studied = studied;
    }

    static StudyCard create(Bookmark source, String question, String answer) {
        return new StudyCard(PREFIX + UUID.randomUUID(), source, question, answer,
                0, null, 0, 0, 0, Collections.emptyList());
    }

    StudyCard edit(String question, String answer) {
        return new StudyCard(id, source, question, answer, reviews, lastReview, interval, quizzes, correct, studied);
    }

    StudyCard reset() {
        return new StudyCard(id, source, question, answer, 0, null, 0, 0, 0, Collections.emptyList());
    }

    // Use local calendar dates rather than intervals of 24 hours. After a clock correction back
    // past the last review, offer the card now instead of stranding it in the future.
    boolean due(LocalDate today) {
        return lastReview == null || today.isBefore(lastReview) || !today.isBefore(nextReview());
    }

    boolean missedOn(LocalDate day) { return interval == 0 && day.equals(lastReview); }

    LocalDate nextReview() { return lastReview.plusDays(interval); }

    int nextInterval() { return Math.min(MAX_INTERVAL, Math.max(1, interval * 2)); }

    StudyCard review(LocalDate today, boolean remembered) {
        return new StudyCard(id, source, question, answer, increment(reviews), today,
                remembered ? nextInterval() : 0, quizzes, correct, record(today));
    }

    /** Quizzes count towards the daily goal, but never postpone a scheduled review. */
    StudyCard quiz(LocalDate today, String response) {
        return new StudyCard(id, source, question, answer, reviews, lastReview, interval,
                increment(quizzes), matches(response) ? increment(correct) : correct, record(today));
    }

    private static int increment(int n) { return n == Integer.MAX_VALUE ? n : n + 1; }

    boolean studiedOn(LocalDate day) { return studied.contains(day); }

    // Count distinct cards, even if "Again" is used repeatedly. Keep a short date history so
    // crossing midnight and then returning to yesterday's time zone preserves both days' goals.
    private List<LocalDate> record(LocalDate today) {
        List<LocalDate> dates = new ArrayList<>(studied);
        dates.remove(today);
        dates.add(0, today);
        if (dates.size() > RECENT_DAYS) dates.remove(RECENT_DAYS);
        return dates;
    }

    boolean matches(String response) {
        return normalized(answer).equalsIgnoreCase(normalized(response));
    }

    private static String normalized(String text) {
        return SPACE.matcher(Normalizer.normalize(text, Normalizer.Form.NFC)).replaceAll(" ").trim();
    }

    static boolean validText(String text) {
        return text != null && text.length() <= MAX_TEXT && !normalized(text).isEmpty()
                && text.indexOf('\0') < 0 && StandardCharsets.UTF_8.newEncoder().canEncode(text);
    }

    private static String encode(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String text) {
        return new String(Base64.getDecoder().decode(text), StandardCharsets.UTF_8);
    }

    // ':' cannot appear in a Base64 bookmark key or text. Keep user text out of XML escaping
    // and preserve newlines verbatim. The source's saved-at timestamp is irrelevant to study.
    String value() {
        StringBuilder out = new StringBuilder("1:").append(source.key()).append(':').append(encode(source.value(0)))
                .append(':').append(encode(question)).append(':').append(encode(answer))
                .append(':').append(reviews).append(':').append(lastReview == null ? "" : lastReview)
                .append(':').append(interval).append(':').append(quizzes).append(':').append(correct);
        for (LocalDate day : studied) out.append(':').append(day);
        return out.toString();
    }

    /** Reserve room for the counters, interval, last review and recent dates, even on a new card. */
    static int reservedLength(String value) {
        int end = -1;
        for (int i = 0; i < 5; i++) { // version, source key, source label, question, answer
            end = value.indexOf(':', end + 1);
            if (end < 0) return -1;
        }
        return value.length() - end > PROGRESS_SPACE ? -1 : end + PROGRESS_SPACE;
    }

    static StudyCard read(String id, String value) throws IOException {
        try {
            if (id.length() != PREFIX.length() + 36 || !id.startsWith(PREFIX)
                    || !id.equals(PREFIX + UUID.fromString(id.substring(PREFIX.length())))) throw invalid();
            String[] f = value.split(":", 11 + RECENT_DAYS);
            if (f.length < 10 || f.length > 10 + RECENT_DAYS || !"1".equals(f[0])) throw invalid();
            List<Bookmark> marks = Bookmark.read(Collections.singletonMap(f[1], decode(f[2])));
            if (marks.size() != 1) throw invalid();
            List<LocalDate> dates = new ArrayList<>();
            for (int i = 10; i < f.length; i++) {
                LocalDate day = date(f[i]);
                if (dates.contains(day)) throw invalid();
                dates.add(day);
            }
            StudyCard card = new StudyCard(id, marks.get(0), decode(f[3]), decode(f[4]),
                    Integer.parseInt(f[5]), f[6].isEmpty() ? null : date(f[6]), Integer.parseInt(f[7]),
                    Integer.parseInt(f[8]), Integer.parseInt(f[9]), dates);
            if (!validText(card.question) || !validText(card.answer) || card.reviews < 0
                    || (card.reviews == 0) != (card.lastReview == null)
                    || card.interval < 0 || card.interval > MAX_INTERVAL || (card.reviews == 0 && card.interval != 0)
                    || card.quizzes < 0 || card.correct < 0 || card.correct > card.quizzes
                    || (card.reviews == 0 && card.quizzes == 0) != dates.isEmpty()
                    || dates.size() > (long) card.reviews + card.quizzes
                    || !value.equals(card.value())) throw invalid();
            return card;
        } catch (IllegalArgumentException | DateTimeException malformed) {
            throw invalid();
        }
    }

    private static LocalDate date(String value) throws IOException {
        LocalDate day = LocalDate.parse(value);
        if (day.getYear() < 1 || day.getYear() > 9999) throw invalid();
        return day;
    }

    private static IOException invalid() { return new IOException("Invalid study card"); }
}
