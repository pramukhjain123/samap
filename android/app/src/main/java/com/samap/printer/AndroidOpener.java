package com.samap.printer;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import com.samap.printer.core.Doc;

import java.io.File;
import java.io.IOException;

/** Renders PDFs (PdfRenderer) and photos (BitmapFactory) into pixel bands for PWG raster printing. */
final class AndroidOpener implements Doc.Opener {

    @Override
    public Doc.Document open(File file, String mime) throws IOException {
        if ("application/pdf".equals(mime)) return new PdfDoc(file);
        return new ImageDoc(file);
    }

    static Matrix toMatrix(double[] v) {
        Matrix m = new Matrix();
        m.setValues(new float[]{(float) v[0], (float) v[1], (float) v[2],
                (float) v[3], (float) v[4], (float) v[5], 0f, 0f, 1f});
        return m;
    }

    /** Reusable band bitmap (same height except the last band of a page). */
    private static final class Bands {
        private final int width;
        private Bitmap bmp;

        Bands(int width) { this.width = width; }

        Bitmap get(int rows) {
            if (bmp == null || bmp.getHeight() != rows) {
                if (bmp != null) bmp.recycle();
                bmp = Bitmap.createBitmap(width, rows, Bitmap.Config.ARGB_8888);
            }
            bmp.eraseColor(Color.WHITE);
            return bmp;
        }

        void recycle() {
            if (bmp != null) bmp.recycle();
            bmp = null;
        }
    }

    // ------------------------------------------------------------------ PDF
    private static final class PdfDoc implements Doc.Document {
        private final ParcelFileDescriptor fd;
        private final PdfRenderer renderer;

        PdfDoc(File f) throws IOException {
            fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            try {
                renderer = new PdfRenderer(fd);
            } catch (IOException | SecurityException e) {
                fd.close();
                throw new IOException("Can't open this PDF (it may be password protected or damaged)");
            }
        }

        @Override public int pageCount() { return renderer.getPageCount(); }

        @Override
        public int[] pageSize(int index) {
            PdfRenderer.Page p = renderer.openPage(index);
            try { return new int[]{p.getWidth(), p.getHeight()}; }
            finally { p.close(); }
        }

        @Override
        public Doc.Page open(int index, int width, int height, Doc.Layout layout) {
            final PdfRenderer.Page page = renderer.openPage(index);
            final Bands bands = new Bands(width);
            return new Doc.Page() {
                @Override
                public void band(int y0, int rows, int[] argb) {
                    Bitmap b = bands.get(rows);
                    page.render(b, null, toMatrix(layout.matrix(y0)), PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                    b.getPixels(argb, 0, width, 0, 0, width, rows);
                }

                @Override
                public void close() {
                    page.close();
                    bands.recycle();
                }
            };
        }

        @Override
        public void close() throws IOException {
            renderer.close();
            fd.close();
        }
    }

    // ---------------------------------------------------------------- Photo
    private static final class ImageDoc implements Doc.Document {
        private final Bitmap img;

        ImageDoc(File f) throws IOException {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            if (o.outWidth <= 0) throw new IOException("Can't read this photo");
            int sample = 1;
            while (o.outWidth / sample > 4000 || o.outHeight / sample > 4000) sample *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = sample;
            d.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), d);
            if (b == null) throw new IOException("Can't read this photo");
            img = b;
        }

        @Override public int pageCount() { return 1; }

        @Override public int[] pageSize(int index) { return new int[]{img.getWidth(), img.getHeight()}; }

        @Override
        public Doc.Page open(int index, int width, int height, Doc.Layout layout) {
            final Bands bands = new Bands(width);
            final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            return new Doc.Page() {
                @Override
                public void band(int y0, int rows, int[] argb) {
                    Bitmap b = bands.get(rows);
                    new Canvas(b).drawBitmap(img, toMatrix(layout.matrix(y0)), paint);
                    b.getPixels(argb, 0, width, 0, 0, width, rows);
                }

                @Override public void close() { bands.recycle(); }
            };
        }

        @Override public void close() { img.recycle(); }
    }
}
