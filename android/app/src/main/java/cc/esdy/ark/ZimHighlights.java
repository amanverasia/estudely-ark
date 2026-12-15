package cc.esdy.ark;

import android.content.Context;
import android.graphics.Rect;
import android.view.ActionMode;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.function.Consumer;

/** Adds one action to WebView's own floating selection menu, including when it rebuilds on a drag. */
final class ZimHighlights extends ActionMode.Callback2 {
    private static final int HIGHLIGHT = View.generateViewId();
    private final ActionMode.Callback original;
    private final Consumer<ActionMode> select;

    ZimHighlights(ActionMode.Callback original, Consumer<ActionMode> select) {
        this.original = original;
        this.select = select;
    }

    @Override public boolean onCreateActionMode(ActionMode mode, Menu menu) {
        if (!original.onCreateActionMode(mode, menu)) return false;
        addAction(menu);
        return true;
    }

    @Override public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
        boolean changed = original.onPrepareActionMode(mode, menu);
        return addAction(menu) || changed;
    }

    private static boolean addAction(Menu menu) {
        if (menu.findItem(HIGHLIGHT) != null) return false;
        menu.add(Menu.NONE, HIGHLIGHT, 1, R.string.highlight).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        return true;
    }

    @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
        if (item.getItemId() != HIGHLIGHT) return original.onActionItemClicked(mode, item);
        select.accept(mode);
        return true;
    }

    @Override public void onDestroyActionMode(ActionMode mode) { original.onDestroyActionMode(mode); }

    @Override public void onGetContentRect(ActionMode mode, View view, Rect rect) {
        if (original instanceof ActionMode.Callback2 callback) callback.onGetContentRect(mode, view, rect);
        else super.onGetContentRect(mode, view, rect);
    }

    // A queued evaluation can land after a navigation. Check the actual document before reading or painting.
    private static String script(String url, String body) {
        return ("(function(){if(location.href!==" + JSONObject.quote(url) + "||!document.body)return null;"
                + body + "})()").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
    }

    static String selection(String url) {
        return script(url, "const limit=" + Highlight.MAX_LENGTH + ";" + """
                const s = window.getSelection(), focus = document.activeElement;
                if (!s || s.rangeCount !== 1 || s.isCollapsed ||
                    (focus && (focus.isContentEditable || focus.matches('input,textarea,iframe')))) return null;
                const range = s.getRangeAt(0), quote = s.toString();
                if (!document.body.contains(range.commonAncestorContainer) || quote.length > limit || !quote.trim() ||
                    quote.replace(/\\s/g, '') !== range.toString().replace(/\\s/g, '')) return null;
                const before = document.createRange();
                before.selectNodeContents(document.body);
                before.setEnd(range.startContainer, range.startOffset);
                return [before.toString().length, quote];
                """);
    }

    static boolean save(Context context, Bookmark target, String result) {
        if (result != null) {
            try {
                JSONArray pair = new JSONArray(result);
                return Bookmarks.highlight(context, target, pair.getInt(0), pair.getString(1));
            } catch (JSONException ignored) { /* No usable selection. */ }
        }
        Toast.makeText(context, R.string.highlight_unavailable, Toast.LENGTH_SHORT).show();
        return false;
    }

    static String paint(String url, List<Highlight> saved) {
        JSONArray quotes = new JSONArray();
        for (Highlight h : saved) quotes.put(new JSONArray().put(h.start).put(h.text));
        return script(url, "const quotes=" + quotes + ";" + """
                const body = document.body, css = window.CSS && CSS.highlights && window.Highlight;
                if (css) CSS.highlights.delete('ark-saved');
                else for (const mark of body.querySelectorAll('mark[data-ark-saved]')) mark.replaceWith(...mark.childNodes);
                if (!quotes.length) return;

                // A DOM range counts UTF-16 text units. Copy/selection can collapse spaces or add paragraph breaks.
                const page = body.textContent, spans = [];
                function endOf(start, quote) {
                    if (page.startsWith(quote, start)) return start + quote.length;
                    let at = start;
                    for (let i = 0; i < quote.length; i++) {
                        if (/\\s/.test(quote[i])) continue;
                        while (at < page.length && /\\s/.test(page[at])) at++;
                        if (page[at++] !== quote[i]) return -1;
                    }
                    return at;
                }
                for (const [start, quote] of quotes.sort((a,b) => a[0] - b[0])) {
                    const end = endOf(start, quote);
                    if (end <= start) continue;
                    const last = spans[spans.length - 1];
                    if (last && start <= last[1]) last[1] = Math.max(last[1], end);
                    else spans.push([start, end]);
                }

                // Keep inline links and formatting intact, even on older WebViews without CSS highlights.
                const walker = document.createTreeWalker(body, NodeFilter.SHOW_TEXT), ranges = [];
                let node, offset = 0, i = 0;
                while (i < spans.length && (node = walker.nextNode())) {
                    const next = offset + node.length;
                    while (node.length && i < spans.length && spans[i][0] < next) {
                        const [start, end] = spans[i], range = document.createRange();
                        range.setStart(node, Math.max(0, start - offset));
                        range.setEnd(node, Math.min(node.length, end - offset));
                        ranges.push(range);
                        if (end > next) break;
                        i++;
                    }
                    offset = next;
                }
                const colors = 'background-color:#ffda54;color:#251b00';
                if (css) {
                    if (!document.getElementById('ark-saved-style')) {
                        const style = document.createElement('style');
                        style.id = 'ark-saved-style';
                        style.textContent = '::highlight(ark-saved){' + colors + '}';
                        document.head.appendChild(style);
                    }
                    const highlights = new Highlight();
                    for (const range of ranges) highlights.add(range);
                    CSS.highlights.set('ark-saved', highlights);
                } else for (const range of ranges.reverse()) {
                    const mark = document.createElement('mark');
                    mark.dataset.arkSaved = '';
                    mark.style.cssText = colors;
                    range.surroundContents(mark);
                }
                """);
    }
}
