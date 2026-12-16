package cc.esdy.ark;

/** In-memory adaptation of the signed v1 viewer. No Android object is exposed to JavaScript. */
final class MapViewer {
    private MapViewer() {}

    // Port of src/mapviewer/index.html. Only the page can fetch through PackWebClient; transfer the
    // bytes to an inline worker and keep just the TSV, row offsets and normalized names there.
    private static final String PLACE_WORKER = """
        function norm(s) {
          return s.toLowerCase().normalize('NFD').replace(/[\\u0300-\\u036f]/g, '')
            .replace(/[^a-z0-9\\u0900-\\u097f ]/g, ' ').replace(/\\s+/g, ' ').trim();
        }
        function placeWorker() {
          var rows, offsets, names = [];
          function index(buffer) {
            rows = new TextDecoder().decode(buffer);
            var count = 1;
            for (var i = 0; i < rows.length; i++) if (rows[i] === '\\n') count++;
            offsets = new Uint32Array(count);
            for (var start = 0; start < rows.length;) {
              var end = rows.indexOf('\\n', start);
              if (end < 0) end = rows.length;
              if (end > start) {
                var tab = rows.indexOf('\\t', start);
                if (tab <= start || tab >= end) throw new Error('Invalid places.tsv');
                offsets[names.length] = start;
                names.push(norm(rows.slice(start, tab)));
              }
              start = end + 1;
            }
            if (!names.length) throw new Error('Empty places.tsv');
          }
          function place(i) {
            var start = offsets[i], end = rows.indexOf('\\n', start);
            var c = rows.slice(start, end < 0 ? rows.length : end).split('\\t');
            return { n: c[0], lat: +c[1], lon: +c[2], st: c[3], kind: c[4], z: +c[5] };
          }
          self.onmessage = function (event) {
            var data = event.data;
            if (data.buffer) index(data.buffer);
            var exact = [], prefix = [], word = [], key = data.key, boundary = ' ' + key;
            // Retain GeoNames importance order within each class. Only unpack the displayed rows.
            for (var i = 0; i < names.length && exact.length < 20; i++) {
              var name = names[i];
              if (name === key) exact.push(i);
              else if (prefix.length < 20 && name.startsWith(key)) prefix.push(i);
              else if (word.length < 20 && name.includes(boundary)) word.push(i);
            }
            self.postMessage({ id: data.id, matches: exact.concat(prefix, word).slice(0, 20).map(place) });
          };
        }
        """;

    // Keep the Android controls in the same closure as the search pin and pending requests.
    private static final String SEARCH = """
        function setupSearch(map) {
          var q = document.getElementById('q'), list = document.getElementById('results');
          var status = document.getElementById('status'), marker = null, sel = -1, shown = [];
          var worker = null, loading = false, request = 0, timer;
          function failed() {
            if (worker) {
              worker.onmessage = worker.onerror = null;
              worker.terminate();
            }
            worker = null; loading = false;
            if (norm(q.value).length >= 2) status.textContent = arkText.searchError;
          }
          function search() {
            var key = norm(q.value);
            if (key.length < 2 || loading) return;
            if (worker) {
              worker.postMessage({ id: request, key: key });
              return;
            }
            loading = true;
            fetch('places.tsv').then(function (r) {
              if (!r.ok) throw new Error('Missing places.tsv');
              return r.arrayBuffer();
            }).then(function (buffer) {
              loading = false;
              // Typing, clearing or a native map action may have superseded the first query.
              var key = norm(q.value);
              if (key.length < 2) return;
              clearTimeout(timer);
              var url = URL.createObjectURL(new Blob([norm.toString(), '\\n(', placeWorker.toString(), ')();'],
                { type: 'text/javascript' }));
              try { worker = new Worker(url); } finally { URL.revokeObjectURL(url); }
              worker.onerror = failed;
              worker.onmessage = function (event) {
                if (event.data.id !== request) return;
                shown = event.data.matches;
                status.textContent = shown.length ? '' : arkText.none;
                render();
              };
              worker.postMessage({ id: request, key: key, buffer: buffer }, [buffer]);
            }).catch(failed);
          }
          function render() {
            list.innerHTML = '';
            shown.forEach(function (p, i) {
              var li = document.createElement('li');
              li.innerHTML = '<span></span> <small></small>';
              li.firstChild.textContent = p.n;
              li.lastChild.textContent = [arkText.kinds[p.kind] || p.kind, p.st].filter(Boolean).join(', ');
              if (i === sel) li.className = 'sel';
              li.onclick = function () { if (shown[i] === p) go(p); };
              list.appendChild(li);
            });
          }
          function dismiss() {
            request++;
            clearTimeout(timer);
            list.innerHTML = ''; shown = []; sel = -1;
            status.textContent = '';
          }
          function go(p) {
            dismiss();
            q.blur();
            map.jumpTo({center: [p.lon, p.lat], zoom: p.z});
            if (marker) marker.remove();
            marker = pin(p.lat, p.lon, '#c01c28');
          }
          function update() {
            dismiss();
            if (!q.value && marker) { marker.remove(); marker = null; }
            if (norm(q.value).length < 2) return;
            status.textContent = arkText.loading;
            timer = setTimeout(search, 150);
          }
          q.addEventListener('input', update);
          q.addEventListener('keydown', function (e) {
            if (e.key === 'Escape') { e.preventDefault(); q.value = ''; update(); return; }
            if (!shown.length) return;
            if (e.key === 'ArrowDown') { sel = Math.min(sel + 1, shown.length - 1); render(); e.preventDefault(); }
            else if (e.key === 'ArrowUp') { sel = Math.max(sel - 1, 0); render(); e.preventDefault(); }
            else if (e.key === 'Enter') { go(shown[sel >= 0 ? sel : 0]); e.preventDefault(); }
          });

          var gpsPin = null, startPin = null;
          function pin(lat, lon, color) {
            return new maplibregl.Marker({color: color}).setLngLat([lon, lat]).addTo(map);
          }
          function clearSearch() {
            q.blur(); q.value = ''; update();
          }
          window.arkMap = {
            center: function() {
              map.stop();
              var p = map.getCenter().wrap();
              return [p.lat, p.lng, map.getZoom()];
            },
            show: function(lat, lon, z, gps) {
              clearSearch();
              map.jumpTo({center: [lon, lat], zoom: z});
              if (gps) {
                this.clearGps();
                gpsPin = pin(lat, lon, '#1859bd');
              } else marker = pin(lat, lon, '#c01c28');
            },
            clearGps: function() {
              if (gpsPin) { gpsPin.remove(); gpsPin = null; }
            },
            measure: function(lat, lon) {
              if (startPin) startPin.remove();
              startPin = arguments.length ? pin(lat, lon, '#b45010') : null;
            }
          };
          map.on('click', function(e) {
            clearSearch();
            map.jumpTo({center: e.lngLat});
          });
        }
        """;

    private static final String LABELS = """
        document.addEventListener('DOMContentLoaded', function() {
          document.documentElement.lang = arkText.lang;
          document.title = arkText.title;
          document.querySelector('#bar strong').textContent = arkText.hint;
          var q = document.getElementById('q');
          q.placeholder = arkText.search;
          q.setAttribute('aria-label', arkText.search);
          q.spellcheck = false;
          document.getElementById('status').setAttribute('role', 'status');
        });
        """;

    private static final String STYLE = """
        <style>
          #bar { max-width: calc(100% - 82px); }
          #info { display: none; }
          #q { font-size: 16px; }
          #results li { padding: 12px 4px; }
          #map:after { content: ''; position: absolute; left: 50%; top: 50%; pointer-events: none; z-index: 1;
            width: 10px; height: 10px; transform: translate(-50%, -50%); border-radius: 50%;
            border: 2px solid #142845; box-shadow: inset 0 0 0 2px white, 0 0 0 2px white; }
        </style>
        """;

    static String adapt(String html, String labelsJson) {
        // setupSearch is the final declaration in the signed v1 page's script. Replace the whole
        // function, including its focus listener, without modifying any files in the verified pack.
        int start = html.indexOf("function setupSearch(map) {");
        int end = html.indexOf("\n})();", start);
        if (start >= 0 && end > start) html = html.substring(0, start) + PLACE_WORKER + SEARCH + html.substring(end);
        // Don't let the desktop URL hash record a GPS fix. DOM storage is disabled on this WebView.
        return html.replace("hash: true", "hash: false, locale: arkText.locale")
                .replace("'Could not load maps.json: ' + e", "arkText.mapError")
                .replace("(e.error && e.error.message) || 'map error'", "arkText.mapError")
                .replace("</head>", STYLE + "<script>var arkText=" + labelsJson.replace("<", "\\u003c")
                        + ";" + LABELS + "</script></head>");
    }
}
