package cc.esdy.ark;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Content metadata from the bundled index. Neither the phone locale nor a search term tags a book. */
enum BookLanguage {
    ALL("", R.string.catalog_language_all, 0),
    ENGLISH("en", R.string.catalog_language_en, 0),
    HINDI("hi", R.string.catalog_language_hi, R.array.catalog_language_guide_hi),
    GUJARATI("gu", R.string.catalog_language_gu, R.array.catalog_language_guide_gu),
    MARATHI("mr", R.string.catalog_language_mr, R.array.catalog_language_guide_mr),
    TAMIL("ta", R.string.catalog_language_ta, R.array.catalog_language_guide_ta),
    UNTAGGED("und", R.string.catalog_language_untagged, 0);

    final String tag;
    final int label, guide;

    BookLanguage(String tag, int label, int guide) {
        this.tag = tag;
        this.label = label;
        this.guide = guide;
    }

    static BookLanguage restore(String tag) {
        for (BookLanguage language : values()) if (language.tag.equals(tag)) return language;
        return ALL;
    }

    // Kiwix: publisher, language, optional scope/flavour, edition. Do not scan the subject or title
    // for language codes: e.g. an English book about Tamil is still an English book.
    private static final Pattern ZIM = Pattern.compile(
            "^[^_]+_([a-z]{2}|en-simple)_(?:[^/]+_)?\\d{4}-\\d{2}\\.zim$");

    static BookLanguage of(String path) {
        String file = path.substring(path.lastIndexOf('/') + 1);
        Matcher archive = ZIM.matcher(file);
        if (archive.matches()) {
            String tag = archive.group(1);
            if ("en-simple".equals(tag)) return ENGLISH;
            BookLanguage language = restore(tag);
            return language == ALL ? UNTAGGED : language;
        }
        if (path.contains("/Hesperian/") && file.startsWith("en_") && file.endsWith(".pdf"))
            return ENGLISH;
        // These v1 PDFs have no code in the name. Only label the editions we know.
        if (path.contains("/OpenStax/")) switch (file) {
            case "Clinical-Nursing-Skills.pdf":
            case "Fundamentals-of-Nursing.pdf":
            case "Maternal-Newborn-Nursing.pdf":
            case "Medical-Surgical-Nursing.pdf":
            case "Nutrition-for-Nurses.pdf":
            case "Pharmacology-for-Nurses.pdf":
            case "Population-Health-for-Nurses.pdf":
            case "Psychiatric-Mental-Health-Nursing.pdf":
            case "Chemistry-2e.pdf":
            case "Concepts-of-Biology.pdf":
            case "Elementary-Algebra-2e.pdf":
            case "Introduction-to-Python-Programming.pdf":
            case "Introductory-Statistics-2e.pdf":
            case "Physics.pdf":
            case "Prealgebra-2e.pdf":
            case "Principles-of-Economics-3e.pdf":
            case "Psychology-2e.pdf":
            case "Writing-Guide-with-Handbook.pdf":
                return ENGLISH;
        }
        return UNTAGGED; // Includes the map, which has no book language.
    }

    /** A small offline synonym index for discovery, not a translation of the book or its title. */
    static String alias(String word) {
        switch (word) {
            case "पानी": case "પાણી": case "पाणी": case "தண்ணீர்": case "நீர்": return "water";
            case "खाना": case "भोजन": case "ખોરાક": case "अन्न": case "உணவு": return "food";
            case "गणित": case "ગણિત": case "கணிதம்": return "mathematics";
            case "मरम्मत": case "સમારકામ": case "दुरुस्ती": case "பழுதுபார்ப்பு": return "repair";
            case "नक्शा": case "નકશો": case "नकाशा": case "வரைபடம்": return "map";
            case "भारत": case "भारताचा": case "ભારત": case "ભારતનો": case "இந்தியா": case "இந்திய": return "india";
            case "विज्ञान": case "વિજ્ઞાન": case "அறிவியல்": return "science";
            case "भौतिकी": case "ભૌતિકશાસ્ત્ર": case "भौतिकशास्त्र": case "இயற்பியல்": return "physics";
            case "रसायन": case "રસાયણશાસ્ત્ર": case "रसायनशास्त्र": case "வேதியியல்": return "chemistry";
            case "पायथन": case "પાયથન": case "पायथॉन": case "பைத்தான்": return "python";
            case "अध्याय": case "પ્રકરણ": case "प्रकरण": case "அத்தியாயம்": return "chapter";
            default: return null;
        }
    }
}
