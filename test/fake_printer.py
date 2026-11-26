"""Fake IPP printer for testing the Samap app core without real hardware.

python fake_printer.py --port 8631 --out /tmp/printed [--formats application/pdf,image/jpeg,image/pwg-raster]
                       [--no-page-ranges] [--jam]
Every received document is saved; PWG raster is decoded into PNG files so you can look at the result.
"""
import argparse, http.server, os, struct, threading, time

ap = argparse.ArgumentParser()
ap.add_argument("--port", type=int, default=8631)
ap.add_argument("--host", default="127.0.0.1")
ap.add_argument("--out", default="/tmp/printed")
ap.add_argument("--formats", default="application/pdf,image/jpeg,image/pwg-raster,application/octet-stream")
ap.add_argument("--no-page-ranges", action="store_true")
ap.add_argument("--jam", action="store_true", help="report a paper jam for 7 s after each job arrives")
A = ap.parse_args()
os.makedirs(A.out, exist_ok=True)

STATE = {"jobs": {}, "next": 100, "jam_until": 0, "log": []}
LOCK = threading.Lock()

# ---------------- IPP encoding ----------------
def parse_req(d):
    op = struct.unpack(">H", d[2:4])[0]; rid = struct.unpack(">I", d[4:8])[0]
    i, attrs, last, groups = 8, {}, None, []
    while i < len(d):
        tag = d[i]; i += 1
        if tag == 3: break
        if tag <= 0x0F: groups.append(tag); continue
        nl = struct.unpack(">H", d[i:i+2])[0]; i += 2
        name = d[i:i+nl].decode(); i += nl
        vl = struct.unpack(">H", d[i:i+2])[0]; i += 2
        raw = d[i:i+vl]; i += vl
        if tag in (0x21, 0x23): v = struct.unpack(">i", raw)[0]
        elif tag == 0x33: v = struct.unpack(">ii", raw)
        elif tag == 0x22: v = bool(raw[0])
        else: v = raw.decode(errors="replace")
        if nl: last = name; attrs[name] = []
        attrs[last].append((tag, v))
    return op, rid, attrs, d[i:]

def enc(tag, name, val):
    n = name.encode()
    if tag in (0x21, 0x23): v = struct.pack(">i", val)
    elif tag == 0x22: v = bytes([1 if val else 0])
    elif tag == 0x33: v = struct.pack(">ii", *val)
    elif tag == 0x32: v = struct.pack(">iib", *val)
    elif tag in (0x34, 0x37, 0x4A) and val is None: v = b""
    else: v = val.encode()
    return bytes([tag]) + struct.pack(">H", len(n)) + n + struct.pack(">H", len(v)) + v

def multi(tag, name, vals):
    return b"".join(enc(tag, name if k == 0 else "", v) for k, v in enumerate(vals))

def response(status, rid, groups):
    out = struct.pack(">BBHI", 2, 0, status, rid)
    out += b"\x01" + enc(0x47, "attributes-charset", "utf-8") + enc(0x48, "attributes-natural-language", "en")
    for gtag, body in groups: out += bytes([gtag]) + body
    return out + b"\x03"

def printer_attrs():
    jam = time.time() < STATE["jam_until"]
    busy = any(j["state"] == 5 for j in STATE["jobs"].values())
    media_col = (enc(0x34, "media-col-database", None) + enc(0x4A, "", "media-size") + enc(0x34, "", None)
                 + enc(0x4A, "", "x-dimension") + enc(0x21, "", 21000) + enc(0x37, "", None) + enc(0x37, "", None))
    return (enc(0x41, "printer-make-and-model", "Brother DCP-T520W (FAKE)")
            + enc(0x42, "printer-name", "fake")
            + enc(0x23, "printer-state", 5 if jam else (4 if busy else 3))
            + multi(0x44, "printer-state-reasons", ["media-jam-error"] if jam else ["none"])
            + enc(0x22, "printer-is-accepting-jobs", True)
            + media_col
            + multi(0x49, "document-format-supported", A.formats.split(","))
            + multi(0x44, "print-color-mode-supported", ["auto", "color", "monochrome"])
            + multi(0x23, "print-quality-supported", [3, 4, 5])
            + multi(0x44, "media-supported", ["iso_a4_210x297mm", "iso_a5_148x210mm", "na_index-4x6_4x6in"])
            + enc(0x44, "media-default", "iso_a4_210x297mm")
            + enc(0x33, "copies-supported", (1, 99))
            + enc(0x22, "page-ranges-supported", not A.no_page_ranges)
            + multi(0x44, "print-scaling-supported", ["auto", "fit", "fill", "none"])
            + multi(0x32, "pwg-raster-document-resolution-supported", [(300, 300, 3), (600, 600, 3)])
            + multi(0x44, "pwg-raster-document-type-supported", ["sgray_8", "srgb_8"]))

# ---------------- PWG raster decoder (independent from the Java encoder) ----------------
def decode_pwg(data, stem):
    from PIL import Image
    assert data[:4] == b"RaS2", "bad sync word %r" % data[:4]
    i, page, info = 4, 0, []
    while i < len(data):
        h = data[i:i+1796]; i += 1796
        assert h[:9] == b"PwgRaster", "bad header"
        g = lambda off: struct.unpack(">I", h[off:off+4])[0]
        w, hgt, bpp, bpl, cs, ncol = g(372), g(376), g(388), g(392), g(400), g(420)
        res, size, total, q = (g(276), g(280)), (g(352), g(356)), g(452), g(484)
        assert bpl == w * bpp // 8
        px = bpp // 8
        rows, y = [], 0
        while y < hgt:
            rep = data[i] + 1; i += 1
            line, x = bytearray(), 0
            while x < w:
                c = data[i]; i += 1
                if c <= 127:
                    line += data[i:i+px] * (c + 1); i += px; x += c + 1
                elif c == 128:
                    line += b"\xff" * (px * (w - x)); x = w
                else:
                    n = 257 - c; line += data[i:i+n*px]; i += n * px; x += n
            assert len(line) == bpl, "line length %d != %d" % (len(line), bpl)
            for _ in range(rep): rows.append(bytes(line))
            y += rep
        assert y == hgt, "rows %d != %d" % (y, hgt)
        mode = "RGB" if px == 3 else "L"
        img = Image.frombytes(mode, (w, hgt), b"".join(rows))
        page += 1
        fn = "%s-p%d.png" % (stem, page)
        img.save(fn)
        info.append(dict(page=page, w=w, h=hgt, dpi=res, pt=size, cs=cs, colors=ncol, total=total, quality=q, png=fn))
    return info

# ---------------- HTTP ----------------
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0))
        body = self.rfile.read(n)
        op, rid, attrs, doc = parse_req(body)
        with LOCK:
            out = self.handle_op(op, rid, attrs, doc)
        self.send_response(200)
        self.send_header("Content-Type", "application/ipp")
        self.send_header("Content-Length", str(len(out)))
        self.end_headers()
        self.wfile.write(out)

    def handle_op(self, op, rid, attrs, doc):
        if self.path not in ("/ipp/print",):
            return response(0x0400, rid, [])
        if op == 0x000B:
            return response(0, rid, [(0x04, printer_attrs())])
        if op == 0x0002:
            fmt = attrs.get("document-format", [(0, "application/octet-stream")])[0][1]
            if fmt not in A.formats.split(","):
                return response(0x040A, rid, [])
            jid = STATE["next"]; STATE["next"] += 1
            ext = {"application/pdf": "pdf", "image/jpeg": "jpg", "image/pwg-raster": "pwg"}.get(fmt, "bin")
            fn = os.path.join(A.out, "job%d.%s" % (jid, ext))
            open(fn, "wb").write(doc)
            job_attrs = {k: [v for _, v in vs] for k, vs in attrs.items()
                         if k not in ("attributes-charset", "attributes-natural-language")}
            rec = dict(id=jid, fmt=fmt, file=fn, bytes=len(doc), attrs=job_attrs, polls=0, state=5)
            if fmt == "image/pwg-raster":
                rec["pages"] = decode_pwg(doc, os.path.join(A.out, "job%d" % jid))
            STATE["jobs"][jid] = rec
            if A.jam: STATE["jam_until"] = time.time() + 7
            STATE["log"].append(rec)
            print("JOB", jid, fmt, len(doc), "bytes", job_attrs, flush=True)
            for p in rec.get("pages", []): print("   page", p, flush=True)
            return response(0, rid, [(0x02, enc(0x21, "job-id", jid) + enc(0x23, "job-state", 3)
                                       + enc(0x45, "job-uri", "ipp://x/jobs/%d" % jid))])
        if op == 0x0009:
            jid = attrs["job-id"][0][1]
            j = STATE["jobs"].get(jid)
            if not j: return response(0x0406, rid, [])
            j["polls"] += 1
            if time.time() >= STATE["jam_until"] and j["polls"] >= 2: j["state"] = 9
            print("  job", jid, "state", j["state"], flush=True)
            return response(0, rid, [(0x02, enc(0x23, "job-state", j["state"]) + enc(0x44, "job-state-reasons", "none"))])
        return response(0x0501, rid, [])

print("Fake printer on port", A.port, "formats", A.formats, flush=True)
http.server.ThreadingHTTPServer((A.host, A.port), H).serve_forever()
