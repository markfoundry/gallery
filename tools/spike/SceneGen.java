import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.FileImageOutputStream;

/**
 * Throwaway spike tool (branch spike/promptseg): synthetic test scenes with a ground-truth mask per subject and the press points.
 * Writes next to each other, per scene: NAME.jpg, NAME.gt0.png (, gt1 ...) and NAME.points (lines: fx fy tag).
 * Tags: sub:K = press on the main body of subject K; part:K = press on a distinct part of it (head, leaf, flower, hub); thin:K = press on a thin line of it; bg = press on background; shadow, between, gap, near = background spots of a kind.
 * Natural photos are NOT covered by any of this: it is synthetic. java tools/spike/SceneGen.java <out-dir>
 */
public class SceneGen {
    // ---- noise and blur -----------------------------------------------------------------------------------------------
    static float[] fbm(int w, int h, int baseCell, int octaves, long seed) {
        float[] out = new float[w * h];
        float amp = 1, total = 0;
        Random r = new Random(seed);
        for (int o = 0; o < octaves; o++) {
            int cell = Math.max(2, baseCell >> o);
            int gw = w / cell + 3, gh = h / cell + 3;
            float[] g = new float[gw * gh];
            for (int i = 0; i < g.length; i++) g[i] = r.nextFloat();
            for (int y = 0; y < h; y++) {
                float fy = (float) y / cell; int y0 = (int) fy; float ty = fy - y0; ty = ty * ty * (3 - 2 * ty);
                for (int x = 0; x < w; x++) {
                    float fx = (float) x / cell; int x0 = (int) fx; float tx = fx - x0; tx = tx * tx * (3 - 2 * tx);
                    float a = g[y0 * gw + x0], b = g[y0 * gw + x0 + 1], c = g[(y0 + 1) * gw + x0], d = g[(y0 + 1) * gw + x0 + 1];
                    out[y * w + x] += amp * ((a + (b - a) * tx) + ((c + (d - c) * tx) - (a + (b - a) * tx)) * ty);
                }
            }
            total += amp; amp *= 0.5f;
        }
        for (int i = 0; i < out.length; i++) out[i] /= total;
        return out;
    }

    static void boxBlur(float[] a, int w, int h, int r) {
        float[] t = new float[a.length];
        for (int pass = 0; pass < 3; pass++) {
            for (int y = 0; y < h; y++) { // horizontal
                double sum = 0; int base = y * w;
                for (int x = -r; x <= r; x++) sum += a[base + Math.min(w - 1, Math.max(0, x))];
                for (int x = 0; x < w; x++) {
                    t[base + x] = (float) (sum / (2 * r + 1));
                    sum += a[base + Math.min(w - 1, x + r + 1)] - a[base + Math.max(0, x - r)];
                }
            }
            for (int x = 0; x < w; x++) { // vertical
                double sum = 0;
                for (int y = -r; y <= r; y++) sum += t[Math.min(h - 1, Math.max(0, y)) * w + x];
                for (int y = 0; y < h; y++) {
                    a[y * w + x] = (float) (sum / (2 * r + 1));
                    sum += t[Math.min(h - 1, y + r + 1) * w + x] - t[Math.max(0, y - r) * w + x];
                }
            }
        }
    }

    // ---- a scene ----------------------------------------------------------------------------------------------------------
    static class Scene {
        final String name; final int w, h;
        final BufferedImage img;
        final List<BufferedImage> gts = new ArrayList<>();
        final StringBuilder points = new StringBuilder();
        final Random rnd;

        Scene(String name, int w, int h, long seed) {
            this.name = name; this.w = w; this.h = h; this.rnd = new Random(seed);
            img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        }

        static int rgb(float r, float g, float b) { return (clamp(r) << 16) | (clamp(g) << 8) | clamp(b); }
        static int clamp(float v) { return Math.max(0, Math.min(255, Math.round(v))); }
        static float[] c(int hex) { return new float[]{(hex >> 16) & 255, (hex >> 8) & 255, hex & 255}; }

        /** Fills the picture by f(x, y, n1, n2) -> {r,g,b}, n1 a coarse and n2 a fine noise field (0..1). */
        void texture(java.util.function.Function<float[], float[]> f, int coarseCell) {
            float[] n1 = fbm(w, h, coarseCell, 4, rnd.nextLong());
            float[] n2 = fbm(w, h, 8, 2, rnd.nextLong());
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                float[] o = f.apply(new float[]{x, y, n1[y * w + x], n2[y * w + x]});
                img.setRGB(x, y, rgb(o[0], o[1], o[2]));
            }
        }

        int subject() { BufferedImage g = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY); gts.add(g); return gts.size() - 1; }

        /** Draws [s] with [p] on the picture (anti-aliased) and, for subject [k] (>= 0), white on its ground truth (hard edge). */
        void add(int k, Shape s, Paint p) {
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setPaint(p); g.fill(s); g.dispose();
            if (k >= 0) { Graphics2D t = gts.get(k).createGraphics(); t.setColor(Color.WHITE); t.fill(s); t.dispose(); }
        }

        static Shape stroke(Shape line, float width) { return new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(line); }

        /** A soft shadow of [s] moved by (dx, dy), blurred by [blur] pixels, darkening by up to [alpha]. */
        void shadow(Shape s, double dx, double dy, int blur, float alpha) {
            BufferedImage m = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
            Graphics2D g = m.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.WHITE); g.fill(AffineTransform.getTranslateInstance(dx, dy).createTransformedShape(s)); g.dispose();
            float[] a = new float[w * h];
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) a[y * w + x] = (m.getRaster().getSample(x, y, 0)) / 255f;
            boxBlur(a, w, h, Math.max(1, blur / 2));
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                float k = 1 - alpha * a[y * w + x];
                if (k >= 0.999f) continue;
                int p = img.getRGB(x, y);
                img.setRGB(x, y, rgb(((p >> 16) & 255) * k, ((p >> 8) & 255) * k, (p & 255) * k));
            }
        }

        void grain(float amount) {
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                float n = (rnd.nextFloat() - 0.5f) * 2 * amount;
                int p = img.getRGB(x, y);
                img.setRGB(x, y, rgb(((p >> 16) & 255) + n, ((p >> 8) & 255) + n, (p & 255) + n));
            }
        }

        void point(double x, double y, String tag) { points.append(String.format("%.4f %.4f %s%n", x / w, y / h, tag)); }

        void save(File dir) throws Exception {
            grain(2.5f);
            ImageWriter wr = ImageIO.getImageWritersByFormatName("jpg").next();
            ImageWriteParam pr = wr.getDefaultWriteParam();
            pr.setCompressionMode(ImageWriteParam.MODE_EXPLICIT); pr.setCompressionQuality(0.92f);
            File jpg = new File(dir, name + ".jpg");
            try (FileImageOutputStream o = new FileImageOutputStream(jpg)) { wr.setOutput(o); wr.write(null, new IIOImage(img, null, null), pr); }
            wr.dispose();
            for (int k = 0; k < gts.size(); k++) ImageIO.write(gts.get(k), "png", new File(dir, name + ".gt" + k + ".png"));
            try (PrintWriter p = new PrintWriter(new File(dir, name + ".points"))) { p.print(points); }
        }
    }

    static Paint sphere(double cx, double cy, double r, int light, int dark) {
        return new RadialGradientPaint(new Point2D.Double(cx, cy), (float) r, new Point2D.Double(cx - r * 0.35, cy - r * 0.4), new float[]{0f, 1f}, new Color[]{new Color(light), new Color(dark)}, MultipleGradientPaint.CycleMethod.NO_CYCLE);
    }

    static Paint vert(double y0, double y1, int top, int bottom) { return new GradientPaint(0, (float) y0, new Color(top), 0, (float) y1, new Color(bottom)); }

    static Paint horiz(double x0, double x1, int left, int right) { return new GradientPaint((float) x0, 0, new Color(left), (float) x1, 0, new Color(right)); }

    static float mix(float a, float b, float t) { return a + (b - a) * t; }

    static float[] lerp(float[] a, float[] b, float t) { return new float[]{mix(a[0], b[0], t), mix(a[1], b[1], t), mix(a[2], b[2], t)}; }

    // ---- the scenes --------------------------------------------------------------------------------------------------------
    static void wood(Scene s, int dark, int light) {
        float[] a = Scene.c(dark), b = Scene.c(light);
        s.texture(p -> { float v = (float) (Math.sin((p[1] + 90 * p[2]) * 0.09) * 0.5 + 0.5); return lerp(a, b, 0.25f + 0.55f * v + 0.2f * (p[3] - 0.5f)); }, 160);
    }

    static void cloth(Scene s, int c1, int c2) {
        float[] a = Scene.c(c1), b = Scene.c(c2);
        s.texture(p -> { int x = (int) p[0], y = (int) p[1]; float weave = ((x / 5 + y / 5) & 1) * 0.22f; float check = (((x / 70) + (y / 70)) & 1) * 0.35f; return lerp(a, b, Math.min(1, weave + check + 0.35f * (p[2] - 0.5f))); }, 120);
    }

    static void soft(Scene s, int top, int bottom, float noise) {
        float[] a = Scene.c(top), b = Scene.c(bottom);
        s.texture(p -> lerp(a, b, Math.min(1, Math.max(0, p[1] / s.h + noise * (p[2] - 0.5f)))), 300);
    }

    static void gravel(Scene s) {
        s.texture(p -> { float v = p[3]; float t = p[2]; return new float[]{90 + 110 * v * (0.6f + 0.4f * t), 85 + 100 * v, 78 + 90 * v * (1.2f - 0.4f * t)}; }, 60);
    }

    static void stripes(Scene s, int c1, int c2) {
        float[] a = Scene.c(c1), b = Scene.c(c2);
        s.texture(p -> { float v = (float) (Math.sin((p[0] * 0.8 + p[1] * 0.35) * 0.07) * 0.5 + 0.5); return lerp(a, b, Math.min(1, 0.3f * p[2] + 0.55f * v + 0.2f * p[3])); }, 90);
    }

    static void ballOnWood(File d) throws Exception {
        Scene s = new Scene("sc01_ball_wood", 1200, 900, 1);
        wood(s, 0x4a2c14, 0xb07a44);
        Shape ball = new Ellipse2D.Double(450, 320, 300, 300);
        s.shadow(new Ellipse2D.Double(470, 560, 330, 90), 40, 40, 30, 0.6f);
        s.shadow(ball, 50, 70, 40, 0.35f);
        int k = s.subject();
        s.add(k, ball, sphere(600, 470, 150, 0xff8a7a, 0x8c1010));
        s.point(600, 470, "sub:0"); s.point(130, 110, "bg"); s.point(1080, 780, "bg"); s.point(690, 640, "shadow"); s.point(300, 470, "near");
        s.save(d);
    }

    static void twoBoxes(File d) throws Exception {
        Scene s = new Scene("sc02_two_boxes_cloth", 1200, 900, 2);
        cloth(s, 0xc8c0a8, 0x7a6e58);
        Shape box = new RoundRectangle2D.Double(200, 280, 280, 340, 40, 40);
        Area cyl = new Area(new Rectangle2D.Double(700, 330, 220, 270)); cyl.add(new Area(new Ellipse2D.Double(700, 590, 220, 60))); cyl.add(new Area(new Ellipse2D.Double(700, 300, 220, 60)));
        s.shadow(box, 40, 50, 36, 0.5f); s.shadow(cyl, 50, 40, 36, 0.5f);
        int k0 = s.subject(), k1 = s.subject();
        s.add(k0, box, horiz(200, 480, 0x5a8bd6, 0x1d3f87));
        s.add(k1, cyl, horiz(700, 920, 0xffe27a, 0xb88a00));
        s.add(k1, new Ellipse2D.Double(700, 300, 220, 60), new Color(0xfff2b0));
        s.point(340, 450, "sub:0"); s.point(810, 450, "sub:1"); s.point(590, 520, "between"); s.point(90, 100, "bg"); s.point(1100, 820, "bg");
        s.save(d);
    }

    static void smallMug(File d) throws Exception {
        Scene s = new Scene("sc03_small_mug", 1200, 900, 3);
        soft(s, 0xd8dde8, 0x8f98a8, 0.5f);
        Area mug = new Area(new RoundRectangle2D.Double(770, 560, 130, 150, 14, 14));
        Area handle = new Area(Scene.stroke(new Arc2D.Double(880, 590, 60, 80, -90, 180, Arc2D.OPEN), 14)); mug.add(handle);
        s.shadow(mug, 30, 25, 20, 0.5f);
        int k = s.subject();
        s.add(k, mug, horiz(770, 900, 0xf5f5f5, 0xa0a0a8));
        s.point(835, 640, "sub:0"); s.point(940, 630, "thin:0"); s.point(250, 250, "bg"); s.point(835, 450, "near"); s.point(1100, 800, "bg");
        s.save(d);
    }

    static void plant(File d) throws Exception {
        Scene s = new Scene("sc04_plant_thin", 1200, 900, 4);
        soft(s, 0xe8e2d4, 0xb9ad94, 0.35f);
        Area plant = new Area();
        Path2D pot = new Path2D.Double(); pot.moveTo(480, 640); pot.lineTo(720, 640); pot.lineTo(680, 840); pot.lineTo(520, 840); pot.closePath();
        s.shadow(pot, 50, 14, 24, 0.5f);
        int k = s.subject();
        s.add(k, pot, horiz(480, 720, 0xc9663a, 0x7a3418));
        s.add(k, Scene.stroke(new Line2D.Double(600, 640, 600, 250), 6), new Color(0x2e6b2c));
        for (int i = 0; i < 5; i++) {
            double y = 330 + i * 60; double dir = i % 2 == 0 ? 1 : -1;
            s.add(k, Scene.stroke(new QuadCurve2D.Double(600, y + 30, 600 + dir * 60, y - 10, 600 + dir * 130, y + 10), 4), new Color(0x2e6b2c));
            s.add(k, new Ellipse2D.Double(600 + dir * 130 - (dir > 0 ? 0 : 70), y - 18, 70, 36), new Color(0x3c8a37));
        }
        s.point(600, 750, "sub:0"); s.point(600, 420, "thin:0"); s.point(662, 335, "thin:0"); s.point(765, 330, "part:0"); s.point(250, 300, "bg"); s.point(950, 600, "bg");
        s.save(d);
    }

    static void wheel(File d) throws Exception {
        Scene s = new Scene("sc05_wheel_thin", 1200, 900, 5);
        gravel(s);
        double cx = 600, cy = 450, r = 280;
        Shape rim = Scene.stroke(new Ellipse2D.Double(cx - r, cy - r, 2 * r, 2 * r), 14);
        s.shadow(rim, 30, 30, 18, 0.45f);
        int k = s.subject();
        s.add(k, rim, new Color(0x202428));
        for (int i = 0; i < 24; i++) { double a = i * Math.PI / 12; s.add(k, Scene.stroke(new Line2D.Double(cx, cy, cx + r * Math.cos(a), cy + r * Math.sin(a)), 2.5f), new Color(0xd0d4d8)); }
        s.add(k, new Ellipse2D.Double(cx - 28, cy - 28, 56, 56), new Color(0x303438));
        s.point(cx + r, cy, "thin:0"); s.point(cx, cy, "part:0"); s.point(cx + 150, cy + 40, "gap"); s.point(80, 80, "bg"); s.point(1120, 840, "bg");
        s.save(d);
    }

    static void figure(File d) throws Exception {
        Scene s = new Scene("sc06_figure_busy", 1200, 900, 6);
        stripes(s, 0xe8d2a0, 0x4a7a9a);
        Area fig = new Area(new RoundRectangle2D.Double(430, 380, 340, 440, 110, 110));
        fig.add(new Area(Scene.stroke(new Line2D.Double(450, 440, 360, 650), 70)));
        fig.add(new Area(Scene.stroke(new Line2D.Double(750, 440, 840, 650), 70)));
        Shape head = new Ellipse2D.Double(520, 190, 160, 190);
        Area all = new Area(fig); all.add(new Area(head));
        s.shadow(all, 50, 40, 36, 0.45f);
        int k = s.subject();
        s.add(k, fig, horiz(360, 840, 0x3e8a4a, 0x1f4a28));
        s.add(k, head, new Color(0xe0b090));
        s.add(k, new Ellipse2D.Double(512, 175, 176, 100), new Color(0x2a1a10));
        s.point(600, 620, "sub:0"); s.point(600, 300, "part:0"); s.point(400, 560, "part:0"); s.point(120, 150, "bg"); s.point(1080, 800, "bg");
        s.save(d);
    }

    static void lowContrast(File d) throws Exception {
        Scene s = new Scene("sc07_lowcontrast_box", 1200, 900, 7);
        soft(s, 0xcdb99a, 0xb6a283, 0.45f);
        Shape box = new RoundRectangle2D.Double(380, 300, 440, 320, 30, 30);
        s.shadow(box, 30, 45, 40, 0.4f);
        int k = s.subject();
        s.add(k, box, vert(300, 620, 0xd9c6a6, 0xc3ae8c));
        s.point(600, 460, "sub:0"); s.point(110, 130, "bg"); s.point(1100, 780, "bg"); s.point(600, 690, "shadow");
        s.save(d);
    }

    static void bgOnly(File d) throws Exception {
        Scene s = new Scene("sc08_background_only", 1200, 900, 8);
        wood(s, 0x6b4b2b, 0xc9a06a);
        for (int i = 0; i < 9; i++) { // knots and stains only, no subject
            double x = 100 + s.rnd.nextDouble() * 1000, y = 80 + s.rnd.nextDouble() * 740, r = 20 + s.rnd.nextDouble() * 50;
            s.add(-1, new Ellipse2D.Double(x, y, r * 1.6, r), new Color(0x3a2410));
        }
        s.point(300, 270, "bg"); s.point(600, 450, "bg"); s.point(960, 680, "bg"); s.point(150, 800, "bg");
        s.save(d);
    }

    static void vase(File d) throws Exception {
        Scene s = new Scene("sc09_vase_portrait", 900, 1200, 9);
        soft(s, 0xf0ece4, 0xc4bcae, 0.3f);
        Area vase = new Area(new Ellipse2D.Double(280, 700, 340, 380)); vase.add(new Area(new RoundRectangle2D.Double(390, 560, 120, 200, 30, 30)));
        s.shadow(vase, 40, 20, 30, 0.5f);
        int k = s.subject();
        s.add(k, vase, horiz(280, 620, 0x6aa6c8, 0x1c4766));
        for (int i = 0; i < 3; i++) {
            double tx = 300 + i * 150, ty = 220 + (i % 2) * 90;
            s.add(k, Scene.stroke(new QuadCurve2D.Double(450, 580, 450 + (tx - 450) * 0.3, 420, tx, ty), 5), new Color(0x2e6b2c));
            Area flower = new Area(new Ellipse2D.Double(tx - 38, ty - 38, 76, 76));
            for (int a = 0; a < 6; a++) flower.add(new Area(new Ellipse2D.Double(tx + 40 * Math.cos(a * Math.PI / 3) - 24, ty + 40 * Math.sin(a * Math.PI / 3) - 24, 48, 48)));
            s.add(k, flower, new Color(0xe85a7a));
            s.add(k, new Ellipse2D.Double(tx - 16, ty - 16, 32, 32), new Color(0xf5d142));
        }
        s.point(450, 900, "sub:0"); s.point(300, 220, "part:0"); s.point(390, 410, "thin:0"); s.point(120, 150, "bg"); s.point(780, 1100, "bg");
        s.save(d);
    }

    static void big(File d) throws Exception {
        Scene s = new Scene("sc10_big_subject", 1200, 900, 10);
        soft(s, 0xb8c8d8, 0x8098b0, 0.2f);
        Shape blob = new Ellipse2D.Double(120, 60, 960, 780);
        int k = s.subject();
        s.add(k, blob, sphere(600, 450, 480, 0xf2d0a0, 0xa06030));
        s.point(600, 450, "sub:0"); s.point(40, 40, "bg"); s.point(1160, 860, "bg");
        s.save(d);
    }

    static void twoSmall(File d) throws Exception {
        Scene s = new Scene("sc11_two_small_balls", 1200, 900, 11);
        soft(s, 0xe6e6ea, 0xa4a8b4, 0.15f);
        int k0 = s.subject(), k1 = s.subject();
        Shape b0 = new Ellipse2D.Double(240, 540, 120, 120), b1 = new Ellipse2D.Double(900, 260, 100, 100);
        s.shadow(b0, 25, 30, 18, 0.5f); s.shadow(b1, 22, 26, 16, 0.5f);
        s.add(k0, b0, sphere(300, 600, 60, 0xff9a9a, 0xa01818));
        s.add(k1, b1, sphere(950, 310, 50, 0x9ad0ff, 0x1858a0));
        s.point(300, 600, "sub:0"); s.point(950, 310, "sub:1"); s.point(600, 450, "bg"); s.point(300, 250, "bg");
        s.save(d);
    }

    static void clutter(File d) throws Exception {
        Scene s = new Scene("sc12_cluttered", 1200, 900, 12);
        cloth(s, 0xb8d0b0, 0x5a7a58);
        Shape[] shapes = {
            new RoundRectangle2D.Double(120, 380, 240, 200, 24, 24),
            new Ellipse2D.Double(470, 330, 260, 260),
            new Rectangle2D.Double(830, 420, 230, 150),
        };
        int[][] colors = {{0xe8603a, 0x8a2410}, {0xf4d03a, 0xa07a00}, {0x6a5acd, 0x2a1a7a}};
        for (Shape sh : shapes) s.shadow(sh, 35, 40, 30, 0.5f);
        for (int i = 0; i < 3; i++) {
            int k = s.subject();
            Rectangle2D b = shapes[i].getBounds2D();
            s.add(k, shapes[i], horiz(b.getMinX(), b.getMaxX(), colors[i][0], colors[i][1]));
        }
        s.point(240, 480, "sub:0"); s.point(600, 460, "sub:1"); s.point(945, 495, "sub:2"); s.point(420, 740, "bg"); s.point(600, 120, "bg");
        s.save(d);
    }

    public static void main(String[] a) throws Exception {
        File dir = new File(a[0]); dir.mkdirs();
        System.setProperty("java.awt.headless", "true");
        ballOnWood(dir); twoBoxes(dir); smallMug(dir); plant(dir); wheel(dir); figure(dir); lowContrast(dir); bgOnly(dir); vase(dir); big(dir); twoSmall(dir); clutter(dir);
        System.out.println("scenes written to " + dir);
    }
}
