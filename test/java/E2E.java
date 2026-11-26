import com.samap.printer.core.Doc;
import com.samap.printer.core.PrintAgent;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;

/** Runs the real PrintAgent on a laptop against the local Worker and the fake printer. */
public class E2E {
    /** Desktop stand-in for the Android renderer (photos only). */
    static class AwtOpener implements Doc.Opener {
        public Doc.Document open(File file, String mime) throws IOException {
            if (!mime.startsWith("image/")) throw new IOException("Test opener only renders photos");
            BufferedImage img = ImageIO.read(file);
            return new Doc.Document() {
                public int pageCount() { return 1; }
                public int[] pageSize(int i) { return new int[]{img.getWidth(), img.getHeight()}; }
                public Doc.Page open(int i, int w, int h, Doc.Layout lay) {
                    return new Doc.Page() {
                        public void band(int y0, int rows, int[] argb) {
                            BufferedImage band = new BufferedImage(w, rows, BufferedImage.TYPE_INT_ARGB);
                            Graphics2D g = band.createGraphics();
                            g.setColor(java.awt.Color.WHITE);
                            g.fillRect(0, 0, w, rows);
                            double[] m = lay.matrix(y0);
                            g.setTransform(new AffineTransform(m[0], m[3], m[1], m[4], m[2], m[5]));
                            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                            g.drawImage(img, 0, 0, null);
                            g.dispose();
                            band.getRGB(0, 0, w, rows, argb, 0, w);
                        }
                        public void close() {}
                    };
                }
                public void close() {}
            };
        }
    }

    public static void main(String[] a) throws Exception {
        PrintAgent.Config c = new PrintAgent.Config();
        c.server = a[0];
        c.token = a[1];
        c.fixedPrinter = a[2];
        c.workDir = new File(a[3]);
        c.workDir.mkdirs();
        c.opener = new AwtOpener();
        c.pollMs = 1500;
        int seconds = Integer.parseInt(a[4]);
        PrintAgent agent = new PrintAgent(c, new PrintAgent.Listener() {
            String last = "";
            public void status(String m, String p) {
                String s = m + " | " + p;
                if (!s.equals(last)) System.out.println("[status] " + s);
                last = s;
            }
            public void alert(String t, String x) { System.out.println("[ALERT] " + t + " :: " + x); }
            public void clearAlert() { System.out.println("[alert cleared]"); }
            public void log(String l) { System.out.println("[log] " + l); }
            public void savePrinter(String hp) { System.out.println("[saved printer] " + hp); }
        });
        Thread t = new Thread(agent);
        t.start();
        Thread.sleep(seconds * 1000L);
        agent.stop();
        t.join(5000);
        System.out.println("E2E done");
    }
}
