package cc.esdy.ark;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.parser.StreamParser;

/** Turn captured documents into static articles in a single, token-scoped archive namespace. */
final class RoomArticle {
    private static final Pattern MEDIA = Pattern.compile("(?:image|audio|video|font)/[a-z0-9.+-]+"
            + "|application/(?:pdf|(?:x-)?font-[a-z0-9.-]+)|text/(?:plain|vtt)");
    private static final Pattern CSS_LINK = Pattern.compile(
            "(?i)url\\(\\s*+['\"]?([^'\"()\\r\\n]++)['\"]?\\s*+\\)|@import\\s++['\"]([^'\"]++)['\"]");
    private static final String ARTICLE_STYLE = """
            html{scroll-padding-top:1rem}body{margin:0;overflow-wrap:anywhere}
            body img,body video{max-width:100%;height:auto}body pre{max-width:100%;overflow-x:auto}
            .ark-tools{display:block!important;position:relative;z-index:2;background:#f3f7fd;color:#192d42;
              border-bottom:1px solid #cedaed;padding:.75rem 4%;margin-bottom:1rem;font:16px/1.5 system-ui,sans-serif}
            .ark-tools :is(nav,form){display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;
              gap:.6rem;width:auto;max-width:64rem;height:auto;float:none;position:static;background:none;margin:0 auto}
            .ark-tools form{padding-top:.55rem}.ark-tools a{color:#1759a5;text-decoration:underline}
            .ark-tools :is(input,button){display:block;border-radius:.5rem;padding:.6rem;font:inherit;margin:0;
              border:1px solid #a9bdcf;min-width:0;width:auto;height:auto}
            .ark-tools input{flex:1;background:white;color:#172838}.ark-tools button{background:#185cae;color:white;cursor:pointer}
            html.ark-devdocs,html.ark-devdocs body,body ._app,body ._container{height:auto!important;overflow:visible!important}
            .ark-tools+details summary,details.ark-contents summary{cursor:pointer;padding:.8rem;font:1rem system-ui,sans-serif}
            body ._app ._sidebar{position:static!important;max-height:14rem;overflow:auto!important;width:auto!important}
            body ._app ._content,body ._app ._container{margin:0!important;padding:0 .9rem;width:auto!important;
              height:auto!important;overflow:visible!important;position:static!important}
            body ._app .t-lines>span{display:block}
            @media(max-width:760px){body table{display:block;max-width:100%;overflow-x:auto}}
            """;

    private RoomArticle() {}

    static RoomResponse render(RoomArchive.Resource item, String base, int n, String title, RoomText t)
            throws IOException {
        if (!item.html() && !"text/css".equals(item.type)) {
            String type = MEDIA.matcher(item.type).matches() ? item.type : "application/octet-stream";
            return RoomResponse.asset(type, item.size, item.body);
        }
        String root = base + "book/" + n + "/";
        try (InputStream body = item.body) {
            ZimEntryData.checkBufferSize(item.size);
            String encoding = ZimWebClient.responseCharset(item.mime, item.type);
            Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            if ("text/css".equals(item.type)) {
                String input = new String(BoundedInput.read(body, "CSS", ZimEntryData.MAX_BUFFER_BYTES), charset);
                byte[] data = css(input, root, item.path).getBytes(StandardCharsets.UTF_8);
                return RoomResponse.asset("text/css; charset=utf-8", data.length, new ByteArrayInputStream(data));
            }
            // Stop unusually dense documents before building an unbounded DOM on the sharing phone.
            try (StreamParser parser = new StreamParser(Parser.htmlParser().setMaxDepth(192))) {
                parser.parse(new InputStreamReader(body, charset), "");
                Iterator<Element> elements = parser.iterator();
                for (int count = 0; elements.hasNext(); count++) {
                    if (count >= 50_000) throw new ZimEntryData.TooLargeException(ZimEntryData.MAX_BUFFER_BYTES);
                    elements.next();
                }
                Document page = parser.document();
                page.outputSettings().prettyPrint(false).charset(StandardCharsets.UTF_8);
                prepare(page, root, item.path);
                Element sidebar = page.selectFirst("._app ._sidebar");
                if (sidebar != null) {
                    page.select("html").addClass("ark-devdocs");
                    Element contents = new Element("details").addClass("ark-contents");
                    contents.appendElement("summary").text(t.get(RoomText.Label.CONTENTS));
                    sidebar.before(contents);
                    contents.appendChild(sidebar);
                }
                page.head().prepend("<meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">");
                page.head().appendElement("style").appendChild(new DataNode(ARTICLE_STYLE));
                page.body().prepend(RoomPages.tools(t, base, n, title, ""));
                return RoomResponse.html(page.outerHtml());
            }
        }
    }

    private static void prepare(Document page, String root, String path) throws IOException {
        Element declared = page.selectFirst("base[href]");
        if (declared != null) {
            String localBase = resolve("", path, declared.attr("href"), false);
            if (localBase != null && !localBase.startsWith("#"))
                path = PackServer.decodePath(localBase.split("#", 2)[0]);
        }
        // No captured script, refresh, frame, external navigation or submission. Only Ark's search form
        // is added afterwards. The HTTP policy additionally confines styles, media and fonts to this host.
        page.select("script,base,meta,iframe,frame,frameset,object,embed,applet,portal,template,"
                + "animate,animateMotion,animateTransform,set,link:not([rel=stylesheet]),input,select,textarea").remove();
        page.select("form,button").unwrap();
        // Repetition of a long relative base can expand a small article many times over.
        long rewritten = 0;
        for (Element element : page.getAllElements()) {
            if (element.normalName().equals("style")) {
                for (DataNode node : element.dataNodes()) {
                    String style = css(node.getWholeData(), root, path);
                    node.setWholeData(style);
                    rewritten += style.length();
                }
            }
            ZimEntryData.checkBufferSize(rewritten);
            if (element.attributesSize() == 0) continue;
            if (element.normalName().equals("img")) {
                String lazy = element.attr("data-src");
                if (!lazy.isEmpty()) element.attr("src", lazy);
                else if (!element.hasAttr("src") && element.hasAttr("srcset"))
                    element.attr("src", element.attr("srcset").trim().split("[,\\s]", 2)[0]);
            }
            for (Attribute attribute : element.attributes().asList()) {
                String key = attribute.getKey().toLowerCase(Locale.ROOT);
                String value = attribute.getValue();
                if (key.startsWith("on") || key.equals("ping") || key.equals("target") || key.equals("srcset")
                        || key.equals("imagesrcset") || key.equals("data-src") || key.equals("action")
                        || key.equals("formaction") || key.equals("srcdoc") || key.equals("download")) {
                    element.removeAttr(key);
                } else if (key.equals("href") || key.equals("xlink:href") || key.equals("src")
                        || key.equals("poster") || key.equals("background")) {
                    String local = resolve(root, path, value, !key.endsWith("href"));
                    if (local == null) element.removeAttr(key);
                    else {
                        element.attr(key, local);
                        rewritten += local.length();
                    }
                } else if (key.equals("style")) {
                    String style = css(value, root, path);
                    element.attr(key, style);
                    rewritten += style.length();
                }
                ZimEntryData.checkBufferSize(rewritten);
            }
        }
    }

    private static String css(String input, String root, String path) throws IOException {
        Matcher links = CSS_LINK.matcher(input);
        StringBuffer output = new StringBuffer();
        while (links.find()) {
            boolean imported = links.group(2) != null;
            String url = resolve(root, path, links.group(imported ? 2 : 1), !imported);
            String safe = url == null ? "data:," : url.replace("\"", "%22").replace("<", "%3C");
            String replacement = (imported ? "@import " : "") + "url(\"" + safe + "\")";
            links.appendReplacement(output, Matcher.quoteReplacement(replacement));
            ZimEntryData.checkBufferSize(output.length());
        }
        return links.appendTail(output).toString();
    }

    /** Search results are literal archive keys, not URL references. */
    static String entryUrl(String root, String key) {
        if (key == null || key.isEmpty() || key.startsWith("/") || key.indexOf('\\') >= 0) return null;
        for (String segment : key.split("/")) if (segment.equals(".") || segment.equals("..")) return null;
        return root + PackServer.encodePath(key);
    }

    /** Resolve relative to the actual item (including a main-entry redirect), never to the phone's HTTP root. */
    static String resolve(String root, String path, String reference, boolean image) {
        String value = reference.trim();
        if (image && value.startsWith("data:image/")) return value;
        if (value.startsWith("//") || value.indexOf('\\') >= 0) return null;
        try {
            URI uri = new URI(value.replace(" ", "%20"));
            if (uri.isAbsolute() || uri.getRawAuthority() != null) return null;
            String target = uri.getPath();
            if (target == null || target.indexOf('\\') >= 0 || target.indexOf('\0') >= 0) return null;
            if (value.startsWith("#")) return value;
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            if (target.isEmpty()) target = path;
            else if (!target.startsWith("/")) target = path.substring(0, path.lastIndexOf('/') + 1) + target;
            ArrayDeque<String> parts = new ArrayDeque<>();
            for (String part : target.split("/")) {
                if (part.isEmpty() || part.equals(".")) continue;
                if (part.equals("..")) {
                    if (!parts.isEmpty()) parts.removeLast();
                } else parts.addLast(part);
            }
            String key = String.join("/", parts);
            // A final dot segment denotes a directory. Keep the slash when this URL becomes
            // the base for another relative reference, e.g. <base href="."> in A/chapter/page.
            if (!key.isEmpty() && (target.endsWith("/") || target.endsWith("/.") || target.endsWith("/..")))
                key += "/";
            return root + PackServer.encodePath(key)
                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery())
                    + (uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment());
        } catch (URISyntaxException malformed) {
            return null;
        }
    }
}
