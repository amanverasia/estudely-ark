package cc.esdy.ark;

import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;

/** Read only the displayed local document, without a JavaScript interface or changing the DOM. */
final class VoiceArticle {
    private static final int BATCH = 32 * 1024;
    private static final int LIMIT = ZimEntryData.MAX_BUFFER_BYTES;
    private final WebView web;
    private final String url;
    private final VoicePlayer.Request request;
    private final String key = JSONObject.quote("arkVoice_" + UUID.randomUUID());
    private StringBuilder page = new StringBuilder();

    VoiceArticle(WebView web, String url, VoicePlayer.Request request) {
        this.web = web;
        this.url = url;
        this.request = request;
    }

    // Take one snapshot, then bring it across in bounded results. Reading innerText repeatedly
    // would relayout long pages and mix different versions of a dynamically rendered article.
    private static final String SNAPSHOT = """
            const root = document.querySelector('main,[role="main"],#mw-content-text,._page') ||
                         document.querySelector('article') || document.body;
            const skip = 'nav,aside,footer,script,style,noscript,template,iframe,svg,canvas,audio,video,' +
                'form,input,button,select,textarea,[hidden],[aria-hidden="true"],[role="navigation"],' +
                '[role="textbox"],[contenteditable]:not([contenteditable="false"]),._sidebar,.mw-editsection';
            if (!root || root.closest(skip) || root.isContentEditable) return null;
            for (let el = root; el; el = el.parentElement) {
                const style = getComputedStyle(el);
                if (style.display === 'none' || style.visibility === 'hidden') return null;
            }
            const owner = root.closest('[lang]'), lang = owner ? owner.lang : '';
            const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_ELEMENT, {
                acceptNode(n) {
                    if (n.nodeType === 3) return NodeFilter.FILTER_ACCEPT;
                    if (n.matches(skip)) return NodeFilter.FILTER_REJECT;
                    const style = getComputedStyle(n);
                    if (style.display === 'none' || style.visibility === 'hidden') return NodeFilter.FILTER_REJECT;
                    return n.tagName === 'BR' ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_SKIP;
                }
            });
            const parts = [];
            let node, last, size = 0;
            while ((node = walker.nextNode())) {
                if (node.nodeType !== 3) { last = null; continue; }
                const block = node.parentElement.closest('p,div,li,td,th,h1,h2,h3,h4,h5,h6,pre,section,blockquote,dd,dt') || root;
                let s = node.data.replace(/\\s+/g, ' ');
                if (block !== last) {
                    if (s === ' ') continue;
                    s = '\\n' + s;
                    last = block;
                }
                if ((size += s.length) > limit) return [-1];
                parts.push(s);
            }
            document[key] = {text:parts.join(''), lang:(lang || '').slice(0, 64)};
            """;

    void load() {
        if (!request.active()) return;
        if (!url.equals(web.getUrl())) { request.error(R.string.voice_no_text); return; }
        String script = "(function(){if(location.href!==" + JSONObject.quote(url) + ")return null;"
                + "const key=" + key + ",limit=" + LIMIT + ",offset=" + page.length() + ";"
                + (page.length() == 0 ? SNAPSHOT : "")
                + "const data=document[key];if(!data)return null;"
                + "const part=data.text.slice(offset,offset+" + BATCH + ");"
                + "if(offset+part.length>=data.text.length)delete document[key];"
                + "return [data.text.length,data.lang,part];})()";
        web.evaluateJavascript(script.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029"), this::append);
    }

    private void append(String result) {
        if (!request.active()) return;
        if (url.equals(web.getUrl()) && result != null) {
            try {
                JSONArray batch = new JSONArray(result);
                int length = batch.getInt(0);
                if (length < 0 || length > LIMIT) { request.error(R.string.voice_too_long); return; }
                String part = batch.getString(2);
                if (!part.isEmpty() && part.length() <= BATCH && page.length() + part.length() <= length) {
                    page.append(part);
                    if (page.length() < length) load();
                    else {
                        String text = page.toString();
                        page = null;
                        request.read(batch.getString(1), text);
                    }
                    return;
                }
            } catch (JSONException ignored) { /* Missing or replaced document. */ }
        }
        request.error(R.string.voice_no_text);
    }

    void close() {
        // The last batch deletes its own snapshot. Also clean up after Stop during extraction.
        if (page != null) web.evaluateJavascript("delete document[" + key + "]", null);
    }
}
