package cc.esdy.ark;

/** The cost of the default route used by both libtorrent and the web seed. */
enum DownloadNetwork {
    OFFLINE, UNMETERED, METERED, METERED_VPN;

    static DownloadNetwork classify(boolean internet, boolean unmetered, boolean cellular, boolean vpn) {
        if (!internet) return OFFLINE;
        // Wi-Fi can be metered and a VPN can move between Wi-Fi and cellular. Never infer cost
        // from another connected interface, or use a cellular route for a Wi-Fi-only request.
        if (unmetered && !cellular) return UNMETERED;
        return vpn ? METERED_VPN : METERED;
    }

    boolean allows(boolean mobileDataAllowed) {
        return this == UNMETERED || (this != OFFLINE && mobileDataAllowed);
    }

    int waitingMessage(boolean mobileDataAllowed) {
        if (mobileDataAllowed) return R.string.network_wait;
        return this == METERED_VPN ? R.string.vpn_wait : R.string.wifi_wait;
    }
}
