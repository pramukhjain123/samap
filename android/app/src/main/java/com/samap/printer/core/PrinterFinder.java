package com.samap.printer.core;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Finds the printer on this phone's hotspot. Android picks the hotspot address range itself and can
 * change it, so we scan the hotspot subnet for the IPP port instead of relying on a fixed IP.
 */
public final class PrinterFinder {
    private PrinterFinder() {}

    /** Interface names that are mobile data / VPN / other, never the hotspot. */
    private static boolean skip(String name) {
        String n = name.toLowerCase();
        return n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("v4-") || n.startsWith("clat")
                || n.startsWith("tun") || n.startsWith("dummy") || n.startsWith("ppp") || n.startsWith("rev_rmnet")
                || n.startsWith("seth") || n.startsWith("ims") || n.startsWith("ipsec") || n.startsWith("docker")
                || n.startsWith("veth") || n.startsWith("br-");
    }

    /** All other IPv4 addresses on the same /24 as this device's local (hotspot / Wi-Fi) interfaces. */
    public static List<String> candidates() {
        Set<String> out = new LinkedHashSet<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || skip(ni.getName())) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    byte[] b = a.getAddress();
                    int own = b[3] & 0xFF;
                    String base = (b[0] & 0xFF) + "." + (b[1] & 0xFF) + "." + (b[2] & 0xFF) + ".";
                    for (int h = 1; h < 255; h++) if (h != own) out.add(base + h);
                }
            }
        } catch (Exception ignored) {
        }
        return new ArrayList<>(out);
    }

    /** Scans the hotspot for an IPP printer. Returns null if none answered. */
    public static Printer scan(int port) { return scanHosts(candidates(), port); }

    static Printer scanHosts(List<String> hosts, int port) {
        if (hosts.isEmpty()) return null;
        ExecutorService pool = Executors.newFixedThreadPool(48);
        List<String> open = Collections.synchronizedList(new ArrayList<>());
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (String h : hosts) fs.add(pool.submit(() -> { if (Printer.portOpen(h, port, 600)) open.add(h); }));
            for (Future<?> f : fs) {
                try { f.get(5, TimeUnit.SECONDS); } catch (Exception ignored) { }
            }
        } finally {
            pool.shutdownNow();
        }
        for (String h : open) {
            Printer p = Printer.probe(h, port, 6000);
            if (p != null) return p;
        }
        return null;
    }
}
