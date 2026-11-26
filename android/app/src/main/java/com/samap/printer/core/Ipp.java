package com.samap.printer.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal Internet Printing Protocol (IPP 2.0) client: enough to query a printer, print, and watch a job. */
public final class Ipp {
    private Ipp() {}

    // Operations
    public static final int PRINT_JOB = 0x0002;
    public static final int GET_JOB_ATTRIBUTES = 0x0009;
    public static final int GET_PRINTER_ATTRIBUTES = 0x000B;

    // Delimiter tags
    public static final int OPERATION = 0x01, JOB = 0x02, END = 0x03, PRINTER = 0x04;
    // Value tags
    public static final int INTEGER = 0x21, BOOLEAN = 0x22, ENUM = 0x23, RESOLUTION = 0x32, RANGE = 0x33,
            BEG_COLLECTION = 0x34, END_COLLECTION = 0x37, TEXT = 0x41, NAME = 0x42, KEYWORD = 0x44,
            URI = 0x45, CHARSET = 0x47, LANGUAGE = 0x48, MIME = 0x49;

    /** Builds an IPP request message. */
    public static final class Request {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private static int nextId = 1;

        public Request(int operation, String printerUri) {
            int id;
            synchronized (Request.class) { id = nextId++; }
            out.write(2); out.write(0);                 // IPP version 2.0
            u16(operation); u32(id);
            group(OPERATION);
            str(CHARSET, "attributes-charset", "utf-8");
            str(LANGUAGE, "attributes-natural-language", "en");
            str(URI, "printer-uri", printerUri);
        }

        public Request group(int tag) { out.write(tag); return this; }

        public Request str(int tag, String name, String value) {
            byte[] v = value.getBytes(StandardCharsets.UTF_8);
            out.write(tag); name(name); u16(v.length); out.write(v, 0, v.length);
            return this;
        }

        /** Several values for one attribute (e.g. requested-attributes). */
        public Request strs(int tag, String name, String... values) {
            for (int k = 0; k < values.length; k++) {
                byte[] v = values[k].getBytes(StandardCharsets.UTF_8);
                out.write(tag); name(k == 0 ? name : ""); u16(v.length); out.write(v, 0, v.length);
            }
            return this;
        }

        public Request integer(int tag, String name, int value) {
            out.write(tag); name(name); u16(4); u32(value);
            return this;
        }

        public Request ranges(String name, List<int[]> ranges) {
            for (int k = 0; k < ranges.size(); k++) {
                out.write(RANGE); name(k == 0 ? name : ""); u16(8);
                u32(ranges.get(k)[0]); u32(ranges.get(k)[1]);
            }
            return this;
        }

        public byte[] bytes() {
            ByteArrayOutputStream copy = new ByteArrayOutputStream();
            byte[] b = out.toByteArray();
            copy.write(b, 0, b.length);
            copy.write(END);
            return copy.toByteArray();
        }

        private void name(String n) {
            byte[] b = n.getBytes(StandardCharsets.UTF_8);
            u16(b.length); out.write(b, 0, b.length);
        }
        private void u16(int v) { out.write((v >> 8) & 0xFF); out.write(v & 0xFF); }
        private void u32(int v) { u16(v >>> 16); u16(v & 0xFFFF); }
    }

    /** A parsed IPP response. All groups are merged; repeated values become lists. */
    public static final class Response {
        public final int status;
        public final Map<String, List<Object>> attrs;

        Response(int status, Map<String, List<Object>> attrs) { this.status = status; this.attrs = attrs; }

        public boolean ok() { return status < 0x0100; }

        public List<Object> all(String name) {
            List<Object> v = attrs.get(name);
            return v == null ? Collections.emptyList() : v;
        }

        public List<String> strings(String name) {
            List<String> r = new ArrayList<>();
            for (Object o : all(name)) if (o instanceof String) r.add((String) o);
            return r;
        }

        public String string(String name, String d) {
            List<String> s = strings(name);
            return s.isEmpty() ? d : s.get(0);
        }

        public int integer(String name, int d) {
            for (Object o : all(name)) if (o instanceof Integer) return (Integer) o;
            return d;
        }

        public String statusText() {
            String m = string("status-message", "");
            return String.format("0x%04x%s", status, m.isEmpty() ? "" : " " + m);
        }
    }

    public static Response parse(byte[] d) throws IOException {
        if (d.length < 8) throw new IOException("Short IPP response (" + d.length + " bytes)");
        int status = ((d[2] & 0xFF) << 8) | (d[3] & 0xFF);
        Map<String, List<Object>> attrs = new LinkedHashMap<>();
        int i = 8;
        String last = null;
        int depth = 0;
        while (i < d.length) {
            int tag = d[i++] & 0xFF;
            if (tag == END) break;
            if (tag <= 0x0F) continue;                     // group start
            if (i + 2 > d.length) break;
            int nlen = ((d[i] & 0xFF) << 8) | (d[i + 1] & 0xFF); i += 2;
            String name = new String(d, i, nlen, StandardCharsets.UTF_8); i += nlen;
            int vlen = ((d[i] & 0xFF) << 8) | (d[i + 1] & 0xFF); i += 2;
            if (i + vlen > d.length) throw new IOException("Broken IPP response");
            int vs = i; i += vlen;

            // Collections (e.g. media-col-database) are skipped; we never need their contents.
            if (tag == BEG_COLLECTION) {
                if (depth == 0 && nlen > 0) { last = name; attrs.computeIfAbsent(name, k -> new ArrayList<>()); }
                depth++;
                continue;
            }
            if (tag == END_COLLECTION) { if (depth > 0) depth--; continue; }
            if (depth > 0) continue;

            Object val;
            if ((tag == INTEGER || tag == ENUM) && vlen == 4) val = i32(d, vs);
            else if (tag == BOOLEAN && vlen == 1) val = d[vs] != 0;
            else if (tag == RANGE && vlen == 8) val = new int[]{i32(d, vs), i32(d, vs + 4)};
            else if (tag == RESOLUTION && vlen == 9) val = new int[]{i32(d, vs), i32(d, vs + 4), d[vs + 8]};
            else if (tag >= 0x40 && tag <= 0x5F) val = new String(d, vs, vlen, StandardCharsets.UTF_8);
            else val = null;                               // out-of-band / unknown

            if (nlen > 0) last = name;
            if (last == null) continue;
            List<Object> list = attrs.computeIfAbsent(last, k -> new ArrayList<>());
            if (val != null) list.add(val);
        }
        return new Response(status, attrs);
    }

    private static int i32(byte[] d, int p) {
        return ((d[p] & 0xFF) << 24) | ((d[p + 1] & 0xFF) << 16) | ((d[p + 2] & 0xFF) << 8) | (d[p + 3] & 0xFF);
    }

    /** POSTs an IPP message (optionally followed by a document file) and parses the reply. */
    public static Response send(String httpUrl, byte[] message, File document, int timeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(httpUrl).openConnection();
        try {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(Math.min(timeoutMs, 8000));
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);
            c.setRequestProperty("Content-Type", "application/ipp");
            long len = message.length + (document == null ? 0 : document.length());
            c.setFixedLengthStreamingMode(len);
            try (OutputStream os = c.getOutputStream()) {
                os.write(message);
                if (document != null) {
                    try (InputStream in = new FileInputStream(document)) {
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    }
                }
            }
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("Printer replied HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                return parse(readAll(in));
            }
        } finally {
            c.disconnect();
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }
}
