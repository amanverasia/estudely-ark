package cc.esdy.ark;

import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read prose without a WebView, scripts, image loads or retaining styled spans from a whole article. */
final class AskHtml {
    private static final Pattern MARKUP = Pattern.compile(
            "(?is)<!--.*?-->|<![^>]*>|<(/?)([a-z][a-z0-9:-]*+)(?:[^>\"']++|\"[^\"]*+\"|'[^']*+')*+>"
                    + "|&(#x[0-9a-f]{1,6}|#[0-9]{1,7}|[a-z]{2,10});");

    private AskHtml() {}

    static String text(String html, BooleanSupplier stop) {
        // One extra character tells the ranker not to quote an unfinished final sentence.
        int limit = AskEvidence.MAX_TEXT + 1;
        Matcher tag = MARKUP.matcher(html);
        StringBuilder out = new StringBuilder();
        int start = 0;
        String skip = null;
        while (out.length() < limit && tag.find()) {
            if (stop.getAsBoolean()) return "";
            if (skip == null) out.append(html, start, Math.min(tag.start(), start + limit - out.length()));
            start = tag.end();
            if (skip != null) {
                if (skip.equalsIgnoreCase(tag.group(2)) && "/".equals(tag.group(1))) skip = null;
                continue;
            }
            if (tag.group(3) != null) {
                out.append(entity(tag.group(3)));
                continue;
            }
            if (tag.group(2) == null) continue; // comment or declaration
            String name = tag.group(2).toLowerCase(Locale.ROOT);
            switch (name) {
                case "head": case "title": case "script": case "style": case "noscript": case "template":
                case "nav": case "aside": case "footer": case "form": case "svg": case "header":
                case "h1": case "h2": case "h3": case "h4": case "h5": case "h6":
                    if (tag.group(1).isEmpty() && html.charAt(tag.end() - 2) != '/') skip = name;
                    out.append("\n\n");
                    break;
                case "p": case "div": case "li": case "tr": case "dd": case "dt": case "section":
                case "pre": case "blockquote": case "br":
                    out.append("\n\n");
                    break;
                case "td": case "th": case "img":
                    out.append(' ');
                    break;
                default: // Inline formatting can be in the middle of a word.
            }
        }
        if (skip == null && out.length() < limit)
            out.append(html, start, Math.min(html.length(), start + limit - out.length()));
        return out.toString();
    }

    private static String entity(String name) {
        switch (name) {
            case "amp": return "&";
            case "lt": return "<";
            case "gt": return ">";
            case "quot": return "\"";
            case "apos": return "'";
            case "nbsp": return " ";
            case "ndash": return "–";
            case "mdash": return "—";
            case "rsquo": return "’";
            case "lsquo": return "‘";
            case "ldquo": return "“";
            case "rdquo": return "”";
            default:
                if (name.charAt(0) == '#') {
                    boolean hex = name.charAt(1) == 'x' || name.charAt(1) == 'X';
                    int point = Integer.parseInt(name.substring(hex ? 2 : 1), hex ? 16 : 10);
                    if (Character.isValidCodePoint(point)) return new String(Character.toChars(point));
                }
                return "&" + name + ";";
        }
    }
}
