package com.samap.printer.core;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

/** A printer on the hotspot, plus what it told us it can do. */
public final class Printer {
    public static final String[] PATHS = {"/ipp/print", "/ipp", "/ipp/port1", "/"};
    static final String[] WANTED = {
            "printer-make-and-model", "printer-name", "printer-state", "printer-state-reasons",
            "printer-is-accepting-jobs", "document-format-supported", "print-color-mode-supported",
            "print-quality-supported", "media-supported", "media-default", "copies-supported",
            "page-ranges-supported", "print-scaling-supported",
            "pwg-raster-document-resolution-supported", "pwg-raster-document-type-supported"};

    public final String host;
    public final int port;
    public final String path;
    private volatile Ipp.Response caps;

    private Printer(String host, int port, String path, Ipp.Response caps) {
        this.host = host; this.port = port; this.path = path; this.caps = caps;
    }

    public String httpUrl() { return "http://" + host + ":" + port + path; }
    public String ippUri() { return "ipp://" + host + ":" + port + path; }
    public String hostPort() { return host + ":" + port; }
    public Ipp.Response caps() { return caps; }

    /** Finds the IPP endpoint on host:port, or returns null. */
    public static Printer probe(String host, int port, int timeoutMs) {
        if (!portOpen(host, port, Math.min(timeoutMs, 1500))) return null;
        for (String path : PATHS) {
            try {
                Ipp.Response r = query(host, port, path, timeoutMs);
                if (r.ok() && !r.strings("document-format-supported").isEmpty()) return new Printer(host, port, path, r);
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    static boolean portOpen(String host, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static Ipp.Response query(String host, int port, String path, int timeoutMs) throws IOException {
        Ipp.Request q = new Ipp.Request(Ipp.GET_PRINTER_ATTRIBUTES, "ipp://" + host + ":" + port + path)
                .str(Ipp.NAME, "requesting-user-name", "Samap")
                .strs(Ipp.KEYWORD, "requested-attributes", WANTED);
        return Ipp.send("http://" + host + ":" + port + path, q.bytes(), null, timeoutMs);
    }

    /** Re-reads status and capabilities. Throws if the printer is gone. */
    public void refresh() throws IOException {
        Ipp.Response r = query(host, port, path, 6000);
        if (!r.ok()) throw new IOException("Printer status error " + r.statusText());
        caps = r;
    }

    public String name() {
        String n = caps.string("printer-make-and-model", "");
        if (n.isEmpty()) n = caps.string("printer-name", "Printer");
        return n;
    }

    /** 3 idle, 4 processing, 5 stopped. */
    public int state() { return caps.integer("printer-state", 3); }

    public String stateWord() {
        switch (state()) {
            case 4: return "processing";
            case 5: return "stopped";
            default: return "idle";
        }
    }

    /** printer-state-reasons without "none" and without -report/-warning/-error suffixes. */
    public List<String> reasons() {
        List<String> out = new ArrayList<>();
        for (String r : caps.strings("printer-state-reasons")) {
            if (r.equals("none")) continue;
            out.add(r.replaceAll("-(report|warning|error)$", ""));
        }
        return out;
    }

    public boolean accepting() {
        for (Object o : caps.all("printer-is-accepting-jobs")) if (o instanceof Boolean) return (Boolean) o;
        return true;
    }

    public boolean supports(String attr, String value) { return caps.strings(attr).contains(value); }

    public boolean supportsInt(String attr, int value) {
        for (Object o : caps.all(attr)) if (o instanceof Integer && (Integer) o == value) return true;
        return false;
    }

    /** Largest copies value allowed (1 if the printer cannot do copies itself). */
    public int maxCopies() {
        for (Object o : caps.all("copies-supported")) if (o instanceof int[]) return ((int[]) o)[1];
        return 1;
    }

    public boolean pageRanges() {
        for (Object o : caps.all("page-ranges-supported")) if (o instanceof Boolean) return (Boolean) o;
        return false;
    }

    /** Best raster resolution: 300 dpi if offered, else the lowest above 300, else the highest. */
    public int rasterDpi() {
        int above = Integer.MAX_VALUE, below = -1;
        for (Object o : caps.all("pwg-raster-document-resolution-supported")) {
            if (!(o instanceof int[])) continue;
            int[] r = (int[]) o;
            int dpi = r[2] == 4 ? (int) Math.round(r[0] * 2.54) : r[0];   // units 4 = dots per cm
            if (dpi == 300) return 300;
            if (dpi > 300) above = Math.min(above, dpi); else below = Math.max(below, dpi);
        }
        if (above != Integer.MAX_VALUE) return above;
        return below > 0 ? below : 300;
    }
}
