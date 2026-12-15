package cc.esdy.ark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

public class MapPlacesTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();
    private static final MapPoint DELHI = new MapPoint(28.6214, 77.2148, 10);
    private static final MapPoint MUMBAI = new MapPoint(19.0728, 72.8826, 11);

    @Test public void distanceIsStraightLineInMetresIncludingAcrossDateLine() {
        assertEquals(0, DELHI.metresTo(DELHI), 0);
        assertEquals(1_149_227, DELHI.metresTo(MUMBAI), 1);
        assertEquals(DELHI.metresTo(MUMBAI), MUMBAI.metresTo(DELHI), .001);
        assertEquals(22_239, new MapPoint(0, 179.9, 1).metresTo(new MapPoint(0, -179.9, 1)), 1);
    }

    @Test public void rejectsOldOrImpossibleFixesAndAgesTheOriginalMeasurement() {
        long now = 100_000_000_000L;
        MapPoint.Fix fix = MapPoint.Fix.recent(28.6, 77.2, 4.5f, now - 3_000_000_000L, now);
        assertNotNull(fix);
        assertTrue(fix.point.inExtract());
        assertEquals(4.5f, fix.accuracy, 0);
        assertEquals(3, fix.ageSeconds(now));
        assertEquals(65, fix.ageSeconds(now + 62_000_000_000L));
        assertNull(MapPoint.Fix.recent(28, 77, 10, now - 30_000_000_001L, now));
        assertNull(MapPoint.Fix.recent(28, 77, 10, now + 1, now));
        assertNull(MapPoint.Fix.recent(28, 77, 0, now, now));
        assertNull(MapPoint.Fix.recent(28, 77, Float.NaN, now, now));
        assertNull(MapPoint.Fix.recent(Double.NaN, 77, 5, now, now));
        assertNull(MapPoint.Fix.recent(28, 181, 5, now, now));
        assertFalse(MapPoint.Fix.recent(40, 77, 5, now, now).point.inExtract());
    }

    @Test public void nearbyUsesV1KindsAndDistanceRatherThanGlobalPopulationRank() throws Exception {
        String rows = """
                Mumbai\t19.0728\t72.8826\tMaharashtra\tstate capital\t11
                New Delhi\t28.6214\t77.2148\tDelhi\tcapital\t10
                Out of range\t28.6214\t79\tDelhi\thospital\t16
                Farther\t28.82\t77.2148\tDelhi\thospital\t16
                Halt\t28.6300\t77.22\tDelhi\trailway stop\t16
                Bus\t28.6200\t77.2148\tDelhi\tbus station\t16
                अस्पताल\t28.6215\t77.2148\tDelhi\thospital\t16
                Clinic\t28.6214\t77.2148\t\tclinic\t16
                Village\t28.6216\t77.2148\t\tvillage\t15
                Place\t28.6217\t77.2148\t\tplace\t14
                Old centre\t28.63\t77.22\t\tdistrict HQ\t12
                Town\t28.7\t77.21\t\ttown\t13
                Not a hospital\t28.6214\t77.2148\tDelhi\tarea\t15
                Broken\tNaN\t77.2\tDelhi\thospital\t16
                Invalid zoom\t28.61\t77.22\tDelhi\thospital\t99
                """;
        Map<NearbyPlaces.Group, List<NearbyPlaces.Result>> groups = NearbyPlaces.find(new StringReader(rows), DELHI);
        List<NearbyPlaces.Result> hospitals = groups.get(NearbyPlaces.Group.HOSPITALS);
        assertEquals(2, hospitals.size());
        assertEquals("अस्पताल", hospitals.get(0).name);
        assertEquals(11.12, hospitals.get(0).metres, .01);
        assertEquals(16, hospitals.get(0).point.zoom, 0);
        assertEquals("Delhi", hospitals.get(0).state);
        assertEquals("Bus", groups.get(NearbyPlaces.Group.STATIONS).get(0).name);
        assertEquals("Halt", groups.get(NearbyPlaces.Group.STATIONS).get(1).name);
        assertEquals(3, groups.get(NearbyPlaces.Group.TOWNS).size());
        assertEquals(3, groups.get(NearbyPlaces.Group.SETTLEMENTS).size());
        assertEquals("Clinic", groups.get(NearbyPlaces.Group.CLINICS).get(0).name);
    }

    @Test public void capsPerGroupButRetainsLaterCloserResultsAndStableTies() throws Exception {
        StringBuilder rows = new StringBuilder();
        for (int n = 10; n >= 1; n--) rows.append("Station ").append(n).append("\t28.6")
                .append(n + 20).append("\t77.2148\tDelhi\trailway station\t16\n");
        rows.append("Other\t28.621\t77.2148\tDelhi\tbus station\t16\n");
        rows.append("Town\t28.621\t77.2148\tDelhi\ttown\t13\n");
        Map<NearbyPlaces.Group, List<NearbyPlaces.Result>> groups = NearbyPlaces.find(new StringReader(rows.toString()), DELHI);
        List<NearbyPlaces.Result> stations = groups.get(NearbyPlaces.Group.STATIONS);
        assertEquals(5, stations.size());
        assertEquals("Station 1", stations.get(0).name);
        assertEquals("Other", stations.get(1).name);
        assertEquals("Station 4", stations.get(4).name);
        assertEquals("Town", groups.get(NearbyPlaces.Group.TOWNS).get(0).name);
    }

    @Test public void distinguishesNoCoverageFromUnreadableIndexAndCancelledScan() throws Exception {
        String row = "Mumbai\t19.0728\t72.8826\tMaharashtra\tstate capital\t11\n";
        assertTrue(NearbyPlaces.find(new StringReader(row), DELHI).isEmpty());
        assertThrows(IOException.class, () -> NearbyPlaces.find(new StringReader("broken\n"), DELHI));
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> NearbyPlaces.find(new StringReader(row), DELHI));
        } finally {
            Thread.interrupted();
        }
    }

    @Test public void savedPinsReopenWithoutThePackAndStaleRemovalCannotDeleteAReplacement() throws Exception {
        File privateDir = temporary.newFolder();
        SavedPlaces saved = new SavedPlaces(privateDir);
        assertTrue(saved.all().isEmpty());
        assertEquals(SavedPlaces.Change.SAVED, saved.save("घर", DELHI));
        assertEquals(SavedPlaces.Change.SAVED, saved.save("Meet", MUMBAI));
        SavedPlaces reopened = new SavedPlaces(privateDir);
        assertEquals(SavedPlaces.Change.DUPLICATE, reopened.save("meet", DELHI));
        MapPoint home = reopened.all().get("घर");
        assertEquals(DELHI.lat, home.lat, 0);
        assertEquals(DELHI.lon, home.lon, 0);
        assertEquals(DELHI.zoom, home.zoom, 0);
        assertEquals(SavedPlaces.Change.REMOVED, saved.remove("घर", home));
        assertEquals(SavedPlaces.Change.SAVED, saved.save("घर", MUMBAI));
        assertEquals(SavedPlaces.Change.CHANGED, reopened.remove("घर", home));
        assertEquals(0, reopened.all().get("घर").metresTo(MUMBAI), 0);
        assertEquals(SavedPlaces.Change.REMOVED, reopened.remove("Meet", MUMBAI));
        assertEquals(1, saved.all().size());
    }

    @Test public void invalidSaveAndCorruptStoreAreNotSilentlyOverwritten() throws Exception {
        File privateDir = temporary.newFolder();
        SavedPlaces saved = new SavedPlaces(privateDir);
        assertThrows(IllegalArgumentException.class, () -> saved.save(" \n", DELHI));
        assertThrows(IllegalArgumentException.class, () -> saved.save("a\tb", DELHI));
        assertThrows(IllegalArgumentException.class, () -> new MapPoint(28, 77, Double.POSITIVE_INFINITY));
        saved.save("Stop", DELHI);
        File[] files = privateDir.listFiles();
        assertNotNull(files);
        assertEquals(1, files.length);
        byte[] truncated = {0, 0, 0, 1, 0};
        Files.write(files[0].toPath(), truncated);
        assertThrows(IOException.class, () -> saved.save("Other", MUMBAI));
        assertArrayEquals(truncated, Files.readAllBytes(files[0].toPath()));
    }
}
