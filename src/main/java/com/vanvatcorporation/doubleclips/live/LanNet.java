package com.vanvatcorporation.doubleclips.live;

import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** This computer's place in the local network. */
final class LanNet {
    private LanNet() {}

    static List<NetworkInterface> interfaces() {
        List<NetworkInterface> out = new ArrayList<>();
        try { for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) if (n.isUp()) out.add(n); }
        catch (SocketException ignored) { /* no network */ }
        return out;
    }

    static Inet4Address ipv4(NetworkInterface n) {
        for (InetAddress a : Collections.list(n.getInetAddresses())) if (a instanceof Inet4Address v4) return v4;
        return null;
    }

    /** The addresses others can type, the most likely one first. */
    static List<String> addresses() {
        List<String> out = new ArrayList<>();
        for (NetworkInterface n : interfaces()) {
            Inet4Address a = ipv4(n);
            if (a != null && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) out.add(a.getHostAddress());
        }
        try (DatagramSocket s = new DatagramSocket()) {
            s.connect(InetAddress.getByName("192.0.2.1"), 9);   // sends nothing; tells which address is used to go out
            String main = s.getLocalAddress().getHostAddress();
            if (out.remove(main)) out.add(0, main);
        } catch (java.io.IOException | RuntimeException ignored) { /* no way out: the order stays */ }
        return out;
    }

    /** Whether an address is on a private or directly attached network. Anything else is refused, even when a router would let it in. */
    static boolean isNear(InetAddress a) {
        if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()) return true;
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address && (b[0] & 255) == 100 && (b[1] & 0xC0) == 64) return true;   // 100.64/10: private overlay networks
        if (a instanceof Inet6Address && (b[0] & 0xFE) == 0xFC) return true;                        // fc00::/7
        for (NetworkInterface n : interfaces()) for (InterfaceAddress i : n.getInterfaceAddresses()) {
            if (i.getNetworkPrefixLength() >= 8 && samePrefix(b, i.getAddress().getAddress(), i.getNetworkPrefixLength())) return true;
        }
        return false;
    }

    private static boolean samePrefix(byte[] a, byte[] b, int bits) {
        if (a.length != b.length) return false;
        for (int i = 0; i < bits && i < a.length * 8; i++) if (((a[i / 8] ^ b[i / 8]) >> (7 - i % 8) & 1) != 0) return false;
        return true;
    }

    /** Text from another computer, made fit to show: one short line. */
    static String clean(String s, int max) {
        String t = s == null ? "" : s.replaceAll("[\\p{Cntrl}\\p{Cf}\\u2028\\u2029]+", " ").trim();
        return t.length() <= max ? t : t.substring(0, t.offsetByCodePoints(0, t.codePointCount(0, max) - 1)).trim() + "\u2026";
    }
}
