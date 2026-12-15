package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.client.result.ResultParser;
import com.google.zxing.client.result.WifiParsedResult;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import org.junit.Test;

import java.nio.ByteBuffer;

public class ShareQrTest {
    private static final String LAN = "estudely-ark://share?v=1&ip=172.24.0.1&port=8080&code=9BC17X";
    private static final String SSID = "आर्क +&;\"\\,:";
    private static final String PSK = "a &psk=2+%;,\\:\"#";

    @Test public void sameWifiNeedsNoCredentials() {
        assertEquals(LAN, ShareQr.encode("172.24.0.1", 8080, "9BC17X", null, null));
        ShareQr qr = ShareQr.parse(LAN);
        assertNotNull(qr);
        assertEquals("172.24.0.1", qr.host);
        assertEquals(8080, qr.port);
        assertEquals("9BC17X", qr.code);
        assertNull(qr.ssid);
        assertNull(qr.password);
    }

    @Test public void rejectsNonLocalDestinationsAndAmbiguousAddresses() {
        for (String host : new String[]{"", "127.0.0.1", "169.254.2.3", "172.32.1.2", "8.8.8.8", "0.0.0.0",
                "10.1.2.256", "10.01.2.3", "10.+1.2.3", "10.1.2.3.", "10.1", "10.0.1.3@other", "10.1.2.3:80",
                "10.1.2.3/path", "10.1.2.3%23", "phone.local", "[::1]", "localhost", "10.1.2.3\n"}) {
            assertNull(host, ShareQr.parse(LAN.replace("172.24.0.1", host)));
            assertNull(host, ShareQr.encode(host, 8080, "9BC17X", null, null));
        }
    }

    @Test public void rejectsUnknownDuplicateMissingAndMalformedFields() {
        assertNull(ShareQr.parse(null));
        assertNull(ShareQr.parse(LAN.replace("estudely-ark", "https")));
        assertNull(ShareQr.parse(LAN.replace("v=1", "v=2")));
        assertNull(ShareQr.parse(LAN.replace("v=1&", "")));
        for (String port : new String[]{"0", "-1", "+80", "080", "65536", "1234567890123", ""})
            assertNull(port, ShareQr.parse(LAN.replace("8080", port)));
        for (String code : new String[]{"", "ABC12", "ABC1234", "abc123", "IIIIII", "AB\u0000XYZ", "ABC12#"})
            assertNull(code, ShareQr.parse(LAN.replace("9BC17X", code)));
        for (String suffix : new String[]{"&", "#", "&v=1", "&ip=10.2.3.4", "&code=ABC123", "&url=other",
                "&ssid=a", "&psk=abcdefgh", "&ssid=&psk=abcdefgh", "&ssid=foo&psk=a",
                "&ssid=x&ssid=y&psk=abcdefgh", "&ssid=x%00&psk=abcdefgh", "&ssid=%&psk=abcdefgh",
                "&ssid=%FF&psk=abcdefgh", "&ssid=x&psk=abcdefg%0A", "&ssid=a&psk=" + "x".repeat(512)})
            assertNull(suffix, ShareQr.parse(LAN + suffix));
    }

    @Test public void limitsAreUtf8BytesForSsidAndPrintableAsciiForWpa() {
        String maxSsid = "अ".repeat(10) + "xy";
        String maxPassword = "X".repeat(63);
        String text = ShareQr.encode("10.0.1.2", 65535, "ABC123", maxSsid, maxPassword);
        assertEquals(maxSsid, ShareQr.parse(text).ssid);
        assertEquals(maxPassword, ShareQr.parse(text).password);
        assertNull(ShareQr.wifi(maxSsid + "z", maxPassword));
        assertNull(ShareQr.wifi("bad\ud800", maxPassword));
        assertNull(ShareQr.wifi("a\u202eabc", maxPassword));
        assertNull(ShareQr.wifi(SSID, maxPassword + "x"));
        assertNull(ShareQr.wifi(SSID, "1234567"));
        assertNull(ShareQr.wifi(SSID, "1234567é"));
        assertNull(ShareQr.encode("10.0.1.2", 8080, "ABC123", null, PSK));
        assertNull(ShareQr.encode("10.0.1.2", 8080, "ABC123", SSID, null));
    }

    @Test public void standardWifiQrCanBeReadWithoutArk() throws Exception {
        String payload = ShareQr.wifi(SSID, PSK);
        assertTrue(payload.startsWith("WIFI:T:WPA;S:"));
        int side = 400;
        int[] pixels = ShareQr.rgb(payload, side);
        Result result = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(
                new RGBLuminanceSource(side, side, pixels))));
        WifiParsedResult wifi = (WifiParsedResult) ResultParser.parseResult(result);
        assertEquals("WPA", wifi.getNetworkEncryption());
        assertEquals(SSID, wifi.getSsid());
        assertEquals(PSK, wifi.getPassword());
        assertNull(ShareQr.parse(result.getText()));
    }

    @Test public void cameraReadsRotatedInvitationWithPaddedRowsAndThenADifferentFrame() {
        String invitation = ShareQr.encode("172.24.0.1", 8080, "9BC17X", SSID, PSK);
        int side = 450, width = 640, height = 480, stride = 672, offset = 7;
        int[] colors = ShareQr.rgb(invitation, side);
        assertEquals(0xffffffff, colors[0]);
        ByteBuffer frame = ByteBuffer.allocateDirect(offset + (height - 1) * stride + width);
        frame.position(offset);
        QrFrame camera = new QrFrame();
        assertNull(camera.decode(frame, width, height, stride));
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                int color = colors[(side - 1 - x) * side + y]; // camera sensor rotated by a quarter turn
                frame.put(offset + (y + 15) * stride + x + 95, (byte) (color == 0xff000000 ? 24 : 220));
            }
        }
        String scanned = camera.decode(frame.asReadOnlyBuffer(), width, height, stride);
        assertEquals(invitation, scanned);
        ShareQr qr = ShareQr.parse(scanned);
        assertNotNull(qr);
        assertEquals(SSID, qr.ssid);
        assertEquals(PSK, qr.password);
        assertEquals("9BC17X", qr.code);
        assertNull(camera.decode(frame, width, height, width - 1));
        frame.limit(frame.limit() - 1);
        assertNull(camera.decode(frame, width, height, stride));
    }
}
