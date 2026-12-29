package com.localshare.util;

import android.util.Log;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

public final class NetworkUtil {
    private NetworkUtil() {}

    /** Prefers a private LAN address; falls back to any non-loopback IPv4 address, or null when offline. */
    public static String getLocalIpv4() {
        String fallback = null;
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InetAddress address : Collections.list(nif.getInetAddresses())) {
                    if (!(address instanceof Inet4Address) || address.isLoopbackAddress()) continue;
                    if (address.isSiteLocalAddress() && !nif.isVirtual()) return address.getHostAddress();
                    if (fallback == null) fallback = address.getHostAddress();
                }
            }
        } catch (Exception e) {
            Log.w("NetworkUtil", "Could not read network interfaces", e);
        }
        return fallback;
    }
}
