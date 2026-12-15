package cc.esdy.ark;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Advertises the sharing phone as {@code _ark._tcp} and discovers other sharers on the same network.
 * Framework NSD only, no dependency. Discovery lists names; resolving happens when the user picks one
 * (NsdManager allows only one resolve at a time).
 */
final class NsdDiscovery {
    static final String TYPE = "_ark._tcp";

    static final class Service {
        final String name;

        Service(String name) {
            this.name = name;
        }
    }

    interface Listener {
        void onChanged(List<Service> services);
    }

    private final NsdManager nsd;
    private NsdManager.RegistrationListener registration;
    private NsdManager.DiscoveryListener discovery;
    private final List<Service> services = new ArrayList<>();
    private Listener listener;

    NsdDiscovery(Context context) {
        nsd = context.getSystemService(NsdManager.class);
    }

    void register(String name, int port) {
        unregister();
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName(name);
        info.setServiceType(TYPE);
        info.setPort(port);
        registration = new NsdManager.RegistrationListener() {
            @Override public void onServiceRegistered(NsdServiceInfo i) {}
            @Override public void onRegistrationFailed(NsdServiceInfo i, int errorCode) {}
            @Override public void onServiceUnregistered(NsdServiceInfo i) {}
            @Override public void onUnregistrationFailed(NsdServiceInfo i, int errorCode) {}
        };
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration);
        } catch (RuntimeException e) {
            android.util.Log.w("EstudelyArk", "share: could not advertise", e);
        }
    }

    void unregister() {
        if (registration == null) return;
        try {
            nsd.unregisterService(registration);
        } catch (RuntimeException ignored) {
        }
        registration = null;
    }

    void discover(Listener l) {
        stopDiscovery();
        NsdManager.DiscoveryListener request = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) {}
            @Override public void onStartDiscoveryFailed(String type, int errorCode) {}
            @Override public void onStopDiscoveryFailed(String type, int errorCode) {}
            @Override public void onDiscoveryStopped(String type) {}
            @Override public void onServiceFound(NsdServiceInfo info) {
                if (!TYPE.equals(info.getServiceType())) return;
                synchronized (services) {
                    if (listener == null || discovery != this) return;
                    for (Service s : services) if (s.name.equals(info.getServiceName())) return;
                    services.add(new Service(info.getServiceName()));
                    listener.onChanged(new ArrayList<>(services));
                }
            }
            @Override public void onServiceLost(NsdServiceInfo info) {
                synchronized (services) {
                    if (listener == null || discovery != this) return;
                    services.removeIf(s -> s.name.equals(info.getServiceName()));
                    listener.onChanged(new ArrayList<>(services));
                }
            }
        };
        synchronized (services) {
            listener = l;
            discovery = request;
        }
        try {
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, request);
        } catch (RuntimeException e) {
            android.util.Log.w("EstudelyArk", "share: could not discover", e);
        }
    }

    void stopDiscovery() {
        NsdManager.DiscoveryListener request;
        synchronized (services) {
            request = discovery;
            if (request == null) return;
            discovery = null;
            listener = null;
            services.clear();
        }
        try {
            nsd.stopServiceDiscovery(request);
        } catch (RuntimeException ignored) {
        }
    }

    /** Resolves one discovered name to host and port. Callers dispatch UI work to the main thread. */
    void resolve(String name, java.util.function.BiConsumer<String, Integer> done) {
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName(name);
        info.setServiceType(TYPE);
        try {
            nsd.resolveService(info, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo i, int errorCode) {
                    done.accept(null, -1);
                }

                @Override public void onServiceResolved(NsdServiceInfo i) {
                    String host = i.getHost() == null ? null : i.getHost().getHostAddress();
                    done.accept(host, i.getPort());
                }
            });
        } catch (RuntimeException e) {
            done.accept(null, -1);
        }
    }
}
