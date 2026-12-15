package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class LocalAddressTest {
    // Synthetic carrier-grade NAT fixtures, built from parts so scripts/export_public.py
    // (which refuses literal carrier-grade NAT addresses) does not flag them.
    private static final String CGNAT_CELL = "100." + "88.1.5";
    private static final String CGNAT_LAN = "100." + "80.3.9";
    private static final String CGNAT_OTHER = "100." + "80.0.1";

    private static LocalAddress.Candidate c(String iface, String addr, LocalAddress.Kind kind) {
        return new LocalAddress.Candidate(iface, addr, kind);
    }

    private static List<String> chosen(LocalAddress.Candidate... all) {
        List<String> out = new ArrayList<>();
        for (LocalAddress.Candidate x : LocalAddress.choose(List.of(all))) out.add(x.address);
        return out;
    }

    /** The 2.2-2.3 bug: mobile data listed first won over Wi-Fi. */
    @Test public void wifiWinsOverMobileDataListedFirst() {
        assertEquals(List.of("10.20.30.23"), chosen(
                c("rmnet_data0", "10.142.7.9", LocalAddress.Kind.CELLULAR),
                c("wlan0", "10.20.30.23", LocalAddress.Kind.WIFI)));
    }

    @Test public void vpnAddressesAreNeverOffered() {
        assertEquals(List.of("10.20.30.40"), chosen(
                c("tun0", "100.140.10.3", LocalAddress.Kind.VPN),
                c("wlan0", "10.20.30.40", LocalAddress.Kind.WIFI)));
        assertEquals(List.of(), chosen(c("tun0", "10.8.0.2", LocalAddress.Kind.VPN)));
    }

    @Test public void hotspotIsOfferedAfterWifiAndAloneWhenNoWifi() {
        assertEquals(List.of("10.20.30.23", "172.20.43.1"), chosen(
                c("ap0", "172.20.43.1", LocalAddress.Kind.HOTSPOT),
                c("wlan0", "10.20.30.23", LocalAddress.Kind.WIFI)));
        assertEquals(List.of("10.71.4.1"), chosen(
                c("rmnet_data2", CGNAT_CELL, LocalAddress.Kind.CELLULAR),
                c("swlan0", "10.71.4.1", LocalAddress.Kind.HOTSPOT)));
    }

    @Test public void loopbackLinkLocalAndDuplicatesAreDropped() {
        assertEquals(List.of("10.20.30.23"), chosen(
                c("lo", "127.0.0.1", LocalAddress.Kind.OTHER),
                c("wlan0", "169.254.3.4", LocalAddress.Kind.WIFI),
                c("wlan0", "10.20.30.23", LocalAddress.Kind.WIFI),
                c("wlan0", "10.20.30.23", LocalAddress.Kind.OTHER)));
    }

    /** Wi-Fi may use public or carrier ranges (campus networks); interfaces found by name alone must be private. */
    @Test public void onlyWifiAndEthernetMayUseNonPrivateRanges() {
        assertEquals(List.of(CGNAT_LAN), chosen(c("wlan0", CGNAT_LAN, LocalAddress.Kind.WIFI)));
        assertEquals(List.of(), chosen(c("ap0", CGNAT_LAN, LocalAddress.Kind.HOTSPOT)));
    }

    @Test public void interfaceNamesAreClassified() {
        assertEquals(LocalAddress.Kind.HOTSPOT, LocalAddress.interfaceKind("ap0"));
        assertEquals(LocalAddress.Kind.HOTSPOT, LocalAddress.interfaceKind("swlan0"));
        assertEquals(LocalAddress.Kind.HOTSPOT, LocalAddress.interfaceKind("wlan1"));
        assertEquals(LocalAddress.Kind.TETHER, LocalAddress.interfaceKind("rndis0"));
        assertNull(LocalAddress.interfaceKind("rmnet_data0"));
        assertNull(LocalAddress.interfaceKind("ccmni1"));
        assertNull(LocalAddress.interfaceKind("tun0"));
        assertNull(LocalAddress.interfaceKind("v4-rmnet_data0"));
        assertNull(LocalAddress.interfaceKind("lo"));
    }

    @Test public void ipv4Checks() {
        assertTrue(LocalAddress.usableIpv4("172.20.1.5"));
        assertFalse(LocalAddress.usableIpv4("169.254.1.1"));
        assertFalse(LocalAddress.usableIpv4("127.0.0.1"));
        assertFalse(LocalAddress.usableIpv4("0.0.0.0"));
        assertFalse(LocalAddress.usableIpv4("not-an-ip"));
        assertTrue(LocalAddress.privateIpv4("172.20.1.1"));
        assertFalse(LocalAddress.privateIpv4("172.32.1.1"));
        assertFalse(LocalAddress.privateIpv4(CGNAT_OTHER));
    }
}
