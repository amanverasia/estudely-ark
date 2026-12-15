package cc.esdy.ark;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.concurrent.atomic.AtomicReference;

/** One user-initiated connection. Keep hotspot routing scoped to the copy, including its preview. */
final class NearbySession implements AutoCloseable {
    private static final AtomicReference<NearbySession> pending = new AtomicReference<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    final String id = java.util.UUID.randomUUID().toString();
    private final Runnable expiry = () -> { if (pending.compareAndSet(this, null)) close(); };
    volatile Network network;
    ShareJoin join;
    private volatile boolean closed;
    String base;

    /** Resolve manually entered .local names once. Never post a code to a public host or follow a redirect. */
    String address(Context context, String input) throws IOException {
        if (!LocalAddress.privateIpv4(input) && !input.toLowerCase(java.util.Locale.ROOT).endsWith(".local"))
            throw new IOException(context.getString(R.string.address_error));
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        if (network != null) return input; // ShareJoin already checked the direct link.
        if (cm != null) {
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                        || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
                LinkProperties link = cm.getLinkProperties(n);
                if (link == null) continue;
                InetAddress[] addresses;
                try { addresses = n.getAllByName(input); }
                catch (java.net.UnknownHostException missing) { continue; }
                for (InetAddress addr : addresses) {
                    if (!LocalAddress.privateIpv4(addr.getHostAddress())) continue;
                    for (android.net.LinkAddress local : link.getLinkAddresses()) {
                        if (ShareLink.onLink(addr.getHostAddress(), local.getAddress(), local.getPrefixLength())) {
                            network = n;
                            return addr.getHostAddress();
                        }
                    }
                }
            }
        }
        // A phone providing the hotspot has an interface but no corresponding Android Network.
        for (LocalAddress.Candidate a : LocalAddress.choose(PackServerService.candidates(context))) {
            if (a.kind != LocalAddress.Kind.HOTSPOT && a.kind != LocalAddress.Kind.TETHER
                    && a.kind != LocalAddress.Kind.OTHER) continue;
            java.net.NetworkInterface link = java.net.NetworkInterface.getByName(a.iface);
            if (link == null) continue;
            for (java.net.InterfaceAddress local : link.getInterfaceAddresses())
                if (ShareLink.onLink(input, local.getAddress(), local.getNetworkPrefixLength())) return input;
        }
        throw new IOException(context.getString(R.string.ark_join_unavailable));
    }

    HttpURLConnection open(URL url) throws IOException {
        if (closed) throw new IOException("Connection closed");
        Network n = network;
        HttpURLConnection connection = (HttpURLConnection) (n == null
                ? url.openConnection(Proxy.NO_PROXY) : n.openConnection(url, Proxy.NO_PROXY));
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        return connection;
    }

    HttpPackSource source() { return new HttpPackSource(base, this::open); }

    /** No pairing secrets or network credentials go into an Intent or saved state. */
    boolean handOff() {
        if (closed || !pending.compareAndSet(null, this)) return false;
        main.postDelayed(expiry, 30_000);
        return true;
    }

    static NearbySession take(String id) {
        NearbySession session = pending.get();
        if (session == null || !session.id.equals(id) || !pending.compareAndSet(session, null)) return null;
        main.removeCallbacks(session.expiry);
        return session;
    }

    @Override public void close() {
        closed = true;
        pending.compareAndSet(this, null);
        main.removeCallbacks(expiry);
        if (join != null) main.post(join::close);
    }
}
