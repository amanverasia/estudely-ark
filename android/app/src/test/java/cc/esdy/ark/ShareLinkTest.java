package cc.esdy.ark;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;

import org.junit.Test;

public class ShareLinkTest {
    @Test public void matchesOnlyADirectPeerAndRespectsNonOctetMasks() throws Exception {
        InetAddress local = InetAddress.getByAddress(new byte[]{10, 8, 7, 34});
        assertTrue(ShareLink.onLink("10.8.7.33", local, 27));
        assertTrue(ShareLink.onLink("10.8.7.62", local, 27));
        assertFalse(ShareLink.onLink("10.8.7.34", local, 27)); // self
        assertFalse(ShareLink.onLink("10.8.7.32", local, 27)); // network
        assertFalse(ShareLink.onLink("10.8.7.63", local, 27)); // broadcast
        assertFalse(ShareLink.onLink("10.8.7.65", local, 27)); // different subnet
        assertFalse(ShareLink.onLink("10.8.7.033", local, 27));
        assertFalse(ShareLink.onLink("10.8.7.33.", local, 27));
        assertFalse(ShareLink.onLink("10.8.7.33", local, 0));
        assertFalse(ShareLink.onLink("10.8.7.33", local, 32));
        assertFalse(ShareLink.onLink("10.8.7.33", InetAddress.getByAddress(new byte[16]), 64));
    }

    @Test public void detectsSavedLegacySsidInQuotedOrHexRepresentation() {
        assertTrue(ShareLink.sameSsid("\"Ark\"", "Ark"));
        assertTrue(ShareLink.sameSsid("41726B", "Ark"));
        assertTrue(ShareLink.sameSsid("e0a485", "अ"));
        assertTrue(ShareLink.sameSsid("\"A\"rk\"", "A\"rk"));
        assertFalse(ShareLink.sameSsid("41726x", "Ark"));
        assertFalse(ShareLink.sameSsid("\"ark\"", "Ark"));
        assertFalse(ShareLink.sameSsid(null, "Ark"));
    }
}
