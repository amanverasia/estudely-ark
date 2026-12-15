package cc.esdy.ark;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static cc.esdy.ark.RoomText.Label.*;

/** Server-rendered forms and links work on an offline browser with scripting disabled. */
final class RoomPages {
    private RoomPages() {}

    private static final String STYLE = """
            :root{color-scheme:light dark;--paper:#f7f6f2;--panel:#fff;--ink:#192d42;--mute:#546779;
              --line:#d5dce3;--blue:#185cae;--tint:#e2edfa;--leaf:#246e5d;--rust:#934637}
            @media(prefers-color-scheme:dark){:root{--paper:#101820;--panel:#192531;--ink:#edf3f8;
              --mute:#b4c5d5;--line:#394854;--blue:#9fc8ff;--tint:#243f60;--leaf:#8fdac2;--rust:#ffac98}}
            *{box-sizing:border-box}body{background:var(--paper);color:var(--ink);font:1rem/1.5 system-ui,sans-serif;
              max-width:72rem;padding:0 5% 3rem;margin:auto;overflow-wrap:anywhere}
            header,.row,nav{display:flex;flex-wrap:wrap;gap:.7rem;align-items:center;justify-content:space-between}
            header{border-bottom:1px solid var(--line);padding:1.1rem 0}
            strong,h1,h2{font-family:Georgia,serif;margin:0;line-height:1.2}
            strong{font-size:1.25rem}strong:before{content:'A';background:var(--blue);color:var(--panel);
              display:inline-block;padding:.23rem .48rem .15rem;border-radius:.25rem .25rem .65rem .65rem;margin-right:.5rem}
            h1{font-size:clamp(1.8rem,5vw,3rem);margin:1.8rem 0 .65rem}h2{font-size:1.35rem;font-weight:normal}
            p,small,summary{color:var(--mute)}p{margin:.5rem 0 1.3rem}small{font-size:.85rem}
            a{color:var(--blue);text-underline-offset:.18em}a:hover{text-decoration-thickness:2px}
            a,summary,button{touch-action:manipulation}summary,button{cursor:pointer}
            :focus-visible{outline:3px solid var(--blue);outline-offset:3px}
            form{display:flex;flex-wrap:wrap;gap:.55rem;margin:1.3rem 0}
            input,select,button,.primary{border:1px solid var(--line);border-radius:.65rem;padding:.75rem;
              background:var(--panel);color:var(--ink);font:inherit;max-width:100%;min-width:0}
            input{flex:3 1 17rem}select{flex:2 1 10rem}button,.primary{border:0;background:var(--blue);
              color:var(--panel);font-weight:600;padding:.75rem 1.1rem;display:inline-block;text-decoration:none}
            .grid{margin:1rem 0 2rem;display:grid;gap:1rem;grid-template-columns:repeat(auto-fill,minmax(min(100%,17rem),1fr))}
            article,.panel{border:1px solid var(--line);background:var(--panel);border-radius:.85rem;padding:1.3rem}
            article{display:flex;flex-direction:column;gap:1rem;border-left:5px solid var(--blue)}
            article.pdf{border-left-color:var(--rust)}article.map{border-left-color:var(--leaf)}
            article a{text-decoration:none}article a:hover{text-decoration:underline}
            article h2 a{color:var(--ink)}article nav{margin-top:auto;gap:.3rem}
            article nav a{padding:.6rem 0}nav a:first-child{font-weight:600}
            article b{font-size:.75rem;letter-spacing:.05em;background:var(--tint);color:var(--blue);padding:.15rem .4rem;border-radius:.35rem}
            details{border-top:1px solid var(--line);padding-top:1rem}summary{padding:.5rem 0}
            ul{list-style:none;padding:0}li{border-bottom:1px solid var(--line)}li a{display:block;padding:.65rem 0}
            .panel{max-width:36rem;margin:2.5rem auto}.panel h1{margin-top:0}.panel p:last-child{margin-bottom:0}
            @media(max-width:28rem){form button{flex-grow:1}form select{flex-basis:100%}.grid{gap:.8rem}article{padding:1rem}}
            """;

    static String html(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static StringBuilder start(RoomText t, String title, String action) {
        return new StringBuilder("<!doctype html><html lang=\"").append(t.language)
                .append("\"><head><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">")
                .append("<title>").append(html(title)).append(" · Estudely Ark</title><style>").append(STYLE)
                .append("</style></head><body><header><strong>Estudely Ark</strong>").append(action)
                .append("</header><main>");
    }

    private static String size(long bytes) {
        if (bytes < 1000) return bytes + " B";
        if (bytes < 1_000_000) return String.format(Locale.ROOT, "%.1f kB", bytes / 1e3);
        if (bytes < 1_000_000_000) return String.format(Locale.ROOT, "%.1f MB", bytes / 1e6);
        return String.format(Locale.ROOT, "%.2f GB", bytes / 1e9);
    }

    private static String search(RoomText t, String action, String prompt, String value, String filters) {
        return "<form role=search method=get action=\"" + action + "\"><input type=search name=q maxlength=120"
                + " autocomplete=off spellcheck=false placeholder=\"" + html(prompt) + "\" aria-label=\"" + html(prompt)
                + "\" value=\"" + html(value) + "\">" + filters + "<button>" + t.get(SEARCH) + "</button></form>";
    }

    static RoomResponse shelf(RoomText t, String base, List<BookCatalog.Item> books, Map<String, Integer> numbers,
                              ModuleCatalog subjects, String term, String subject, Set<String> files, boolean apk) {
        StringBuilder page = start(t, t.get(SHARED_LIBRARY),
                apk ? "<a href=\"/app\">" + t.get(GET_THE_ANDROID_APP) + "</a>" : "");
        page.append("<h1>").append(t.get(SHARED_LIBRARY)).append("</h1><p>").append(t.get(READ_OVER_LOCAL_WIFI)).append("</p>");
        StringBuilder filter = new StringBuilder("<select name=subject aria-label=\"").append(html(t.get(ALL_SUBJECTS)))
                .append("\"><option value=\"\">").append(t.get(ALL_SUBJECTS)).append("</option>");
        for (ModuleCatalog.Module module : subjects.modules) {
            filter.append("<option value=\"").append(html(module.id)).append('"');
            if (subject.equals(module.id)) filter.append(" selected");
            filter.append('>').append(html(t.subject(module))).append("</option>");
        }
        page.append(search(t, base, t.get(SEARCH_BOOKS_AND_CHAPTERS), term, filter.append("</select>").toString()))
                .append("<div class=row><small>").append(t.get(RESULTS)).append(": ").append(books.size()).append("</small>");
        boolean filtered = !term.isEmpty() || !subject.isEmpty();
        if (filtered) page.append("<a href=\"").append(base).append("\">").append(t.get(CLEAR_FILTERS)).append("</a>");
        page.append("</div>");
        if (books.isEmpty()) page.append("<p>").append(t.get(NO_MATCHES)).append("</p>");
        page.append("<div class=grid>");
        for (BookCatalog.Item book : books) {
            String path = PackServer.encodePath(book.id);
            String view = book.isMap() ? base + "view/" + path + "/index.html"
                    : book.isPdf() ? base + "view/" + path : base + "book/" + numbers.get(book.id) + "/";
            page.append("<article class=").append(book.isMap() ? "map" : book.isPdf() ? "pdf" : "zim")
                    .append("><div class=row><small>").append(html(t.subject(subjects.find(book.subject)))).append("</small>");
            if (!book.isMap()) page.append("<b>").append(book.isPdf() ? "PDF" : "ZIM").append("</b>");
            page.append("</div><h2><a href=\"").append(view).append("\">")
                    .append(html(book.isMap() ? t.get(MAP_OF_INDIA) : book.title)).append("</a></h2><nav><a href=\"")
                    .append(view).append("\">").append(t.get(book.isMap() ? OPEN_MAP : READ)).append(" →</a>");
            if (!book.isMap()) {
                page.append("<a download href=\"").append(base).append(path).append("\">")
                        .append(t.get(DOWNLOAD)).append(" · ").append(size(book.bytes)).append("</a>");
            }
            page.append("</nav></article>");
        }
        page.append("</div>");
        if (!filtered) {
            page.append("<details><summary>").append(t.get(SHARED_FILES)).append("</summary><ul>");
            for (String file : files) download(page, base, file);
            download(page, base, "MANIFEST.tsv");
            download(page, base, "MANIFEST.tsv.sig");
            page.append("</ul></details>");
        }
        return RoomResponse.html(page.append("</main></body></html>").toString());
    }

    private static void download(StringBuilder page, String base, String path) {
        page.append("<li><a download href=\"").append(base).append(PackServer.encodePath(path)).append("\">")
                .append(html(path)).append("</a></li>");
    }

    static RoomResponse app(RoomText t, String name, long bytes) {
        // This page is public to the local network. Never include the library base URL or pairing code.
        StringBuilder page = start(t, t.get(GET_THE_ANDROID_APP), "");
        return RoomResponse.html(page.append("<section class=panel><h1>").append(t.get(GET_THE_ANDROID_APP))
                .append("</h1><p>").append(t.get(INSTALL_FROM_THE_NEARBY_PHONE))
                .append("</p><a class=primary download href=\"/app/").append(name).append("\">")
                .append(t.get(DOWNLOAD_APK)).append(" · ").append(size(bytes)).append("</a><p>")
                .append(t.get(OPEN_THE_DOWNLOADED_APK_TO_INSTALL)).append("</p></section></main></body></html>").toString());
    }

    static String tools(RoomText t, String base, int n, String title, String term) {
        return "<div class=ark-tools><nav><a href=\"" + base + "\">← " + t.get(BACK_TO_LIBRARY)
                + "</a><a href=\"" + base + "book/" + n + "/\">" + t.get(BOOK_HOME) + " · " + html(title)
                + "</a></nav>" + search(t, base + "find/" + n, t.get(SEARCH_IN_THIS_BOOK), term, "") + "</div>";
    }

    static RoomResponse results(RoomText t, String base, int n, String title, String term, List<ZimSearch.Result> hits) {
        StringBuilder page = start(t, title, "").append(tools(t, base, n, title, term));
        if (hits.isEmpty()) page.append("<p>").append(t.get(NO_ARTICLES_FOUND)).append("</p>");
        page.append("<ul>");
        for (ZimSearch.Result hit : hits) {
            String url = RoomArticle.entryUrl(base + "book/" + n + "/", hit.path);
            if (url == null) continue;
            page.append("<li><a href=\"").append(html(url)).append("\">")
                    .append(html(hit.title == null || hit.title.isEmpty() ? hit.path : hit.title))
                    .append(hit.pdf ? " · PDF" : "").append("</a></li>");
        }
        return RoomResponse.html(page.append("</ul></main></body></html>").toString());
    }

    static RoomResponse problem(int status, RoomText t, String base, int n, BookCatalog.Item book, RoomText.Label message) {
        StringBuilder page = start(t, book.title, "").append(tools(t, base, n, book.title, ""));
        return RoomResponse.html(status, page.append("<p>").append(t.get(message)).append("</p><a download href=\"")
                .append(base).append(PackServer.encodePath(book.id)).append("\">").append(t.get(DOWNLOAD))
                .append(" · ").append(html(book.title)).append("</a></main></body></html>").toString());
    }
}
