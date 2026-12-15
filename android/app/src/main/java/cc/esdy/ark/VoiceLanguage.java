package cc.esdy.ark;

import java.util.Locale;

/** The content, never the app/phone locale, determines which offline voice can read it. */
final class VoiceLanguage {
    private VoiceLanguage() {}

    static Locale detect(String tag, String text) {
        Locale declared = Locale.forLanguageTag(tag == null ? "" : tag.trim().replace('_', '-'));
        String language = declared.getLanguage();
        if ("eng".equals(language)) language = "en";
        if ("hin".equals(language)) language = "hi";
        if (!language.isEmpty() && !"und".equals(language) && !"mul".equals(language)
                && !"en".equals(language) && !"hi".equals(language)) return null;

        // Many PDFs have no /Lang. Some ZIM capture wrappers incorrectly declare everything
        // English, even a Devanagari article. Sample letters rather than punctuation or digits.
        int latin = 0, devanagari = 0, other = 0;
        for (int i = 0; i < Math.min(8192, text.length());) {
            int ch = text.codePointAt(i);
            i += Character.charCount(ch);
            if (!Character.isLetter(ch)) continue;
            switch (Character.UnicodeScript.of(ch)) {
                case LATIN: latin++; break;
                case DEVANAGARI: devanagari++; break;
                default: other++;
            }
        }
        if (other > Math.max(latin, devanagari)) return null;
        if (devanagari > latin) language = "hi";
        else if (!"hi".equals(language) && latin > 0) language = "en";
        if (!"en".equals(language) && !"hi".equals(language)) return null;
        return new Locale(language, declared.getCountry().isEmpty() ? "IN" : declared.getCountry());
    }

    /** Negative means unusable. Never switch languages to compensate for a missing voice. */
    static int rank(Locale wanted, Locale offered, boolean network, boolean missing, int quality) {
        if (network || missing || offered == null || !wanted.getLanguage().equals(offered.getLanguage()))
            return -1;
        int region = offered.getCountry().equals(wanted.getCountry()) ? 2 : "IN".equals(offered.getCountry()) ? 1 : 0;
        return region * 1000 + Math.max(0, Math.min(999, quality));
    }
}
