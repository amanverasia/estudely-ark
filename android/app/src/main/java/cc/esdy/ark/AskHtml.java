package cc.esdy.ark;

import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read prose without a WebView, scripts, image loads or retaining styled spans from a whole article. */
final class AskHtml {
    private static final String ATTRIBUTES = "(?:[^<>\"']++|\"[^\"]*+\"|'[^']*+')*+";
    private static final Pattern MARKUP = Pattern.compile(
            "(?is)<!--.*?(?:-->|\\z)|<![^>]*>"
                    // A quoted </div> in script data must not end a hidden panel.
                    + "|<(script|style|title|textarea|iframe)(?=[\\s>])" + ATTRIBUTES + "(?<!/)>.*?(?:</\\1\\s*>|\\z)"
                    + "|<(/?)([a-z][a-z0-9:-]*+)" + ATTRIBUTES + ">"
                    + "|&(#x[0-9a-f]{1,6}|#[0-9]{1,7}|[a-z]{2,10});");
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "([^\\s=/>]++)(?:\\s*+=\\s*+(?:\"([^\"]*+)\"|'([^']*+)'|([^\\s>]*+)))?");
    private static final Pattern HIDDEN_STYLE = Pattern.compile(
            "(?i)(?:^|;)\\s*(?:display\\s*:\\s*none|(?:content-)?visibility\\s*:\\s*(?:hidden|collapse)"
                    + "|opacity\\s*:\\s*0(?:\\.0+)?(?=\\s*(?:!|;|$)))\\b");
    // The ZimGit shell's #about-content and .no-result are hidden in a separate stylesheet.
    private static final Pattern UI = Pattern.compile("(?i)(?:^|\\s)(?:about-content|no-results?|search-status|"
            + "search-box|search-results|loader|modal|sr-only|visually-hidden|hidden|d-none|is-hidden|"
            + "nav|navbar|navigation|navbox|toc|sidebar|toolbar|btn|breadcrumbs?|_sidebar|_attribution|mw-editsection)(?:\\s|$)");
    private static final Pattern UI_ROLE = Pattern.compile("(?i)(?:^|\\s)(?:navigation|banner|contentinfo|"
            + "complementary|search|status|alert|alertdialog|dialog|menu|toolbar|button|heading|textbox)(?:\\s|$)");
    private static final Pattern ARTICLE = Pattern.compile(
            "(?i)(?:^|\\s)(?:article-body|article-content|mw-parser-output|_page)(?:\\s|$)");
    private static final int SKIP = -1, FALLBACK = 0, MAIN = 1, PROSE = 2;

    private AskHtml() {}

    static String text(String html, BooleanSupplier stop) {
        if (stop.getAsBoolean()) return "";
        // One extra character tells the ranker not to quote an unfinished final sentence.
        int limit = AskEvidence.MAX_TEXT + 1;
        Matcher tag = MARKUP.matcher(html);
        Matcher attribute = ATTRIBUTE.matcher(html);
        StringBuilder out = new StringBuilder();
        int start = 0, priority = FALLBACK, rootDepth = 0, skipDepth = 0;
        String root = null, skip = null;
        while (tag.find()) {
            if (stop.getAsBoolean()) return "";
            boolean inside = priority == FALLBACK || rootDepth > 0;
            if (skip == null && inside && out.length() < limit)
                out.append(html, start, Math.min(tag.start(), start + limit - out.length()));
            start = tag.end();
            if (out.length() >= limit && priority == PROSE) break;
            if (tag.start(3) < 0) {
                if (skip == null && inside && out.length() < limit) {
                    if (tag.start(4) >= 0) out.append(entity(tag.group(4)));
                    else if (tag.start(1) >= 0) out.append("\n\n");
                }
                continue;
            }
            String name = tag.group(3).toLowerCase(Locale.ROOT);
            boolean close = !tag.group(2).isEmpty();
            boolean paired = html.charAt(tag.end() - 2) != '/' && !isVoid(name);
            // Count nested tags of the same name, including divs inside a hidden div.
            if (skip != null) {
                if (name.equals(skip)) {
                    if (close && --skipDepth == 0) skip = null;
                    else if (!close && paired) skipDepth++;
                }
                continue;
            }
            if (close) {
                if (rootDepth > 0 && name.equals(root)) rootDepth--;
            } else if (paired) {
                int kind = kind(name, attribute.region(tag.end(3), tag.end() - 1));
                if (kind == SKIP) {
                    skip = name;
                    skipDepth = 1;
                    if (inside && out.length() < limit) out.append("\n\n");
                    continue;
                }
                // Prefer a visible article to its surrounding main, and main to the generic
                // body. A long preamble must not spend the article's text budget.
                if (kind > priority || (kind == priority && kind != FALLBACK && rootDepth == 0)) {
                    if (kind > priority) out.setLength(0);
                    priority = kind;
                    root = name;
                    rootDepth = 1;
                    inside = true;
                } else if (rootDepth > 0 && name.equals(root)) rootDepth++;
            }
            if (!inside || out.length() >= limit) continue;
            switch (name) {
                case "p": case "div": case "li": case "tr": case "dd": case "dt": case "section":
                case "main": case "article": case "pre": case "blockquote": case "br":
                    out.append("\n\n");
                    break;
                case "td": case "th": case "img": case "input":
                    out.append(' ');
                    break;
                default: // Inline formatting can be in the middle of a word.
            }
        }
        if (stop.getAsBoolean()) return "";
        if (skip == null && (priority == FALLBACK || rootDepth > 0) && out.length() < limit)
            out.append(html, start, Math.min(html.length(), start + limit - out.length()));
        if (out.length() > limit) out.setLength(limit);
        return out.toString();
    }

    private static boolean isVoid(String name) {
        return switch (name) {
            case "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta",
                    "param", "source", "track", "wbr" -> true;
            default -> false;
        };
    }

    private static int kind(String name, Matcher attribute) {
        int priority = switch (name) {
            case "head", "noscript", "template", "nav", "aside", "footer", "form", "svg", "header",
                    "menu", "dialog", "button", "select", "label", "search", "devdocs-navbar",
                    "canvas", "audio", "video", "object", "h1", "h2", "h3", "h4", "h5", "h6" -> SKIP;
            case "article" -> PROSE;
            case "main" -> MAIN;
            default -> FALLBACK;
        };
        if (priority == SKIP) return SKIP;
        boolean collapsed = name.equals("details");
        while (attribute.find()) {
            String key = attribute.group(1).toLowerCase(Locale.ROOT);
            String value = attribute.group(2);
            if (value == null) value = attribute.group(3);
            if (value == null) value = attribute.group(4);
            value = value == null ? "" : value.trim();
            switch (key) {
                case "hidden": case "inert": case "popover": return SKIP;
                case "open": collapsed = false; break;
                case "aria-hidden": if (value.equalsIgnoreCase("true")) return SKIP; break;
                case "aria-live": if (!value.equalsIgnoreCase("off")) return SKIP; break;
                case "style": if (HIDDEN_STYLE.matcher(value).find()) return SKIP; break;
                case "role":
                    if (UI_ROLE.matcher(value).find()) return SKIP;
                    if (value.equalsIgnoreCase("article")) priority = PROSE;
                    if (value.equalsIgnoreCase("main")) priority = Math.max(priority, MAIN);
                    break;
                case "itemprop":
                    if (value.equalsIgnoreCase("articleBody")) priority = PROSE;
                    break;
                case "id": case "class":
                    if (UI.matcher(value).find()) return SKIP;
                    if (ARTICLE.matcher(value).find()) priority = PROSE;
                    if (value.equalsIgnoreCase("mw-content-text") || value.equalsIgnoreCase("_content"))
                        priority = Math.max(priority, MAIN);
                    break;
            }
        }
        return collapsed ? SKIP : priority;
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
