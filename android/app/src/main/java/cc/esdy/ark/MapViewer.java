package cc.esdy.ark;

/** In-memory adaptation of the signed v1 viewer. No Android object is exposed to JavaScript. */
final class MapViewer {
    private MapViewer() {}

    // v1 keeps `map` and the search pin inside setupSearch. Add controls in that closure, not by
    // navigating to a hash containing coordinates. The only page-to-app data is a requested centre.
    private static final String CONTROLS = """
        var gpsPin = null, startPin = null;
        function pin(lat, lon, color) {
          return new maplibregl.Marker({color: color}).setLngLat([lon, lat]).addTo(map);
        }
        function clearSearch() {
          clearTimeout(timer);
          q.blur(); q.value = ''; status.textContent = '';
          list.innerHTML = ''; shown = []; sel = -1;
          if (marker) { marker.remove(); marker = null; }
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
        // Don't let the desktop URL hash record a GPS fix. DOM storage is disabled on this WebView.
        return html.replace("hash: true", "hash: false, locale: arkText.locale")
                .replace("</head>", STYLE + "<script>var arkText=" + labelsJson.replace("<", "\\u003c")
                        + ";" + LABELS + "</script></head>")
                .replace("function go(p) {", CONTROLS + "function go(p) { q.blur();")
                .replace("map.flyTo({", "map.jumpTo({")
                .replace("p.kind, p.st", "arkText.kinds[p.kind] || p.kind, p.st")
                .replace("'Loading place names...'", "arkText.loading")
                .replace("'No place found.'", "arkText.none")
                .replace("'Place search unavailable: ' + e.message", "arkText.searchError")
                .replace("'Could not load maps.json: ' + e", "arkText.mapError")
                .replace("(e.error && e.error.message) || 'map error'", "arkText.mapError");
    }
}
