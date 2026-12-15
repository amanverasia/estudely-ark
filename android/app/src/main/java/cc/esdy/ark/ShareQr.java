package cc.esdy.ark;

import android.graphics.Bitmap;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

/** One local pairing invitation. Never use the scanned string directly as a URL or log it. */
final class ShareQr {
    private static final String PREFIX = "estudely-ark://share?";
    private static final int MAX_LENGTH = 512;

    final String host, code, ssid, password;
    final int port;

    private ShareQr(String host, int port, String code, String ssid, String password) {
        this.host = host;
        this.port = port;
        this.code = code;
        this.ssid = ssid;
        this.password = password;
    }

    /** A camera scan must never trigger a DNS lookup or point a pairing request at a public server. */
    private static boolean valid(String host, int port, String code, String ssid, String password) {
        return ShareLink.privateHost(host) && port > 0 && port <= 65535
                && code != null && code.matches("[0123456789ABCDEFGHJKMNPQRSTVWXYZ]{6}")
                && ((ssid == null && password == null) || validCredentials(ssid, password));
    }

    /** Android local-only hotspots use a UTF-8 SSID and a printable ASCII WPA2 passphrase. */
    static boolean validCredentials(String ssid, String password) {
        if (ssid == null || ssid.isEmpty() || ssid.length() > 32
                || !StandardCharsets.UTF_8.newEncoder().canEncode(ssid)
                || ssid.getBytes(StandardCharsets.UTF_8).length > 32) return false;
        for (int i = 0; i < ssid.length(); i++) {
            char c = ssid.charAt(i);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                    || c == '\u2028' || c == '\u2029') return false;
        }
        return password != null && password.matches("[ -~]{8,63}");
    }

    /** Returns null for an unsupported address or incomplete invitation. No session token goes in a QR. */
    static String encode(String host, int port, String code, String ssid, String password) {
        if (!valid(host, port, code, ssid, password)) return null;
        String text = PREFIX + "v=1&ip=" + host + "&port=" + port + "&code=" + code;
        return ssid == null ? text : text + "&ssid=" + escape(ssid) + "&psk=" + escape(password);
    }

    static ShareQr parse(String text) {
        if (text == null || text.length() > MAX_LENGTH || !text.startsWith(PREFIX)) return null;
        Map<String, String> fields = new HashMap<>();
        try {
            for (String field : text.substring(PREFIX.length()).split("&", -1)) {
                int eq = field.indexOf('=');
                if (eq <= 0 || eq == field.length() - 1) return null;
                String name = field.substring(0, eq);
                String raw = field.substring(eq + 1);
                if (fields.containsKey(name)) return null;
                switch (name) {
                    case "v": case "ip": case "port": case "code":
                        fields.put(name, raw);
                        break;
                    case "ssid": case "psk":
                        String value = URLDecoder.decode(raw, StandardCharsets.UTF_8.name());
                        // Also reject broken UTF-8 silently replaced by URLDecoder, and unescaped delimiters.
                        if (!escape(value).equals(raw)) return null;
                        fields.put(name, value);
                        break;
                    default: return null;
                }
            }
            String number = fields.get("port");
            if (!"1".equals(fields.get("v")) || number == null || !number.matches("[1-9][0-9]{0,4}")) return null;
            int port = Integer.parseInt(number);
            String host = fields.get("ip"), code = fields.get("code");
            String ssid = fields.get("ssid"), password = fields.get("psk");
            return valid(host, port, code, ssid, password) ? new ShareQr(host, port, code, ssid, password) : null;
        } catch (IllegalArgumentException | UnsupportedEncodingException malformed) {
            return null;
        }
    }

    private static String escape(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /** Standard Wi-Fi QR for a phone without Ark. This contains no Ark pairing information. */
    static String wifi(String ssid, String password) {
        if (!validCredentials(ssid, password)) return null;
        return "WIFI:T:WPA;S:" + wifiEscape(ssid) + ";P:" + wifiEscape(password) + ";;";
    }

    private static String wifiEscape(String value) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ("\\;,:\"".indexOf(c) >= 0) out.append('\\');
            out.append(c);
        }
        return out.toString();
    }

    static Bitmap image(String payload, int pixels) {
        int[] colors = rgb(payload, pixels);
        return colors == null ? null : Bitmap.createBitmap(colors, pixels, pixels, Bitmap.Config.ARGB_8888);
    }

    /** Keep the exact raster, including the four-module white margin, testable without a device. */
    static int[] rgb(String payload, int pixels) {
        if (payload == null || payload.isEmpty() || payload.length() > MAX_LENGTH || pixels < 1 || pixels > 2048)
            return null;
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.CHARACTER_SET, StandardCharsets.UTF_8.name());
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        try {
            BitMatrix qr = new QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, pixels, pixels, hints);
            if (qr.getWidth() != pixels) return null; // Requested bitmap too small, even at one pixel per module.
            int[] colors = new int[pixels * pixels];
            for (int y = 0; y < pixels; y++)
                for (int x = 0; x < pixels; x++)
                    colors[y * pixels + x] = qr.get(x, y) ? 0xff000000 : 0xffffffff;
            return colors;
        } catch (WriterException invalid) {
            return null;
        }
    }
}
