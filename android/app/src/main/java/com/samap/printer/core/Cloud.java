package com.samap.printer.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Talks to the Samap Cloudflare Worker (the website person A uses). */
public final class Cloud {
    public static final class NotFound extends IOException {
        NotFound(String m) { super(m); }
    }

    private final String base;
    private final String token;

    public Cloud(String baseUrl, String token) {
        String b = baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        this.base = b;
        this.token = token.trim();
    }

    /** Sends a heartbeat (printer status) and, if claim is true, takes the next job. Returns the job or null. */
    public Map<String, Object> poll(boolean claim, String printer, String printerState, java.util.List<String> reasons,
                                    String appVersion) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("claim", claim);
        body.put("printer", printer);
        body.put("printerState", printerState);
        body.put("reasons", reasons);
        body.put("app", appVersion);
        Map<String, Object> r = Json.obj(Json.parse(post("/api/device/poll", Json.write(body))));
        return r == null ? null : Json.obj(r.get("job"));
    }

    public void report(String jobId, String state, String message) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("state", state);
        body.put("message", message);
        post("/api/device/jobs/" + jobId, Json.write(body));
    }

    public void download(String jobId, File dest) throws IOException {
        HttpURLConnection c = open("/api/device/file/" + jobId);
        try {
            c.setReadTimeout(120_000);
            int code = c.getResponseCode();
            if (code == 404) throw new NotFound("File not ready yet");
            if (code != 200) throw new IOException("Download failed: HTTP " + code);
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        } finally {
            c.disconnect();
        }
    }

    private HttpURLConnection open(String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(30_000);
        c.setUseCaches(false);
        c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }

    private String post(String path, String json) throws IOException {
        HttpURLConnection c = open(path);
        try {
            byte[] b = json.getBytes(StandardCharsets.UTF_8);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setFixedLengthStreamingMode(b.length);
            try (OutputStream os = c.getOutputStream()) { os.write(b); }
            int code = c.getResponseCode();
            if (code == 401) throw new IOException("Wrong device key - check the app settings");
            InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
            String text = in == null ? "" : new String(Ipp.readAll(in), StandardCharsets.UTF_8);
            if (code >= 400) throw new IOException("Server error " + code + " " + text);
            return text;
        } finally {
            c.disconnect();
        }
    }
}
