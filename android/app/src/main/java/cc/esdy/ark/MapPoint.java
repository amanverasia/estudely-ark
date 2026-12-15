package cc.esdy.ark;

/** MapLibre uses [longitude, latitude]; store and display points in latitude, longitude order. */
final class MapPoint {
    static final double EARTH_METRES = 6_371_008.8;
    final double lat, lon, zoom;

    MapPoint(double lat, double lon, double zoom) {
        if (!(Math.abs(lat) <= 90 && Math.abs(lon) <= 180 && zoom >= 0 && zoom <= 18))
            throw new IllegalArgumentException("Invalid map point");
        this.lat = lat;
        this.lon = lon;
        this.zoom = zoom;
    }

    /** Bounds of the v1 Protomaps extract, not a claim that every point inside has detail. */
    boolean inExtract() {
        return lat >= 6.5 && lat <= 37.1 && lon >= 68 && lon <= 97.5;
    }

    double metresTo(MapPoint other) {
        double y = Math.sin(Math.toRadians(other.lat - lat) / 2);
        double x = Math.sin(Math.toRadians(other.lon - lon) / 2);
        double a = y * y + Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(other.lat)) * x * x;
        return 2 * EARTH_METRES * Math.asin(Math.sqrt(Math.min(1, a)));
    }

    /** Only an explicit GPS request can create a fix. Age uses the same monotonic clock as Android Location. */
    static final class Fix {
        final MapPoint point;
        final float accuracy;
        private final long takenNanos;

        private Fix(MapPoint point, float accuracy, long takenNanos) {
            this.point = point;
            this.accuracy = accuracy;
            this.takenNanos = takenNanos;
        }

        static Fix recent(double lat, double lon, float accuracy, long takenNanos, long nowNanos) {
            if (takenNanos <= 0 || takenNanos > nowNanos || nowNanos - takenNanos > 30_000_000_000L
                    || !Float.isFinite(accuracy) || accuracy <= 0) return null;
            try {
                return new Fix(new MapPoint(lat, lon, 16), accuracy, takenNanos);
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }

        long ageSeconds(long nowNanos) {
            return Math.max(0, nowNanos - takenNanos) / 1_000_000_000L;
        }
    }
}
