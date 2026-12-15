package cc.esdy.ark;

import java.net.URI;

/** The host and explicit listening port shown in the sender's sharing sheet. */
final class SharingAddress {
    final String host;
    final int port;

    private SharingAddress(String host, int port) {
        this.host = host;
        this.port = port;
    }

    static SharingAddress parse(String input) {
        String text = input.trim();
        try {
            URI uri = URI.create(text.contains("://") ? text : "http://" + text);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getPort() < 1 || uri.getPort() > 65535) return null;
            return new SharingAddress(uri.getHost(), uri.getPort());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
