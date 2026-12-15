package cc.esdy.ark;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Chooses the addresses another phone on the same Wi-Fi (or on this phone's hotspot) can reach.
 * Pure logic so it can be unit-tested; {@link PackServerService} collects the candidates from Android.
 *
 * Android lists networks in no particular order, so taking the first IPv4 address (as 2.2-2.3 did) often
 * showed the mobile-data or VPN address. The phone's own hotspot is not a ConnectivityManager network at all,
 * so it is found by interface name instead.
 */
final class LocalAddress {
    private LocalAddress() {}

    /** What kind of link an address belongs to; the order is the preference order. */
    enum Kind {
        WIFI(R.string.link_wifi), ETHERNET(R.string.link_ethernet), HOTSPOT(R.string.link_hotspot),
        TETHER(R.string.link_tether), OTHER(R.string.link_other), CELLULAR(R.string.link_cellular), VPN(R.string.link_vpn);

        final int label;
        Kind(int label) { this.label = label; }
        boolean reachable() { return this != CELLULAR && this != VPN; }
    }

    static final class Candidate {
        final String iface, address;
        final Kind kind;
        Candidate(String iface, String address, Kind kind) { this.iface = iface; this.address = address; this.kind = kind; }
        @Override public String toString() { return kind + ":" + iface + ":" + address; }
    }

    /** Interfaces that are mobile data, VPNs or Android internals, never reachable from another phone. */
    private static final String[] NEVER = {"rmnet", "ccmni", "rev_rmnet", "pdp", "seth", "clat", "v4-", "tun", "ppp",
            "wg", "ipsec", "dummy", "ifb", "sit", "ip6tnl", "lo"};
    /** Interfaces Android uses for its own Wi-Fi hotspot (varies by maker and version). */
    private static final String[] HOTSPOT = {"ap", "swlan", "softap", "wlan1", "wlan2", "wigig"};
    private static final String[] TETHER = {"rndis", "usb", "ncm", "bt-pan", "bnep"};

    /**
     * Kind of an interface found only by enumerating interfaces (not a ConnectivityManager network): the hotspot,
     * tethering, or something unknown. Returns null for interfaces that must never be offered.
     */
    static Kind interfaceKind(String iface) {
        String n = iface == null ? "" : iface.toLowerCase(Locale.ROOT);
        for (String p : NEVER) if (n.startsWith(p)) return null;
        for (String p : HOTSPOT) if (n.startsWith(p)) return Kind.HOTSPOT;
        for (String p : TETHER) if (n.startsWith(p)) return Kind.TETHER;
        return Kind.OTHER;
    }

    /** True for an IPv4 address another device on a LAN can use: not loopback, link-local, unspecified or multicast. */
    static boolean usableIpv4(String a) {
        int[] o = octets(a);
        if (o == null) return false;
        if (o[0] == 0 || o[0] == 127 || o[0] >= 224) return false;
        return !(o[0] == 169 && o[1] == 254);
    }

    /** RFC 1918 private ranges; interfaces found by name alone must use one of these. */
    static boolean privateIpv4(String a) {
        int[] o = octets(a);
        if (o == null) return false;
        return o[0] == 10 || (o[0] == 172 && o[1] >= 16 && o[1] <= 31) || (o[0] == 192 && o[1] == 168);
    }

    /** Reachable addresses, best first, without duplicates. */
    static List<Candidate> choose(List<Candidate> all) {
        List<Candidate> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        List<Candidate> sorted = new ArrayList<>(all);
        sorted.sort(Comparator.comparingInt(c -> c.kind.ordinal()));
        for (Candidate c : sorted) {
            if (!c.kind.reachable() || !usableIpv4(c.address)) continue;
            if (c.kind != Kind.WIFI && c.kind != Kind.ETHERNET && !privateIpv4(c.address)) continue;
            if (seen.add(c.address)) out.add(c);
        }
        return out;
    }

    private static int[] octets(String a) {
        if (a == null) return null;
        String[] p = a.split("\\.");
        if (p.length != 4) return null;
        int[] o = new int[4];
        try {
            for (int i = 0; i < 4; i++) {
                o[i] = Integer.parseInt(p[i]);
                if (o[i] < 0 || o[i] > 255) return null;
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return o;
    }
}
