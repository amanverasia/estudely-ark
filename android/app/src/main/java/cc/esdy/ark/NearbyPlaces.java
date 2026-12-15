package cc.esdy.ark;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One cancellable pass over the v1 GeoNames TSV. Keep only a few results per kind, even on a small phone. */
final class NearbyPlaces {
    static final int LIMIT = 5, RADIUS_KM = 100;
    private static final double LAT_BAND = Math.toDegrees(RADIUS_KM * 1000 / MapPoint.EARTH_METRES);

    // Stored labels are those emitted by scripts/make_places.py. Generic "place" is not necessarily a town.
    enum Group { HOSPITALS, CLINICS, STATIONS, TOWNS, SETTLEMENTS, AIRPORTS }
    // Order also defines the translation keys in places_kinds.
    private static final Map<String, Group> GROUPS = new LinkedHashMap<>();
    static {
        GROUPS.put("hospital", Group.HOSPITALS);
        GROUPS.put("clinic", Group.CLINICS);
        GROUPS.put("dispensary", Group.CLINICS);
        GROUPS.put("railway station", Group.STATIONS);
        GROUPS.put("railway stop", Group.STATIONS);
        GROUPS.put("bus station", Group.STATIONS);
        GROUPS.put("capital", Group.TOWNS);
        GROUPS.put("state capital", Group.TOWNS);
        GROUPS.put("district HQ", Group.TOWNS);
        GROUPS.put("town", Group.TOWNS);
        GROUPS.put("village", Group.SETTLEMENTS);
        GROUPS.put("area", Group.SETTLEMENTS);
        GROUPS.put("place", Group.SETTLEMENTS);
        GROUPS.put("airport", Group.AIRPORTS);
        GROUPS.put("airfield", Group.AIRPORTS);
    }

    static final class Result {
        final String name, state, kind;
        final MapPoint point;
        final double metres;

        private Result(String[] row, MapPoint point, double metres) {
            name = row[0];
            state = row[3];
            kind = row[4];
            this.point = point;
            this.metres = metres;
        }
    }

    private NearbyPlaces() {}

    static Map<String, String> labels(String[] translations) {
        Map<String, String> names = new LinkedHashMap<>();
        for (String kind : GROUPS.keySet()) names.put(kind, translations[names.size()]);
        return names;
    }

    static Map<Group, List<Result>> find(Reader source, MapPoint from) throws IOException {
        BufferedReader input = new BufferedReader(source, 64 * 1024);
        Map<Group, List<Result>> results = new EnumMap<>(Group.class);
        boolean readable = false;
        String line;
        while ((line = input.readLine()) != null) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int nameEnd = line.indexOf('\t'), latEnd = line.indexOf('\t', nameEnd + 1);
            if (nameEnd <= 0 || latEnd < 0) continue;
            try {
                double lat = Double.parseDouble(line.substring(nameEnd + 1, latEnd));
                // Most of the half-million rows need no other fields decoded.
                if (readable && Math.abs(lat - from.lat) > LAT_BAND) continue;
                String[] row = line.split("\t", -1);
                if (row.length != 6) continue;
                Group group = GROUPS.get(row[4]);
                if (group == null) continue;
                MapPoint point = new MapPoint(lat, Double.parseDouble(row[2]), Integer.parseInt(row[5]));
                readable = true;
                double metres = from.metresTo(point);
                if (metres > RADIUS_KM * 1000) continue;
                List<Result> hits = results.computeIfAbsent(group, ignored -> new ArrayList<>());
                int at = 0;
                // Ties retain the importance order of the signed index.
                while (at < hits.size() && hits.get(at).metres <= metres) at++;
                if (at < LIMIT) {
                    hits.add(at, new Result(row, point, metres));
                    if (hits.size() > LIMIT) hits.remove(LIMIT);
                }
            } catch (IllegalArgumentException ignored) {
                // A malformed number or out-of-range point must not become a pin.
            }
        }
        if (!readable) throw new IOException("No readable places");
        return results;
    }
}
