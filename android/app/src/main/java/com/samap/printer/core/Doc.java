package com.samap.printer.core;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;

/** Platform hooks for turning a file into pixels (Android: PdfRenderer/BitmapFactory; tests: java.awt). */
public final class Doc {
    private Doc() {}

    /** One page rendered at printer resolution, read top to bottom in bands. */
    public interface Page extends Closeable {
        /** Fills argb[0 .. width*rows) with rows y0 .. y0+rows-1 (white background, 0xAARRGGBB). */
        void band(int y0, int rows, int[] argb) throws IOException;
    }

    public interface Document extends Closeable {
        int pageCount() throws IOException;

        /** Source size of a page in any unit (points for PDF, pixels for photos). */
        int[] pageSize(int index) throws IOException;

        /** Prepares page {@code index} drawn onto a {@code width x height} canvas using {@code layout}. */
        Page open(int index, int width, int height, Layout layout) throws IOException;
    }

    public interface Opener {
        Document open(File file, String mime) throws IOException;
    }

    /**
     * Where a source page lands on the paper: optional 90 degree turn (so landscape photos use the
     * whole sheet), uniform scale, and centring. Shared by every platform so output is identical.
     */
    public static final class Layout {
        public final boolean rotate;
        public final double scale, dx, dy;
        public final int srcW, srcH;

        public Layout(boolean rotate, double scale, double dx, double dy, int srcW, int srcH) {
            this.rotate = rotate; this.scale = scale; this.dx = dx; this.dy = dy; this.srcW = srcW; this.srcH = srcH;
        }

        public static Layout compute(int srcW, int srcH, int dstW, int dstH, boolean fill, int margin) {
            boolean rotate = (srcW > srcH) != (dstW > dstH) && srcW != srcH;
            double cw = rotate ? srcH : srcW, ch = rotate ? srcW : srcH;
            double s = fill ? Math.max(dstW / cw, dstH / ch)
                            : Math.min((dstW - 2.0 * margin) / cw, (dstH - 2.0 * margin) / ch);
            return new Layout(rotate, s, (dstW - cw * s) / 2.0, (dstH - ch * s) / 2.0, srcW, srcH);
        }

        /**
         * Affine matrix mapping source coordinates to band coordinates (band starts at row y0):
         * {m00, m01, m02, m10, m11, m12}, i.e. x' = m00*x + m01*y + m02, y' = m10*x + m11*y + m12.
         * Same order as android.graphics.Matrix.setValues (first six entries).
         */
        public double[] matrix(int y0) {
            if (rotate) return new double[]{0, -scale, scale * srcH + dx, scale, 0, dy - y0};
            return new double[]{scale, 0, dx, 0, scale, dy - y0};
        }
    }
}
