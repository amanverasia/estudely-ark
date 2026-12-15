package cc.esdy.ark;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** UTF-16 offsets work for both WebView ranges and the PDF text sheet. Never match by title alone. */
final class Highlight {
    static final int MAX_LENGTH = 2000;
    static final int MAX_PER_PLACE = 64;
    final int start;
    final String text;

    private Highlight(int start, String text) {
        this.start = start;
        this.text = text;
    }

    static Highlight of(int start, String text) {
        if (start < 0 || text == null || text.length() > MAX_LENGTH || text.trim().isEmpty()
                || start > Integer.MAX_VALUE - text.length() || Character.isLowSurrogate(text.charAt(0))
                || Character.isHighSurrogate(text.charAt(text.length() - 1))) return null;
        return new Highlight(start, text);
    }

    boolean matches(String page) { return page.startsWith(text, start); }

    // Preserve whitespace exactly, including line breaks that XML can normalize.
    String encoded() {
        return start + ":" + Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    static List<Highlight> read(Set<String> values) {
        List<Highlight> out = new ArrayList<>();
        for (String value : values) {
            if (value == null || value.length() > MAX_LENGTH * 4 + 12) continue;
            int colon = value.indexOf(':');
            if (colon <= 0) continue;
            try {
                Highlight hit = of(Integer.parseInt(value.substring(0, colon)), new String(
                        Base64.getDecoder().decode(value.substring(colon + 1)), StandardCharsets.UTF_8));
                if (hit != null && hit.encoded().equals(value)) out.add(hit);
                if (out.size() == MAX_PER_PLACE) break;
            } catch (IllegalArgumentException ignored) { /* Keep other valid passages. */ }
        }
        out.sort(Comparator.comparingInt(h -> h.start));
        return out;
    }
}
