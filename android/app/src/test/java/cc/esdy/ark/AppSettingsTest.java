package cc.esdy.ark;

import static org.junit.Assert.*;

import org.junit.Test;

public class AppSettingsTest {
    @Test public void chargingWindowsCoverTheDayWithoutOverlapOrGaps() {
        for (int hour = 0; hour < 24; hour++) {
            assertTrue(AppSettings.inSeedWindow(0, hour));
            assertNotEquals(AppSettings.inSeedWindow(1, hour), AppSettings.inSeedWindow(2, hour));
        }
        assertTrue(AppSettings.inSeedWindow(1, 22));
        assertTrue(AppSettings.inSeedWindow(1, 5));
        assertTrue(AppSettings.inSeedWindow(2, 6));
        assertTrue(AppSettings.inSeedWindow(2, 21));
        assertFalse(AppSettings.inSeedWindow(-1, 12));
    }

    @Test public void portMayBeAutomaticOrAnUnprivilegedTcpPort() {
        for (int port : new int[]{0, 1024, 8080, 65535}) assertTrue(AppSettings.validPort(port));
        for (int port : new int[]{-1, 1, 443, 1023, 65536}) assertFalse(AppSettings.validPort(port));
    }
}
