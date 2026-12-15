package cc.esdy.ark;

import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.kiwix.libzim.Archive;
import org.kiwix.libzim.Item;

/**
 * Serves one ZIM archive to a WebView from https://zim.ark.local/<path>.
 * Every other host gets an empty 403, so pages inside an archive can never reach the internet.
 */
public final class ZimWebClient extends WebViewClient {
    public static final String HOST = "zim.ark.local";
    private final Archive archive;
    /** Called with the archive path of a PDF the user tapped (a WebView can't show PDFs). */
    public java.util.function.Consumer<String> onPdf;
    /** Called when a page has finished loading (the reader updates its toolbar). */
    public Runnable onPageFinished;
    /** Dark theme: allow WebView to darken pages that declare "color-scheme: light only" (DevDocs does). */
    public boolean darkPages;
    static final String ALLOW_DARKENING = "<style>:root{color-scheme:light!important}</style>";

    /**
     * DevDocs archives lay out a 256 px sidebar with a fixed 240 px margin and their own scrolling box: on a
     * phone that leaves the text about 120 px wide. On narrow screens, hide the sidebar (the reader's Contents
     * button shows it full screen), give the text the full width and let the page scroll normally.
     * Scoped to DevDocs pages (their ._app wrapper), so other archives are unchanged.
     */
    static final String PHONE_LAYOUT = "<style>@media (max-width: 760px){"
        + "html.ark-devdocs,html.ark-devdocs body{height:auto!important;overflow:visible!important}"
        + "html.ark-devdocs ._app,html.ark-devdocs ._container{height:auto!important;margin-left:0!important;width:auto!important}"
        + "html.ark-devdocs ._sidebar{display:none!important}"
        + "html.ark-devdocs.ark-nav ._sidebar{display:block!important;position:fixed!important;top:0!important;left:0!important;"
        + "right:0!important;bottom:0!important;width:auto!important;height:auto!important;overflow:auto!important;z-index:2147483000!important;background:#fff!important}"
        + "html.ark-devdocs.ark-nav ._sidebar ._list,html.ark-devdocs.ark-nav ._sidebar ._list-item{width:auto!important;max-width:none!important}"
        + "html.ark-devdocs ._content{height:auto!important;overflow:visible!important;margin-left:0!important;padding:0 14px 24px!important;"
        // DevDocs sets text at 0.875rem; on a phone use 1rem (the reader's text size setting still scales it).
        + "font-size:1rem!important;line-height:1.6!important}"
        + "html.ark-devdocs ._page{width:auto!important}"
        + "html.ark-devdocs ._attribution-p{box-sizing:border-box!important;max-width:100%;overflow-wrap:anywhere}"
        + "html.ark-devdocs ._page table{display:block;overflow-x:auto;max-width:100%}"
        // Code keeps its line breaks and indentation and scrolls sideways; wrapping it word by word made it unreadable.
        + "html.ark-devdocs ._page pre{white-space:pre!important;overflow-x:auto!important;overflow-wrap:normal!important;max-width:100%}"
        // Tables holding code (C/C++ declaration tables) stack their cells, so the code gets the full width and the
        // "(1)" / "(since C11)" labels sit under it. Older WebViews without :has() keep the scrolling table above.
        + "html.ark-devdocs ._page table:has(pre),html.ark-devdocs ._page table:has(pre)>tbody{display:block!important;overflow:visible!important}"
        + "html.ark-devdocs ._page table:has(pre) tr{display:flex!important;flex-wrap:wrap;align-items:baseline;column-gap:8px}"
        + "html.ark-devdocs ._page table:has(pre) :is(td,th){display:block!important;border:0!important}"
        + "html.ark-devdocs ._page table:has(pre) td:has(>pre){flex:1 1 100%;min-width:0}"
        // Contents rows big enough to tap.
        // Padding, not flex: the item count floats right and flex would move it in front of the title.
        + "html.ark-devdocs.ark-nav ._sidebar ._list-item{font-size:1rem!important;line-height:1.25!important;"
        + "padding-top:12px!important;padding-bottom:12px!important;height:auto!important}"
        // DevDocs pins the folder arrow to the row's top; centre it (its 32 px box) in the taller row.
        + "html.ark-devdocs.ark-nav ._sidebar ._list-arrow{top:calc(50% - 16px)!important}"
        + "html.ark-devdocs ._page table:has(pre) .ark-empty{display:none!important}"
        // cppreference marks overload names as .t-lines and relies on a ._cppref parent the offline pages lack;
        // without this, names run together ("qsortqsort_s") in tables and See also rows.
        + "html.ark-devdocs .t-lines>span{display:block!important}"
        + "}</style><script>(function(){function f(){if(!document.querySelector('._app,devdocs-navbar'))return;"
        + "document.documentElement.classList.add('ark-devdocs');"
        // Stacked declaration tables show their empty filler cells as grey boxes; mark them so the CSS hides them.
        + "document.querySelectorAll('._page td,._page th').forEach(function(c){if(!c.textContent.trim()&&!c.querySelector('img,svg,pre'))c.classList.add('ark-empty')})}"
        + "if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',f);else f();"
        + "window.arkHasContents=function(){return document.documentElement.classList.contains('ark-devdocs')};"
        + "window.arkToggleContents=function(open){document.documentElement.classList.toggle('ark-nav',open);"
        // Opening Contents shows the current page's entry, not the top of a long list.
        + "var a=open&&document.querySelector('._sidebar .active');if(a)a.scrollIntoView({block:'center'})};})();</script>";

    private static final Pattern MIME_PARAMETER = Pattern.compile(
            ";\\s*([^\\s=;]+)\\s*=\\s*(?:\"((?:[^\"\\\\]|\\\\.)*+)\"|([^;]*))");

    static String responseCharset(String mime, String type) {
        Matcher parameter = MIME_PARAMETER.matcher(mime);
        while (parameter.find()) {
            if ("charset".equalsIgnoreCase(parameter.group(1))) {
                String charset = (parameter.group(2) != null ? parameter.group(2) : parameter.group(3)).trim();
                if (!charset.isEmpty()) return charset;
            }
        }
        return type.startsWith("text/") || type.endsWith("javascript") || type.endsWith("json") ? "utf-8" : null;
    }

    private static final String TAG_END = "(?:[^>\"']|\"[^\"]*\"|'[^']*')*+>";
    private static final String HTML_SPACE = "(?:[\\t\\n\\f\\r ]+|<!--.*?-->)*+";
    private static final Pattern HTML_START = Pattern.compile(
            "\\A((?:\\uFEFF|\\u00EF\\u00BB\\u00BF)?" + HTML_SPACE + "(?:<!doctype(?=\\s)" + TAG_END + ")?)"
                    + "(?:" + HTML_SPACE + "(?:<html(?=[\\s/>])" + TAG_END + HTML_SPACE + ")?"
                    + "<head(?=[\\s/>])" + TAG_END + ")?",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final String ASCII_PROBE = "\t\n\r !\"'-/<=>?AZaz09";

    /** True when ASCII markup has the same single-byte encoding as in US-ASCII, as in UTF-8 and the ISO-8859 family. */
    static boolean asciiCompatible(Charset charset) {
        return charset.canEncode() && java.util.Arrays.equals(ASCII_PROBE.getBytes(charset),
                ASCII_PROBE.getBytes(StandardCharsets.US_ASCII));
    }

    private static final byte[] LIGHT_LAYOUT = PHONE_LAYOUT.getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DARK_LAYOUT = (PHONE_LAYOUT + ALLOW_DARKENING).getBytes(StandardCharsets.US_ASCII);

    /** Adds PHONE_LAYOUT after the opening head tag, falling back to the end of the preamble. */
    static InputStream withPhoneLayout(byte[] html, String charsetName, boolean dark) {
        Charset charset;
        try {
            charset = Charset.forName(charsetName);
        } catch (IllegalArgumentException e) {
            return new ByteArrayInputStream(html); // Let WebView handle unsupported encodings.
        }
        if (asciiCompatible(charset)) {
            // ISO-8859-1 maps each byte to one char, so match offsets are byte offsets and the page's own bytes,
            // even malformed ones, pass through untouched. The injected markup is ASCII.
            int length = Math.min(html.length, 2048);
            int at;
            while (true) {
                Matcher opening = HTML_START.matcher(new String(html, 0, length, StandardCharsets.ISO_8859_1));
                at = opening.lookingAt() ? opening.end() : 0;
                if (length == html.length || !opening.hitEnd()) break;
                length = Math.min(length * 2, html.length);
            }
            ByteArrayInputStream before = new ByteArrayInputStream(html, 0, at);
            ByteArrayInputStream layout = new ByteArrayInputStream(dark ? DARK_LAYOUT : LIGHT_LAYOUT);
            ByteArrayInputStream after = new ByteArrayInputStream(html, at, html.length - at);
            // WebView sizes the response from available(); SequenceInputStream normally reports
            // only the first segment. The two page segments refer to the same JNI byte array.
            return new SequenceInputStream(before, new SequenceInputStream(layout, after)) {
                @Override public int available() {
                    return before.available() + layout.available() + after.available();
                }
            };
        }
        try {
            String extra = dark ? ALLOW_DARKENING : "";
            CharBuffer page = charset.newDecoder().decode(ByteBuffer.wrap(html));
            Matcher opening = HTML_START.matcher(page);
            int at = opening.lookingAt() ? opening.end() : 0;
            StringBuilder updated = new StringBuilder(page.length() + PHONE_LAYOUT.length() + extra.length());
            updated.append(page, 0, at).append(PHONE_LAYOUT).append(extra).append(page, at, page.length());
            ByteBuffer encoded = charset.newEncoder().encode(CharBuffer.wrap(updated));
            byte[] result = new byte[encoded.remaining()];
            encoded.get(result);
            return new ByteArrayInputStream(result);
        } catch (CharacterCodingException e) {
            // Malformed input in a multi-byte-unit encoding such as UTF-16: leave the bytes for WebView.
            return new ByteArrayInputStream(html);
        }
    }

    /** Lets requests and searches read the archive on several threads while close() waits for them to finish. */
    private final java.util.concurrent.locks.ReentrantReadWriteLock lock = new java.util.concurrent.locks.ReentrantReadWriteLock();
    private boolean closed;

    /** One read of the archive. */
    public interface Read<T> { T apply(Archive archive) throws Exception; }

    public ZimWebClient(Archive archive) { this.archive = archive; }

    /**
     * Runs a read of the archive on any thread, unless the archive has been closed (then returns `closed`).
     * Every use of the archive goes through here, so close() never frees it in the middle of a read.
     */
    public <T> T read(Read<T> read, T whenClosed) throws Exception {
        lock.readLock().lock();
        try { return closed ? whenClosed : read.apply(archive); }
        finally { lock.readLock().unlock(); }
    }

    /** Frees the archive's native memory and file handles once nothing is reading it. Call off the UI thread. */
    public void close() {
        lock.writeLock().lock();
        try {
            if (closed) return;
            closed = true;
            archive.dispose();
        } finally { lock.writeLock().unlock(); }
    }

    public String mainUrl() throws Exception {
        // The main entry is usually a redirect to the real front page.
        String path = read(a -> a.getMainEntry().getItem(true).getPath(), null);
        if (path == null) throw new IllegalStateException("the archive is closed");
        return "https://" + HOST + "/" + Uri.encode(path, "/");
    }

    /** Some captures index a query as part of the name; other pages only add a cache-buster. */
    static String resolveEntry(String path, String encodedQuery, String query, java.util.function.Predicate<String> exists) {
        if (encodedQuery != null) {
            String raw = path + "?" + encodedQuery;
            if (exists.test(raw)) return raw;
            String decoded = path + "?" + query;
            if (!raw.equals(decoded) && exists.test(decoded)) return decoded;
        }
        return exists.test(path) ? path : null;
    }

    private static String entryPath(Archive archive, Uri url) {
        String path = url.getPath();
        if (path == null || path.length() < 2) return null;
        return resolveEntry(path.substring(1), url.getEncodedQuery(), url.getQuery(), archive::hasEntryByPath);
    }

    String entryPath(Uri url) throws Exception {
        return read(a -> entryPath(a, url), null);
    }

    @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
        Uri u = req.getUrl();
        if (!"https".equals(u.getScheme()) || !HOST.equals(u.getHost())) return blocked();
        try {
            WebResourceResponse r = read(a -> {
                String entry = entryPath(a, u);
                if (entry == null) return null;
                Item item = a.getEntryByPath(entry).getItem(true);
                String mime = item.getMimetype();
                int semi = mime.indexOf(';');
                String type = (semi < 0 ? mime : mime.substring(0, semi)).trim().toLowerCase(Locale.ROOT);
                String charset = responseCharset(mime, type);
                Map<String, String> headers = new HashMap<>();
                headers.put("Cache-Control", "no-store");
                if ("text/html".equals(type)) {
                    byte[] data = ZimEntryData.readBuffered(item, item.getSize());
                    return new WebResourceResponse(type, charset, 200, "OK", headers,
                            withPhoneLayout(data, charset, darkPages));
                }
                long size = item.getSize();
                headers.put("Accept-Ranges", "bytes");
                for (Map.Entry<String, String> header : req.getRequestHeaders().entrySet()) {
                    if (!"Range".equalsIgnoreCase(header.getKey())) continue;
                    ByteRange range = ByteRange.parse(header.getValue(), size);
                    if (range == null) {
                        headers.put("Content-Range", "bytes */" + size);
                        return new WebResourceResponse(type, charset, 416, "Range Not Satisfiable", headers,
                                new ByteArrayInputStream(new byte[0]));
                    }
                    // Unlike the map fetch shim, native media requests retain their Range header.
                    // WebView sizes the stream with available() and applies the start offset itself.
                    headers.put("Content-Range", range.contentRange(size));
                    InputStream body = ZimEntryData.openPrefix(item, range.end + 1);
                    return new WebResourceResponse(type, charset, 206, "Partial Content", headers, body);
                }
                return new WebResourceResponse(type, charset, 200, "OK", headers, ZimEntryData.open(item));
            }, null);
            return r == null ? notFound() : r;
        } catch (ZimEntryData.TooLargeException e) {
            return new WebResourceResponse("text/plain", "utf-8", 413, "Content Too Large", null,
                    new ByteArrayInputStream(e.getMessage().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return notFound();
        }
    }

    @Override public void onPageFinished(WebView view, String url) {
        if (onPageFinished != null) onPageFinished.run();
    }

    @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
        // Stay inside the archive; ignore links to anywhere else.
        if (!HOST.equals(req.getUrl().getHost())) return true;
        if (onPdf != null) {
            try {
                String p = read(a -> {
                    String path = entryPath(a, req.getUrl());
                    return path != null && isPdf(a, path) ? path : null;
                }, null);
                if (p != null) {
                    onPdf.accept(p);
                    return true;
                }
            } catch (Exception ignored) {}
        }
        return false;
    }

    /** True when the archive holds `path` and it is a PDF (the WebView can't show those). */
    static boolean isPdf(Archive a, String path) throws Exception {
        return a.hasEntryByPath(path) && a.getEntryByPath(path).getItem(true).getMimetype().startsWith("application/pdf");
    }

    private static WebResourceResponse blocked() {
        return new WebResourceResponse("text/plain", "utf-8", 403, "Offline", null, new ByteArrayInputStream(new byte[0]));
    }

    private static WebResourceResponse notFound() {
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, new ByteArrayInputStream(new byte[0]));
    }
}
