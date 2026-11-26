package com.samap.printer.core;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The brain of the app: keeps finding the printer, asks the website for jobs, prints them and
 * reports back. Plain Java so it can be tested on a laptop; Android only supplies the Listener and
 * the Doc.Opener.
 */
public final class PrintAgent implements Runnable {
    public static final String VERSION = "1.0";

    public interface Listener {
        /** Main status line and printer line for the screen/notification. */
        void status(String main, String printerLine);
        /** Something B must fix (jam, no paper...). */
        void alert(String title, String text);
        void clearAlert();
        void log(String line);
        /** Remember the printer address for next start. */
        void savePrinter(String hostPort);
    }

    public static final class Config {
        public String server = "";
        public String token = "";
        public File workDir;
        public Doc.Opener opener;
        public String savedPrinter = "";   // "host:port" from last time
        public String fixedPrinter = "";   // testing: always use this host:port, never scan
        public int port = 631;
        public long pollMs = 8000;
    }

    private static final String[] BAD_REASONS = {"media-jam", "media-empty", "media-needed", "door-open",
            "cover-open", "marker-supply-empty", "toner-empty", "input-tray-missing", "output-area-full",
            "paused", "offline"};

    private final Config cfg;
    private final Listener ui;
    private final Cloud cloud;
    private volatile boolean running = true;
    private Thread thread;
    private Printer printer;
    private long lastPrinterCheck;
    private String lastAlert = "";

    public PrintAgent(Config cfg, Listener ui) {
        this.cfg = cfg;
        this.ui = ui;
        this.cloud = new Cloud(cfg.server, cfg.token);
    }

    public void stop() {
        running = false;
        Thread t = thread;
        if (t != null) t.interrupt();
    }

    @Override
    public void run() {
        thread = Thread.currentThread();
        ui.status("Starting…", "Looking for the printer…");
        while (running) {
            long wait = cfg.pollMs;
            try {
                checkPrinter(false);
                boolean ready = printer != null && printerReady();
                Map<String, Object> job = cloud.poll(ready,
                        printer == null ? "" : printer.name() + " (" + printer.host + ")",
                        printer == null ? "" : printer.stateWord(),
                        printer == null ? Collections.<String>emptyList() : printer.reasons(), VERSION);
                if (job != null) {
                    handle(job);
                    wait = 1000;
                } else if (printer == null) {
                    ui.status("Online - printer not found",
                            "Switch the printer ON and make sure it is connected to this phone's hotspot");
                } else {
                    String bad = badReason(printer.reasons());
                    ui.status(bad == null ? "Ready - waiting for print jobs" : "Printer needs attention",
                            printer.name() + " · " + (bad == null ? "Ready" : friendly(bad)));
                }
            } catch (IOException e) {
                ui.status("No internet - retrying", "Check that mobile data is ON. " + e.getMessage());
                ui.log("Network: " + e);
                wait = 10000;
            } catch (RuntimeException e) {
                ui.log("Error: " + e);
                wait = 10000;
            }
            sleep(wait);
        }
        ui.status("Stopped", "");
    }

    private void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { /* stop() or wake-up */ }
    }

    // ---------------------------------------------------------------- printer
    private void checkPrinter(boolean force) {
        long now = System.currentTimeMillis();
        if (printer != null && !force && now - lastPrinterCheck < 20000) return;
        if (printer == null && !force && now - lastPrinterCheck < 30000 && lastPrinterCheck != 0) return;
        lastPrinterCheck = now;
        if (printer != null) {
            try {
                printer.refresh();
                updateAlert(printer.reasons());
                return;
            } catch (IOException e) {
                ui.log("Lost printer: " + e.getMessage());
                printer = null;
            }
        }
        if (!cfg.fixedPrinter.isEmpty()) {
            printer = probeHostPort(cfg.fixedPrinter);
        } else {
            if (!cfg.savedPrinter.isEmpty()) printer = probeHostPort(cfg.savedPrinter);
            if (printer == null) {
                ui.status("Searching…", "Looking for the printer on the hotspot");
                printer = PrinterFinder.scan(cfg.port);
            }
        }
        if (printer != null) {
            ui.log("Printer: " + printer.name() + " at " + printer.httpUrl()
                    + " formats=" + printer.caps().strings("document-format-supported"));
            ui.savePrinter(printer.hostPort());
            updateAlert(printer.reasons());
        }
    }

    private static Printer probeHostPort(String hp) {
        int c = hp.lastIndexOf(':');
        String host = c > 0 ? hp.substring(0, c) : hp;
        int port = c > 0 ? Integer.parseInt(hp.substring(c + 1)) : 631;
        return Printer.probe(host, port, 6000);
    }

    private boolean printerReady() {
        return printer.accepting() && badReason(printer.reasons()) == null;
    }

    static String badReason(List<String> reasons) {
        for (String r : reasons) for (String b : BAD_REASONS) if (r.equals(b)) return r;
        return null;
    }

    public static String friendly(String reason) {
        switch (reason) {
            case "media-jam": return "Paper jam";
            case "media-empty": case "media-needed": return "No paper";
            case "door-open": case "cover-open": return "Cover is open";
            case "marker-supply-empty": return "Ink is empty";
            case "toner-empty": return "Toner is empty";
            case "input-tray-missing": return "Paper tray is missing";
            case "output-area-full": return "Output tray is full";
            case "paused": return "Printer is paused";
            case "offline": return "Printer is offline";
            default: return reason;
        }
    }

    private static String fixText(String reason) {
        switch (reason) {
            case "media-jam": return "Open the printer cover, gently pull out the stuck paper, close it and press the Resume/OK button.";
            case "media-empty": case "media-needed": return "Put paper in the paper tray, then press the Resume/OK button.";
            case "door-open": case "cover-open": return "Close the printer cover properly.";
            case "marker-supply-empty": case "toner-empty": return "Refill or replace the ink, then press Resume/OK.";
            case "input-tray-missing": return "Push the paper tray fully into the printer.";
            case "output-area-full": return "Take the printed pages out of the output tray.";
            default: return "Check the printer screen/lights and press Resume/OK.";
        }
    }

    private void updateAlert(List<String> reasons) {
        String bad = badReason(reasons);
        String key = bad == null ? "" : bad;
        if (key.equals(lastAlert)) return;
        lastAlert = key;
        if (bad == null) ui.clearAlert();
        else ui.alert(friendly(bad), fixText(bad));
    }

    // ---------------------------------------------------------------- jobs
    private void handle(Map<String, Object> job) {
        String id = Json.str(job, "id", "");
        String name = Json.str(job, "filename", "file");
        String mime = Json.str(job, "mime", "");
        Map<String, Object> o = Json.obj(job.get("options"));
        ui.log("Job " + id + " " + name + " " + mime + " " + Json.write(o));
        File src = new File(cfg.workDir, "job-" + id + (mime.equals("application/pdf") ? ".pdf" : ".jpg"));
        File raster = new File(cfg.workDir, "job-" + id + ".pwg");
        try {
            ui.status("Downloading " + name, printer.name());
            report(id, "printing", "Downloading to the printer phone…");
            downloadWithRetry(id, src);
            String result = print(id, name, mime, o, src, raster);
            report(id, "done", result);
            ui.status("Printed " + name, printer.name());
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            ui.log("Job failed: " + e);
            report(id, "failed", msg);
            ui.status("Last job failed: " + msg, printer == null ? "" : printer.name());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            src.delete();
            //noinspection ResultOfMethodCallIgnored
            raster.delete();
        }
    }

    private void report(String id, String state, String msg) {
        for (int k = 0; k < 3; k++) {
            try { cloud.report(id, state, msg); return; }
            catch (IOException e) { ui.log("Report failed: " + e.getMessage()); sleep(3000); }
        }
    }

    private void downloadWithRetry(String id, File dest) throws IOException {
        // The website stores files in Cloudflare KV, which can take up to a minute to appear everywhere.
        for (int k = 0; ; k++) {
            try { cloud.download(id, dest); return; }
            catch (Cloud.NotFound e) {
                if (k >= 18) throw new IOException("File never arrived from the website - press Retry");
                sleep(5000);
            }
        }
    }

    /** Prints and waits for the printer to finish. Returns the message shown to person A. */
    private String print(String id, String name, String mime, Map<String, Object> o, File src, File raster)
            throws IOException, InterruptedException {
        checkPrinter(true);
        if (printer == null) throw new IOException("Printer not found on the hotspot");
        String bad = badReason(printer.reasons());
        if (bad != null) waitForFix(id, bad);

        boolean mono = "monochrome".equals(Json.str(o, "color", "color"));
        int quality = qualityEnum(Json.str(o, "quality", "normal"));
        int copies = Math.max(1, Math.min(20, Json.num(o, "copies", 1)));
        String pages = Json.str(o, "pages", "");
        boolean fill = "fill".equals(Json.str(o, "fit", "fit"));
        String wantMedia = mediaKeyword(Json.str(o, "paper", "A4"));
        String media = printer.supports("media-supported", wantMedia) ? wantMedia : "";
        String note = media.isEmpty() && !printer.caps().strings("media-supported").isEmpty()
                ? " (printer has no " + Json.str(o, "paper", "A4") + " setting - used its default paper)" : "";

        boolean direct = printer.supports("document-format-supported", mime);
        boolean canRaster = printer.supports("document-format-supported", "image/pwg-raster") && cfg.opener != null;
        boolean printerCopies = printer.maxCopies() >= copies;
        boolean pdfRanges = mime.equals("application/pdf") && !pages.isEmpty();

        // The printer must do page selection itself when we send the PDF as-is.
        if (direct && pdfRanges && !printer.pageRanges() && canRaster) direct = false;
        if (direct && pdfRanges && !printer.pageRanges()) note += " (this printer can't choose pages - printed all)";

        String format;
        File doc;
        int jobsToSend = 1;
        if (direct) {
            format = mime;
            doc = src;
            if (!printerCopies) jobsToSend = copies;
        } else if (canRaster) {
            format = "image/pwg-raster";
            doc = raster;
            String paper = media.isEmpty() ? printer.caps().string("media-default", "iso_a4_210x297mm") : media;
            ui.status("Preparing " + name, printer.name());
            makeRaster(src, mime, raster, pages, paper, mono, quality, fill, printerCopies ? 1 : copies);
        } else if (printer.supports("document-format-supported", "application/octet-stream")) {
            format = "application/octet-stream";
            doc = src;
            if (!printerCopies) jobsToSend = copies;
        } else {
            throw new IOException("This printer does not accept " + mime + " or PWG raster. Formats: "
                    + printer.caps().strings("document-format-supported"));
        }

        for (int n = 0; n < jobsToSend; n++) {
            String copyText = jobsToSend > 1 ? " (copy " + (n + 1) + " of " + jobsToSend + ")" : "";
            ui.status("Printing " + name + copyText, printer.name());
            report(id, "printing", "Printing" + copyText + "…");
            int jobId = sendJob(name, format, doc, mono, quality, media,
                    printerCopies ? copies : 1, format.equals("application/pdf") ? pages : "", fill);
            waitForJob(id, jobId);
        }
        return "Printed " + copies + (copies > 1 ? " copies" : " copy") + note;
    }

    private int sendJob(String name, String format, File doc, boolean mono, int quality, String media, int copies,
                        String pages, boolean fill) throws IOException, InterruptedException {
        for (int attempt = 0; ; attempt++) {
            Ipp.Request q = new Ipp.Request(Ipp.PRINT_JOB, printer.ippUri())
                    .str(Ipp.NAME, "requesting-user-name", "Samap")
                    .str(Ipp.NAME, "job-name", name)
                    .str(Ipp.MIME, "document-format", format)
                    .group(Ipp.JOB);
            if (copies > 1) q.integer(Ipp.INTEGER, "copies", copies);
            String mode = mono ? "monochrome" : "color";
            if (printer.supports("print-color-mode-supported", mode)) q.str(Ipp.KEYWORD, "print-color-mode", mode);
            if (quality > 0 && printer.supportsInt("print-quality-supported", quality))
                q.integer(Ipp.ENUM, "print-quality", quality);
            if (!media.isEmpty()) q.str(Ipp.KEYWORD, "media", media);
            if (!format.equals("image/pwg-raster")) {
                String scaling = fill ? "fill" : "fit";
                if (printer.supports("print-scaling-supported", scaling)) q.str(Ipp.KEYWORD, "print-scaling", scaling);
            }
            if (!pages.isEmpty() && printer.pageRanges()) {
                List<int[]> ranges = parseRanges(pages, 10000);
                if (!ranges.isEmpty()) q.ranges("page-ranges", ranges);
            }
            Ipp.Response r = Ipp.send(printer.httpUrl(), q.bytes(), doc, 180_000);
            if (r.ok()) {
                int jobId = r.integer("job-id", -1);
                ui.log("Sent " + format + " (" + doc.length() + " bytes) -> job " + jobId + " " + r.statusText());
                return jobId;
            }
            if (r.status == 0x0507 && attempt < 12) {          // server-error-busy
                ui.status("Printer busy - waiting", printer.name());
                Thread.sleep(10000);
                continue;
            }
            throw new IOException("Printer refused the job (" + r.statusText() + ")");
        }
    }

    /** Watches the printer job, alerting B about jams etc., until it finishes. */
    private void waitForJob(String id, int jobId) throws IOException, InterruptedException {
        long start = System.currentTimeMillis();
        String lastMsg = "";
        while (System.currentTimeMillis() - start < 30 * 60_000L) {
            Thread.sleep(3000);
            try { printer.refresh(); } catch (IOException e) { ui.log("Status read failed: " + e.getMessage()); }
            List<String> reasons = printer.reasons();
            updateAlert(reasons);
            String bad = badReason(reasons);
            String msg = bad == null ? "Printing…" : friendly(bad) + " - waiting for it to be fixed";
            if (!msg.equals(lastMsg)) { report(id, "printing", msg); lastMsg = msg; }

            if (jobId < 0) {                                   // printer gave no job id: wait until idle
                if (printer.state() == 3 && bad == null) return;
                continue;
            }
            Ipp.Request q = new Ipp.Request(Ipp.GET_JOB_ATTRIBUTES, printer.ippUri())
                    .integer(Ipp.INTEGER, "job-id", jobId)
                    .str(Ipp.NAME, "requesting-user-name", "Samap")
                    .strs(Ipp.KEYWORD, "requested-attributes", "job-state", "job-state-reasons");
            Ipp.Response r;
            try { r = Ipp.send(printer.httpUrl(), q.bytes(), null, 15000); }
            catch (IOException e) { continue; }
            if (r.status == 0x0406) return;                    // job already gone from the printer = finished
            if (!r.ok()) continue;
            int st = r.integer("job-state", 5);
            if (st == 9) return;                               // completed
            if (st == 7 || st == 8) {
                List<String> jr = r.strings("job-state-reasons");
                throw new IOException((st == 7 ? "Cancelled at the printer" : "Printer stopped the job")
                        + (jr.isEmpty() ? "" : " " + jr));
            }
        }
        throw new IOException("Printer did not finish within 30 minutes");
    }

    private void waitForFix(String id, String bad) throws IOException, InterruptedException {
        report(id, "printing", friendly(bad) + " - waiting for it to be fixed");
        long start = System.currentTimeMillis();
        while (System.currentTimeMillis() - start < 30 * 60_000L) {
            Thread.sleep(5000);
            printer.refresh();
            updateAlert(printer.reasons());
            if (badReason(printer.reasons()) == null) return;
        }
        throw new IOException(friendly(bad) + " was not fixed within 30 minutes");
    }

    // ---------------------------------------------------------------- raster
    private void makeRaster(File src, String mime, File out, String pages, String media, boolean mono, int quality,
                            boolean fill, int copies) throws IOException {
        int dpi = printer.rasterDpi();
        double[] mm = mediaSizeMm(media);
        int w = (int) Math.round(mm[0] / 25.4 * dpi), h = (int) Math.round(mm[1] / 25.4 * dpi);
        int wPt = (int) Math.round(mm[0] / 25.4 * 72), hPt = (int) Math.round(mm[1] / 25.4 * 72);
        boolean color = !mono && printer.supports("pwg-raster-document-type-supported", "srgb_8");
        if (!color && !printer.supports("pwg-raster-document-type-supported", "sgray_8")
                && printer.supports("pwg-raster-document-type-supported", "srgb_8")) color = true;
        int margin = fill ? 0 : (int) Math.round(4 / 25.4 * dpi);

        try (Doc.Document d = cfg.opener.open(src, mime);
             OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 256 * 1024)) {
            int count = d.pageCount();
            List<Integer> sel = new ArrayList<>();
            List<int[]> ranges = pages.isEmpty() ? Collections.singletonList(new int[]{1, count})
                    : parseRanges(pages, count);
            for (int[] r : ranges) for (int p = r[0]; p <= Math.min(r[1], count); p++) sel.add(p - 1);
            if (sel.isEmpty()) throw new IOException("Pages \"" + pages + "\" are not in this " + count + "-page file");
            PwgRaster pwg = new PwgRaster(os, color, dpi);
            int total = sel.size() * copies;
            for (int c = 0; c < copies; c++) {
                for (int idx : sel) {
                    int[] s = d.pageSize(idx);
                    Doc.Layout lay = Doc.Layout.compute(s[0], s[1], w, h, fill, margin);
                    try (Doc.Page pg = d.open(idx, w, h, lay)) {
                        pwg.page(pg, w, h, wPt, hPt, quality, total);
                    }
                }
            }
        }
        ui.log("Raster " + out.length() + " bytes, " + dpi + " dpi, " + (color ? "sRGB" : "gray") + ", " + media);
    }

    // ---------------------------------------------------------------- helpers
    static int qualityEnum(String q) {
        switch (q) {
            case "draft": return 3;
            case "high": return 5;
            default: return 4;
        }
    }

    static String mediaKeyword(String paper) {
        switch (paper) {
            case "A5": return "iso_a5_148x210mm";
            case "4x6": return "na_index-4x6_4x6in";
            case "Letter": return "na_letter_8.5x11in";
            default: return "iso_a4_210x297mm";
        }
    }

    private static final Pattern SIZE = Pattern.compile("_([0-9.]+)x([0-9.]+)(mm|in)$");

    /** Paper size in mm from a PWG media name like iso_a4_210x297mm or na_letter_8.5x11in. */
    static double[] mediaSizeMm(String media) {
        Matcher m = SIZE.matcher(media);
        if (!m.find()) return new double[]{210, 297};
        double k = m.group(3).equals("in") ? 25.4 : 1;
        return new double[]{Double.parseDouble(m.group(1)) * k, Double.parseDouble(m.group(2)) * k};
    }

    /** "1-3,5" -> [[1,3],[5,5]], clipped to 1..max, in order. */
    static List<int[]> parseRanges(String s, int max) {
        List<int[]> out = new ArrayList<>();
        for (String part : s.replace(" ", "").split(",")) {
            if (part.isEmpty()) continue;
            try {
                String[] ab = part.split("-");
                int a = Integer.parseInt(ab[0]);
                int b = ab.length > 1 ? Integer.parseInt(ab[1]) : a;
                if (b < a) { int t = a; a = b; b = t; }
                a = Math.max(1, a);
                b = Math.min(max, b);
                if (a <= b) out.add(new int[]{a, b});
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }
}
