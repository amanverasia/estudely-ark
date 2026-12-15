package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DownloadNetworkTest {
    @Test public void wifiOnlyRespectsTheCostOfTheActualVpnRoute() {
        DownloadNetwork metered = DownloadNetwork.classify(true, false, false, true);
        assertEquals(DownloadNetwork.METERED_VPN, metered);
        assertFalse(metered.allows(false));
        assertTrue(metered.allows(true));
        assertTrue(DownloadNetwork.classify(true, true, false, true).allows(false));
        assertFalse(DownloadNetwork.classify(true, true, true, true).allows(false));
    }

    @Test public void cellularNeedsOptInAndOfflineAlwaysWaits() {
        assertFalse(DownloadNetwork.classify(true, true, true, false).allows(false));
        assertTrue(DownloadNetwork.classify(true, false, true, false).allows(true));
        assertFalse(DownloadNetwork.classify(false, true, false, false).allows(true));
        assertFalse(DownloadNetwork.classify(true, false, false, false).allows(false));
    }
}
