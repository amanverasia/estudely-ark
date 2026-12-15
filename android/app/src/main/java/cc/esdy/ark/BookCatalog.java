package cc.esdy.ark;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Books available in the bundled torrent, independent of downloads and verification state. */
final class BookCatalog {
    private static final String MAP = "Core/05-Maps/Desktop-Map";
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");
    private static final Pattern EDITION = Pattern.compile("_\\d{4}-\\d{2}$");
    private static final Pattern HESPERIAN = Pattern.compile(
            "(?:^|/)Hesperian/([^/]+)-\\d{4}/en_[^/]+_\\d{4}_([^/]+)\\.pdf$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CHAPTER = Pattern.compile("0?(\\d{1,2}[a-z]?)");
    private static final Pattern SINGLE_DIGIT = Pattern.compile("Chapter (\\d[a-z]?)$");

    static final class Item {
        final String id, subject, title;
        final BookLanguage language;
        final long bytes;
        private final String searchText, sortTitle;

        private Item(String id, String subject, long bytes) {
            this.id = id;
            this.subject = subject;
            this.bytes = bytes;
            language = BookLanguage.of(id);
            title = title(id);
            // Include publisher folders and the original filename, but not the subject's numerical prefix.
            String name = isMap() ? "Desktop-Map" : id.substring(subject.length() + 1);
            searchText = " " + normalize(title + " " + name) + " ";
            sortTitle = SINGLE_DIGIT.matcher(title).replaceFirst("Chapter 0$1");
        }

        boolean isMap() { return MAP.equals(id); }
        boolean isPdf() { return id.toLowerCase(Locale.ROOT).endsWith(".pdf"); }
    }

    final List<Item> items;
    private final Map<String, Item> byId;
    private final Map<BookLanguage, Integer> counts = new EnumMap<>(BookLanguage.class);

    private BookCatalog(Map<String, Item> byId) {
        this.byId = Collections.unmodifiableMap(byId);
        List<Item> sorted = new ArrayList<>(byId.values());
        // Offer whole books before the hundreds of individual Hesperian chapters.
        sorted.sort(Comparator.comparing((Item i) -> i.id.contains("/Hesperian/"))
                .thenComparing(i -> i.sortTitle, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(i -> i.id));
        items = Collections.unmodifiableList(sorted);
        for (Item item : items) counts.merge(item.language, 1, Integer::sum);
    }

    static BookCatalog build(Map<String, Long> torrentIndex) {
        Map<String, Item> books = new HashMap<>();
        long mapBytes = 0;
        for (Map.Entry<String, Long> entry : torrentIndex.entrySet()) {
            String path = entry.getKey();
            if (ModuleCatalog.excluded(path)) continue;
            String subject = ModuleCatalog.folderOf(path);
            if (subject == null) continue;
            if (MAP.equals(subject)) {
                // Tiles, place search, viewer and all its assets are one indivisible download.
                mapBytes = Math.addExact(mapBytes, entry.getValue());
            } else if (ModuleCatalog.isBookPath(path)) {
                books.put(path, new Item(path, subject, entry.getValue()));
            }
        }
        if (mapBytes > 0) books.put(MAP, new Item(MAP, MAP, mapBytes));
        return new BookCatalog(books);
    }

    Item find(String id) { return byId.get(id); }

    int count(BookLanguage language) {
        return language == BookLanguage.ALL ? items.size() : counts.getOrDefault(language, 0);
    }

    /** A search miss within an available language must not imply that its edition is absent. */
    boolean offerEnglishGuide(BookLanguage language) {
        return language.guide != 0 && count(language) == 0 && count(BookLanguage.ENGLISH) > 0;
    }

    List<Item> search(String query, String subject) {
        return search(query, subject, BookLanguage.ALL);
    }

    List<Item> search(String query, String subject, BookLanguage language) {
        if (count(language) == 0) return Collections.emptyList();
        Query terms = new Query(query);
        boolean all = subject == null || subject.isEmpty();
        if (all && terms.browse && language == BookLanguage.ALL) return items;
        List<Item> results = new ArrayList<>();
        for (Item item : items) {
            if (language != BookLanguage.ALL && item.language != language) continue;
            if (!all && !item.subject.equals(subject)) continue;
            if (terms.matches(item.searchText)) results.add(item);
        }
        return Collections.unmodifiableList(results);
    }

    /** The catalogue and a saved archive's embedded title use the same matching rules. */
    static final class Query {
        private final String[] words, aliases;
        private final boolean browse;

        Query(String query) {
            browse = query == null || query.trim().isEmpty();
            String text = browse ? "" : normalize(query);
            words = text.isEmpty() ? new String[0] : text.split(" ");
            aliases = new String[words.length];
            for (int i = 0; i < words.length; i++) {
                aliases[i] = BookLanguage.alias(words[i]);
                // "C" should find the language, not every DevDocs title; chapter 2 isn't chapter 20.
                if (words[i].length() == 1 || words[i].matches("\\d+")) words[i] = " " + words[i] + " ";
            }
        }

        boolean matchesTitle(String title) { return matches(" " + normalize(title) + " "); }

        private boolean matches(String text) {
            if (words.length == 0) return browse; // Punctuation alone is not a request to browse.
            for (int i = 0; i < words.length; i++) {
                if (text.contains(words[i])) continue;
                if (aliases[i] == null || !text.contains(aliases[i])) return false;
            }
            return true;
        }
    }

    private static String normalize(String text) {
        // Keep vowel signs and other combining marks. Keyboards differ on joiners and digit scripts.
        String value = Normalizer.normalize(text.replace("\u200c", "").replace("\u200d", ""),
                Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        StringBuilder result = new StringBuilder(value);
        for (int i = 0; i < result.length(); i++) {
            char c = result.charAt(i);
            if (c > '9' && Character.isDigit(c)) result.setCharAt(i, (char) ('0' + Character.digit(c, 10)));
        }
        return SEPARATORS.matcher(result).replaceAll(" ").trim();
    }

    /** A reader-facing label before the file (and any embedded metadata) is available. */
    static String title(String relativeFilePath) {
        if (MAP.equals(relativeFilePath)) return "Map of India";
        String file = relativeFilePath.substring(relativeFilePath.lastIndexOf('/') + 1);
        int dot = file.lastIndexOf('.');
        String name = dot > 0 ? file.substring(0, dot) : file;
        if (file.toLowerCase(Locale.ROOT).endsWith(".zim"))
            return archiveTitle(EDITION.matcher(name).replaceFirst(""));
        Matcher chapter = HESPERIAN.matcher(relativeFilePath);
        if (chapter.find()) return words(chapter.group(1)) + " · " + section(chapter.group(2));
        return words(name) + (relativeFilePath.contains("/OpenStax/") ? " (OpenStax)" : "");
    }

    private static String words(String name) {
        String text = name.replace('-', ' ').replace('_', ' ');
        return text.isEmpty() ? name : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private static String section(String code) {
        Matcher number = CHAPTER.matcher(code);
        if (number.matches()) return "Chapter " + number.group(1);
        switch (code.toLowerCase(Locale.ROOT)) {
            case "fm": return "Front matter";
            case "int": return "Introduction";
            case "toc": case "tocd": return "Table of contents";
            case "appa": return "Appendix A";
            case "appb": return "Appendix B";
            case "appc": return "Appendix C";
            case "bm": return "Back matter";
            case "bm1": return "Back matter 1";
            case "bm2": return "Back matter 2";
            case "gloss": return "Glossary";
            case "ind": case "indx": return "Index";
            case "resc": return "Resources";
            case "gp": return "Green pages";
            case "ob": return "Other books";
            case "info": return "Information";
            default: return code.length() <= 3 ? code.toUpperCase(Locale.ROOT) : words(code);
        }
    }

    // Match the desktop catalogue's source names without tying them to a particular release month.
    private static String archiveTitle(String name) {
        switch (name.toLowerCase(Locale.ROOT)) {
            case "theworldfactbook_en_all": return "CIA World Factbook";
            case "wikipedia_en-simple_all_maxi": return "Simple English Wikipedia";
            case "wikipedia_en_medicine_nopic": return "Wikipedia Medicine";
            case "wikipedia_en_mathematics_mini": return "Wikipedia Mathematics";
            case "wikipedia_en_physics_mini": return "Wikipedia Physics";
            case "wikipedia_en_chemistry_mini": return "Wikipedia Chemistry";
            case "zimgit-medicine_en": return "Medicine library";
            case "zimgit-post-disaster_en": return "Post-disaster library";
            case "zimgit-water_en": return "Water Treatment Library";
            case "zimgit-food-preparation_en": return "Food preparation library";
            case "zimgit-knots_en": return "Knots";
            case "gardenology.org_en_all": return "Gardenology";
            case "appropedia_en_all_maxi": return "Appropedia";
            case "restarters_en_all_maxi": return "Restarters repair wiki";
            case "libretexts.org_en_k12": return "LibreTexts school textbooks (K-12)";
            case "phet_en_all": return "PhET science simulations";
            case "archlinux_en_all_maxi": return "ArchWiki";
            case "freecodecamp_en_all": return "freeCodeCamp";
            case "energypedia_en_all_maxi": return "Energypedia";
            case "ifixit_en_all": return "iFixit repair guides";
            case "devdocs_en_bash": return "DevDocs · Bash";
            case "devdocs_en_c": return "DevDocs · C language";
            case "devdocs_en_css": return "DevDocs · CSS";
            case "devdocs_en_dom": return "DevDocs · Web DOM APIs";
            case "devdocs_en_git": return "DevDocs · Git";
            case "devdocs_en_html": return "DevDocs · HTML";
            case "devdocs_en_http": return "DevDocs · HTTP";
            case "devdocs_en_javascript": return "DevDocs · JavaScript";
            case "devdocs_en_man": return "DevDocs · Linux man pages";
            case "devdocs_en_markdown": return "DevDocs · Markdown";
            case "devdocs_en_python": return "DevDocs · Python";
            case "devdocs_en_sqlite": return "DevDocs · SQLite";
            default: return words(name);
        }
    }
}
