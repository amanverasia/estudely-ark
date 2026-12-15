package cc.esdy.ark;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;

/** Checks used before handing a Wi-Fi Network to the import, independent of Android callbacks. */
final class ShareLink {
    private ShareLink() {}

    /** Only canonical decimal octets, both for scanned peers and manual hotspot addresses. */
    static boolean privateHost(String host) {
        return host != null && host.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")
                && LocalAddress.privateIpv4(host);
    }

    /** A directly connected peer, not this phone, a subnet broadcast or a route via a gateway. */
    static boolean onLink(String host, InetAddress address, int prefix) {
        if (!(address instanceof Inet4Address) || prefix <= 0 || prefix >= 32 || !privateHost(host))
            return false;
        int local = 0, peer = 0;
        for (byte octet : address.getAddress()) local = (local << 8) | (octet & 255);
        for (String octet : host.split("\\.")) peer = (peer << 8) | Integer.parseInt(octet);
        int mask = -1 << (32 - prefix);
        if (local == peer || (local & mask) != (peer & mask)) return false;
        return prefix == 31 || ((peer & ~mask) != 0 && (peer & ~mask) != ~mask);
    }

    /** Legacy WifiConfiguration stores SSIDs either quoted or as unquoted hexadecimal bytes. */
    static boolean sameSsid(String saved, String ssid) {
        if (saved == null) return false;
        if (saved.equals("\"" + ssid + "\"") || saved.equals(ssid)) return true;
        byte[] bytes = ssid.getBytes(StandardCharsets.UTF_8);
        if (saved.length() != bytes.length * 2) return false;
        for (int i = 0; i < bytes.length; i++) {
            int hi = Character.digit(saved.charAt(2 * i), 16);
            int lo = Character.digit(saved.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0 || (hi * 16 + lo) != (bytes[i] & 255)) return false;
        }
        return true;
    }
}
