package cc.esdy.ark;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One question. Rank original passages, never assemble a claim from different articles or pages. */
final class AskEvidence {
    static final int MAX_QUESTION = 180, MAX_TEXT = 32_768, MAX_QUOTE = 420, MAX_HITS = 3;
    private static final int MAX_TERMS = 8;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*");
    private static final Pattern BREAK = Pattern.compile("[.!?](?=\\s|$)|[।॥]|\\n\\s*\\n");
    private static final Pattern SPACE = Pattern.compile("[\\s\\p{Z}]+");
    // Some archive search pages leave the status as unmarked text after the list.
    private static final Pattern SEARCH_STATUS = Pattern.compile(
            "(?i)no (?:results?|matches)(?: (?:were )?found)? for (?:this|your|the) search(?: request| query)?[.!]?");
    private static final Set<String> STOP = new HashSet<>(Arrays.asList((
            "a about an and are as at be by can could describe did do does explain for from happen happens "
            + "how i in is it me of on or please should tell that the this to was we what when where which "
            + "who why will with would you और एक का कि की के को क्या कौन कैसे कैसी कैसा कब कहाँ कहां "
            + "क्यों गया जाती जाता जाते जो था थी हैं है होता होती होते में पर लिए से इसे इसका मुझे "
            + "बताओ बताएं बताएँ बताइए समझाएँ करें करना")
            .split(" ")));
    // The v1 books are in English. A small, explicit glossary also works in reverse when scoring Hindi text.
    private static final Map<String, String> GLOSSARY = new HashMap<>();
    static {
        for (String group : new String[]{
                "water पानी जल", "clean साफ़ साफ स्वच्छ", "drink drinking पीने पीना", "boil boiling boils उबालें उबालना उबलता",
                "food भोजन खाना", "plant plants पौधा पौधे पौधों", "soil मिट्टी", "seed seeds बीज", "sun सूरज सूर्य",
                "energy ऊर्जा", "solar सौर", "light प्रकाश रोशनी", "photosynthesis प्रकाशसंश्लेषण",
                "earth पृथ्वी धरती", "moon चाँद चंद्रमा", "india भारत", "capital राजधानी", "river rivers नदी नदियाँ",
                "health स्वास्थ्य", "fever बुखार", "doctor डॉक्टर", "first प्राथमिक", "aid सहायता",
                "repair मरम्मत", "battery batteries बैटरी", "computer कंप्यूटर कम्प्यूटर", "python पाइथन पायथन",
                "list lists सूची लिस्ट", "dictionary dictionaries शब्दकोश", "array arrays ऐरे"
        }) {
            String[] forms = group.split(" ");
            for (String form : forms) GLOSSARY.put(normalize(form), forms[0]);
        }
    }

    static final class Hit {
        final String book, entry, title, quote;
        final int page; // zero-based PDF page, or -1 for a ZIM article
        private final int score;

        Hit(String book, String entry, String title, int page, String quote, int score) {
            this.book = book;
            this.entry = entry;
            this.title = title;
            this.page = page;
            this.quote = quote;
            this.score = score;
        }
    }

    final List<Hit> hits = new ArrayList<>();
    private final Map<String, Integer> terms = new LinkedHashMap<>();
    final String query, anchor;

    AskEvidence(String question) {
        String longest = "";
        if (question.length() <= MAX_QUESTION) {
            Matcher words = WORD.matcher(normalize(question));
            while (words.find()) {
                String term = canonical(words.group());
                if (STOP.contains(term) || terms.containsKey(term)) continue;
                if (terms.size() == MAX_TERMS) {
                    terms.clear(); // Ask for fewer words rather than silently dropping a qualifier.
                    break;
                }
                terms.put(term, 1 << terms.size());
                if (term.length() > longest.length()) longest = term;
            }
        }
        if (longest.length() < 2 || terms.keySet().stream().noneMatch(t -> Character.isLetter(t.codePointAt(0))))
            terms.clear();
        query = String.join(" ", terms.keySet());
        anchor = terms.isEmpty() ? "" : longest;
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)
                .replace("प्रकाश संश्लेषण", "प्रकाशसंश्लेषण");
    }

    private static String canonical(String word) { return GLOSSARY.getOrDefault(word, word); }

    int titleScore(String title) {
        int mask = 0;
        Matcher words = WORD.matcher(normalize(title));
        while (words.find()) mask |= terms.getOrDefault(canonical(words.group()), 0);
        return Integer.bitCount(mask);
    }

    // Full-text search can rank a subtopic ahead of the entry named by the question.
    boolean exactTopic(String entry) {
        if (entry == null || entry.isEmpty()) return false;
        String topic = entry.substring(entry.lastIndexOf('/') + 1).replace('_', ' ');
        return query.equals(normalize(topic));
    }

    /** Keep only the best complete extract for this location. Never match title or navigation alone. */
    void offer(String book, String entry, String title, int page, String text, BooleanSupplier stop) {
        if (terms.isEmpty() || stop.getAsBoolean()) return;
        int end = Math.min(text.length(), MAX_TEXT);
        Matcher boundaries = BREAK.matcher(text).region(0, end);
        String best = null;
        int start = 0, bestScore = 0;
        while (start < end && !stop.getAsBoolean()) {
            boolean found = boundaries.find();
            if (!found && end < text.length()) break;
            int next = found ? boundaries.end() : end;
            String quote = SPACE.matcher(text.substring(start, next)).replaceAll(" ").trim();
            start = next;
            if (quote.isEmpty() || quote.length() > MAX_QUOTE || quote.endsWith("?")) continue;
            if (page < 0 && SEARCH_STATUS.matcher(quote).matches()) continue;
            int score = score(quote);
            if (score > bestScore) {
                best = quote;
                bestScore = score;
            }
        }
        if (best == null || stop.getAsBoolean()) return;
        bestScore += 4 * titleScore(title);
        if (exactTopic(entry)) bestScore += 12;
        for (int i = 0; i < hits.size(); i++) {
            Hit old = hits.get(i);
            if (old.quote.equalsIgnoreCase(best) || (old.book.equals(book) && old.entry.equals(entry) && old.page == page)) {
                if (old.score >= bestScore) return;
                hits.remove(i);
                break;
            }
        }
        hits.add(new Hit(book, entry, title, page, best, bestScore));
        hits.sort((a, b) -> Integer.compare(b.score, a.score));
        if (hits.size() > MAX_HITS) hits.remove(MAX_HITS);
    }

    private int score(String quote) {
        Matcher words = WORD.matcher(normalize(quote));
        int mask = 0, count = 0, first = -1, last = 0;
        while (words.find()) {
            int bit = terms.getOrDefault(canonical(words.group()), 0);
            if (bit != 0 && (mask & bit) == 0) {
                if (first < 0) first = count;
                last = count;
                mask |= bit;
            }
            count++;
        }
        // Repeated mentions cannot make up for a missing concept. Prefer nearby matches and prose.
        if (Integer.bitCount(mask) != terms.size() || count < Math.max(4, terms.size() + 1)) return 0;
        int punctuation = ".!।॥".indexOf(quote.charAt(quote.length() - 1)) >= 0 ? 8 : 0;
        // Prefer the first clear sentence over a later one just because it is a few words longer.
        int lengthPenalty = count < 8 ? 8 - count : Math.min(10, Math.max(0, count - 28) / 3);
        return 32 + punctuation + (first == 0 ? 2 : 0) - Math.min(16, last - first) - lengthPenalty;
    }
}
