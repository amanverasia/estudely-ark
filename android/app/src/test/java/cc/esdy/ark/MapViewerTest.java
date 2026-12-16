package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Assume;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

public class MapViewerTest {
    // The signed v1 script ends with setupSearch. Keep its boundaries and eager focus handler here.
    private static final String V1 = """
            <head></head>
            <script>
            (function () {
              var map = new maplibregl.Map({hash: true});
              setupSearch(map);
              function setupSearch(map) {
                var q = document.getElementById('q');
                function load() { return fetch('places.tsv').then(function (r) { return r.text(); }); }
                q.addEventListener('focus', function () { load(); });
              }
            })();
            </script>
            """;

    @Test public void replacesTheLegacyLoaderAndKeepsLabelsAndCoordinatesOutOfMarkupAndUrls() {
        String page = MapViewer.adapt(V1, "{\"hint\":\"</script>\"}");
        assertFalse(page.contains("addEventListener('focus'"));
        assertFalse(page.contains("r.text()"));
        assertTrue(page.contains("\"hint\":\"\\u003c/script>\""));
        assertTrue(page.contains("hash: false, locale: arkText.locale"));
        assertFalse(page.contains("localStorage"));
        assertTrue(page.contains("window.arkMap"));
    }

    @Test public void searchesOnlyOnDemandAndInvalidatesSelectionsAndLateReplies() throws Exception {
        String page = MapViewer.adapt(V1, "{}");
        String script = page.substring(page.lastIndexOf("<script>") + "<script>".length(), page.lastIndexOf("</script>"));
        // Run the generated page and worker in separate JS contexts. Deliver replies by hand so an
        // input change, Enter, or a native map move can land before the next result, without sleeps.
        String check = """
            const assert = require('assert').strict;
            const window = {}, arkText = { kinds: {town:'नगर'}, loading:'loading', none:'none' };
            const q = { addEventListener(k, fn) { this[k] = fn; }, blur() {} }, status = {};
            const results = { set innerHTML(v) { this.rows = []; }, appendChild(li) { this.rows.push(li); } };
            const document = { getElementById: id => ({q, status, results})[id],
              createElement: () => ({ firstChild: {}, lastChild: {} }) };
            const moves = [], replies = [];
            const maplibregl = {
              Map: class { on() {} jumpTo(p) { moves.push(p.center); } },
              Marker: class { setLngLat() { return this; } addTo() { return this; } remove() {} }
            };
            let reads = 0, timer;
            const setTimeout = fn => timer = fn, clearTimeout = () => timer = null;
            const fetch = async path => {
              assert.equal(path, 'places.tsv'); reads++;
              const rows = ['New Delhi','Delhi Gate','Délhi','Mumbai','दिल्ली'].map(n => n+'\\t28\\t77\\tIN\\ttown\\t10');
              return {ok:true, arrayBuffer: () => new TextEncoder().encode(rows.join('\\n')).buffer};
            };
            class Blob { constructor(parts) { this.source = parts.join(''); } }
            const URL = { createObjectURL: blob => blob.source, revokeObjectURL() {} };
            class Worker {
              constructor(source) {
                this.self = {postMessage: data => replies.push(() => this.onmessage({data}))};
                require('vm').runInNewContext(source, {self: this.self, TextDecoder});
              }
              postMessage(data, transfer) {
                if (data.buffer) assert.equal(transfer[0], data.buffer);
                this.self.onmessage({data});
              }
            }
            """ + script + """
            function input(value) { q.value = value; q.input(); }
            function press(key) { q.keydown({key, preventDefault() {}}); }
            if (q.focus) q.focus();
            input(' D! '); if (timer) timer();
            input('delhi'); assert.equal(reads, 0); timer();
            setImmediate(() => {
              replies.shift()();
              assert.deepEqual(results.rows.map(li => li.firstChild.textContent), ['Délhi','Delhi Gate','New Delhi']);
              const old = results.rows[0];
              assert.equal(old.lastChild.textContent, 'नगर, IN');
              input('Mumbai'); press('Enter'); old.onclick();
              assert.deepEqual(moves, []);
              assert.equal(results.rows.length, 0);
              timer(); input('दिल्ली'); timer();
              replies.shift()();
              assert.equal(results.rows.length, 0);
              replies.shift()();
              assert.equal(results.rows[0].firstChild.textContent, 'दिल्ली');
              press('Enter');
              input('delhi'); timer(); window.arkMap.show(19, 73, 11, true); replies.shift()();
              assert.deepEqual(moves, [[77,28],[73,19]]);
              assert.equal(results.rows.length, 0);
              assert.equal(q.value, ''); assert.equal(status.textContent, '');
              assert.equal(reads, 1);
            });
            """;
        Process node;
        try {
            node = new ProcessBuilder("node", "-").redirectErrorStream(true).start();
        } catch (IOException e) {
            Assume.assumeNoException("Node.js is not available", e);
            return;
        }
        try (var in = node.getOutputStream()) { in.write(check.getBytes(StandardCharsets.UTF_8)); }
        String output = new String(node.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(output, 0, node.waitFor());
    }
}
