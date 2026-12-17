package app.photoshare;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.SystemClock;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

final class LanNetwork {
    private LanNetwork() {}

    static Inet4Address address(Context context) throws IOException {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            if (capabilities == null || !(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            LinkProperties properties = manager.getLinkProperties(network);
            if (properties == null) continue;
            for (LinkAddress link : properties.getLinkAddresses()) {
                if (usable(link.getAddress())) return (Inet4Address) link.getAddress();
            }
        }
        // A tethering interface may be absent from the list of app-accessible Networks.
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces != null && interfaces.hasMoreElements()) {
            NetworkInterface device = interfaces.nextElement();
            if (!device.getName().matches("(wlan|swlan|ap|softap|eth|usb|rndis|bridge)[0-9]+") || !device.isUp()) continue;
            Enumeration<InetAddress> addresses = device.getInetAddresses();
            while (addresses.hasMoreElements()) {
                InetAddress address = addresses.nextElement();
                if (usable(address)) return (Inet4Address) address;
            }
        }
        return null;
    }

    static boolean staysAvailable(InetAddress address) {
        try {
            NetworkInterface device = NetworkInterface.getByInetAddress(address);
            return device != null && device.isUp();
        } catch (IOException failure) {
            return false;
        }
    }

    static final class Outage {
        private static final long GRACE_MILLIS = 45_000;
        private long disconnectedAt = -1;

        boolean needsRecovery() { return disconnectedAt >= 0; }

        boolean hasExpired(boolean connected) {
            if (connected) {
                disconnectedAt = -1;
                return false;
            }
            long now = SystemClock.elapsedRealtime();
            if (disconnectedAt < 0) disconnectedAt = now;
            return now - disconnectedAt >= GRACE_MILLIS;
        }
    }

    private static boolean usable(InetAddress address) {
        return address instanceof Inet4Address && !address.isAnyLocalAddress() && !address.isLoopbackAddress()
                && !address.isLinkLocalAddress() && !address.isMulticastAddress();
    }
}
