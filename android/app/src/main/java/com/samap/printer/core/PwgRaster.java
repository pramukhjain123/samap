package com.samap.printer.core;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Writes PWG Raster (PWG 5102.4), the image format every IPP Everywhere / Mopria printer understands.
 * 8-bit sGray or sRGB, run-length compressed, one 1796-byte header per page.
 */
public final class PwgRaster {
    private static final int HEADER = 1796;
    private static final int BAND = 256;   // rows rendered at a time (keeps memory small on phones)

    private final OutputStream out;
    private final boolean color;
    private final int dpi;

    public PwgRaster(OutputStream out, boolean color, int dpi) throws IOException {
        this.out = out;
        this.color = color;
        this.dpi = dpi;
        out.write("RaS2".getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * Writes one page.
     * @param widthPt/heightPt  paper size in points (1/72 inch)
     * @param quality           IPP print-quality (3 draft, 4 normal, 5 high), 0 = unspecified
     */
    public void page(Doc.Page src, int width, int height, int widthPt, int heightPt, int quality, int totalPages)
            throws IOException {
        int bpp = color ? 3 : 1;
        int bytesPerLine = width * bpp;
        byte[] h = new byte[HEADER];
        putStr(h, 0, "PwgRaster");
        putInt(h, 276, dpi); putInt(h, 280, dpi);          // HWResolution
        putInt(h, 340, 1);                                  // NumCopies
        putInt(h, 352, widthPt); putInt(h, 356, heightPt);  // PageSize
        putInt(h, 372, width); putInt(h, 376, height);
        putInt(h, 384, 8);                                  // BitsPerColor
        putInt(h, 388, 8 * bpp);                            // BitsPerPixel
        putInt(h, 392, bytesPerLine);
        putInt(h, 396, 0);                                  // ColorOrder: chunky
        putInt(h, 400, color ? 19 : 18);                    // ColorSpace: sRGB / sGray
        putInt(h, 420, bpp);                                // NumColors
        putInt(h, 452, totalPages);                         // TotalPageCount
        putInt(h, 456, 1); putInt(h, 460, 1);               // CrossFeed/Feed transform
        putInt(h, 472, width); putInt(h, 476, height);      // ImageBox right/bottom
        putInt(h, 480, color ? 0xFFFFFF : 0);               // AlternatePrimary
        putInt(h, 484, quality);                            // PrintQuality
        out.write(h);

        int[] argb = new int[width * BAND];
        byte[] prev = null, cur;
        int repeat = 0;
        byte[] enc = new byte[bytesPerLine + bytesPerLine / 2 + 16];
        for (int y0 = 0; y0 < height; y0 += BAND) {
            int rows = Math.min(BAND, height - y0);
            Arrays.fill(argb, 0, width * rows, 0xFFFFFFFF);
            src.band(y0, rows, argb);
            for (int r = 0; r < rows; r++) {
                cur = toLine(argb, r * width, width, bpp);
                if (prev != null && repeat < 255 && Arrays.equals(prev, cur)) { repeat++; continue; }
                if (prev != null) writeLine(prev, repeat, bpp, enc);
                prev = cur;
                repeat = 0;
            }
        }
        if (prev != null) writeLine(prev, repeat, bpp, enc);
    }

    private byte[] toLine(int[] argb, int off, int width, int bpp) {
        byte[] line = new byte[width * bpp];
        for (int x = 0; x < width; x++) {
            int p = argb[off + x];
            int a = (p >>> 24) & 0xFF, r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
            if (a < 255) {                                   // flatten onto white paper
                r = (r * a + 255 * (255 - a)) / 255;
                g = (g * a + 255 * (255 - a)) / 255;
                b = (b * a + 255 * (255 - a)) / 255;
            }
            if (bpp == 3) {
                line[3 * x] = (byte) r; line[3 * x + 1] = (byte) g; line[3 * x + 2] = (byte) b;
            } else {
                line[x] = (byte) ((r * 299 + g * 587 + b * 114 + 500) / 1000);
            }
        }
        return line;
    }

    /** PackBits-style coding: count 0..127 = repeat next pixel count+1 times; 129..255 = 257-count literal pixels. */
    private void writeLine(byte[] line, int repeat, int bpp, byte[] enc) throws IOException {
        int n = line.length / bpp, o = 0, x = 0;
        enc[o++] = (byte) repeat;
        while (x < n) {
            int run = 1;
            while (x + run < n && run < 128 && samePixel(line, x, x + run, bpp)) run++;
            if (run >= 2) {
                enc = ensure(enc, o + 1 + bpp);
                enc[o++] = (byte) (run - 1);
                System.arraycopy(line, x * bpp, enc, o, bpp); o += bpp;
                x += run;
                continue;
            }
            int lit = 1;
            while (x + lit < n && lit < 128
                    && !(x + lit + 1 < n && samePixel(line, x + lit, x + lit + 1, bpp))) lit++;
            enc = ensure(enc, o + 1 + lit * bpp);
            enc[o++] = (byte) (lit == 1 ? 0 : 257 - lit);
            System.arraycopy(line, x * bpp, enc, o, lit * bpp); o += lit * bpp;
            x += lit;
        }
        out.write(enc, 0, o);
    }

    private static byte[] ensure(byte[] b, int need) { return need <= b.length ? b : Arrays.copyOf(b, need * 2); }

    private static boolean samePixel(byte[] l, int a, int b, int bpp) {
        for (int k = 0; k < bpp; k++) if (l[a * bpp + k] != l[b * bpp + k]) return false;
        return true;
    }

    private static void putInt(byte[] h, int off, int v) {
        h[off] = (byte) (v >>> 24); h[off + 1] = (byte) (v >>> 16); h[off + 2] = (byte) (v >>> 8); h[off + 3] = (byte) v;
    }

    private static void putStr(byte[] h, int off, String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, h, off, b.length);
    }
}
