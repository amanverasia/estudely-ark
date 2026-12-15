package cc.esdy.ark;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Repeatable host-JVM fixture. Includes HTML extraction, query planning and ranking, not Android I/O. */
public final class AskBenchmark {
    private record Source(String book, String entry, int page, String title, String text) {
        boolean matches(AskEvidence.Hit hit) {
            return book.equals(hit.book) && entry.equals(hit.entry) && page == hit.page;
        }
    }

    private record Question(String text, int expected) {}

    private static final Source[] SOURCES = {
            new Source("atlas.zim", "places/India?edition=1", -1, "India",
                    "<head><title>India</title></head><p>New Delhi is the capital of <b>India</b>.</p>"),
            new Source("atlas.zim", "places/Mumbai", -1, "Mumbai",
                    "<p>Mumbai is a large port city on the west coast of India.</p>"),
            new Source("science.pdf", "", 0, "Science",
                    "The roots of many plants hold soil in place. Rivers carry soil downstream."),
            new Source("science.pdf", "", 1, "Science",
                    "Green plants use sunlight to make sugars\nin a process called photosynthesis."),
            new Source("science.pdf", "", 2, "Science",
                    "The Moon reflects light from the Sun. The Moon orbits Earth approximately once a month."),
            new Source("energy.zim", "सौर_ऊर्जा", -1, "सौर ऊर्जा",
                    "<p>सूर्य से मिलने वाली ऊर्जा को सौर ऊर्जा कहते हैं।</p><p>यह ऊर्जा बिजली बना सकती है।</p>"),
            new Source("python.zim", "library/asyncio", -1, "Asynchronous I/O",
                    "<p><code>asyncio</code> is a Python library for concurrent code.</p>"),
            new Source("python.zim", "library/lists", -1, "Lists",
                    "<p>A list in Python stores items in a sequence.</p>"),
            new Source("water.pdf", "", 4, "Water",
                    "Water turns into steam when it boils. A waterproof coat keeps rain out."),
            new Source("index.zim", "index", -1, "Lithium batteries",
                    "<nav>Where to buy lithium batteries.</nav><script>const a = 'solar battery storage';</script>"
                            + "<p>Welcome to the subject index.</p>"),
    };
    // -1 means no supporting passage. Include paraphrases outside the glossary, not just easy matches.
    private static final Question[] QUESTIONS = {
            new Question("What is the capital of India?", 0), new Question("भारत की राजधानी क्या है?", 0),
            new Question("How do plants use sunlight?", 3), new Question("प्रकाश संश्लेषण क्या है?", 3),
            new Question("What orbits Earth?", 4), new Question("पृथ्वी और चंद्रमा", 4),
            new Question("What is solar energy?", 5), new Question("सौर ऊर्जा क्या है?", 5),
            new Question("What is asyncio?", 6), new Question("पायथन की सूची", 7),
            new Question("What happens when water boils?", 8), new Question("पानी उबालना", 8),
            new Question("Which city is India's seat of government?", 0), new Question("सूरज की रोशनी से भोजन कैसे बनता है?", 3),
            new Question("Lithium batteries", -1), new Question("सौर बैटरी", -1),
            new Question("What is the capital of Peru?", -1), new Question("भारत की नदी", -1),
            new Question("Sunlight soil", -1), new Question("पानी और कंप्यूटर", -1),
    };

    private static int retrieve(Question question) {
        AskEvidence evidence = new AskEvidence(question.text);
        Map<String, String> books = new LinkedHashMap<>();
        for (Source source : SOURCES) books.put(source.book, source.book);
        for (String path : new AskPlan(books, null, evidence).books) {
            for (Source source : SOURCES) {
                if (!path.equals(source.book)) continue;
                String text = source.page < 0 ? AskHtml.text(source.text, () -> false) : source.text;
                evidence.offer(path, source.entry, source.title, source.page, text, () -> false);
            }
        }
        if (evidence.hits.isEmpty()) return -1;
        for (int i = 0; i < SOURCES.length; i++) if (SOURCES[i].matches(evidence.hits.get(0))) return i;
        throw new AssertionError("Citation not in corpus");
    }

    public static void main(String[] args) {
        int bytes = 0;
        for (Source source : SOURCES) bytes += source.text.getBytes(StandardCharsets.UTF_8).length;
        System.out.printf("%d inputs, %d UTF-8 content bytes%n", SOURCES.length, bytes);
        for (int language = 0; language < 2; language++) {
            int answered = 0, answerable = 0, rejected = 0, unsupported = 0;
            for (int i = language; i < QUESTIONS.length; i += 2) {
                Question q = QUESTIONS[i];
                int actual = retrieve(q);
                if (q.expected == -1) {
                    unsupported++;
                    if (actual == -1) rejected++;
                } else {
                    answerable++;
                    if (actual == q.expected) answered++;
                }
                if (actual != q.expected)
                    System.out.printf("miss: %s (expected %d, got %d)%n", q.text, q.expected, actual);
            }
            System.out.printf("%s: top-1 %d/%d, abstentions %d/%d%n",
                    language == 0 ? "EN" : "HI", answered, answerable, rejected, unsupported);
            if (rejected != unsupported || answered < 5) throw new AssertionError("Fixture regression");
        }
        for (int i = 0; i < 20; i++) for (Question q : QUESTIONS) retrieve(q);
        long[] times = new long[100 * QUESTIONS.length];
        for (int i = 0; i < times.length; i++) {
            long before = System.nanoTime();
            retrieve(QUESTIONS[i % QUESTIONS.length]);
            times[i] = System.nanoTime() - before;
        }
        Arrays.sort(times);
        System.out.printf(Locale.ROOT, "%d questions: p50 %.3f ms, p95 %.3f ms%n",
                times.length, times[times.length / 2] / 1e6, times[95 * times.length / 100] / 1e6);
    }
}
