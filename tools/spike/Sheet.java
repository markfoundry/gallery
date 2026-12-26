import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Throwaway spike tool (branch spike/promptseg): scores the harness output against the synthetic ground truth and draws the
 * side-by-side sheets: picture | u2netp | EdgeTAM | SlimSAM, one row per press.
 * java tools/spike/Sheet.java <pictures-dir (with .gt/.points)> <spike-out dir (holds edgetam/files, slimsam/files, u2netp/files)> [<more pictures dir>...]
 * Writes scores.tsv, sheet.png (one row per picture) and sheet-all-N.png (every press) into the spike-out dir.
 * IoU needs a ground truth; pictures without one (natural photos, icon art) are drawn and measured by area only.
 */
public class Sheet {
    record Press(int img, int press, String tag, double fx, double fy, int best, double[] iou, double obj, double[] grid, double area, double decMs, double encMs) {}
    record U2(int img, double peak, double coverage, boolean has, double area, double ms) {}

    static BufferedImage read(File f) throws Exception { return f.isFile() ? ImageIO.read(f) : null; }

    static double iou(BufferedImage a, BufferedImage b) {
        long inter = 0, uni = 0;
        for (int y = 0; y < a.getHeight(); y++) for (int x = 0; x < a.getWidth(); x++) {
            boolean p = (a.getRGB(x, y) & 0xFF) > 127, q = (b.getRGB(x, y) & 0xFF) > 127;
            if (p && q) inter++; if (p || q) uni++;
        }
        return uni == 0 ? Double.NaN : (double) inter / uni;
    }

    static List<String[]> table(File f) throws Exception {
        List<String[]> rows = new ArrayList<>();
        if (!f.isFile()) return rows;
        List<String> lines = Files.readAllLines(f.toPath());
        for (int i = 1; i < lines.size(); i++) if (!lines.get(i).isBlank()) rows.add(lines.get(i).split("\t", -1));
        return rows;
    }

    static double[] nums(String s) { String[] p = s.split(","); double[] v = new double[p.length]; for (int i = 0; i < p.length; i++) v[i] = Double.parseDouble(p[i]); return v; }

    static List<Press> presses(File dir) throws Exception {
        List<Press> out = new ArrayList<>();
        for (String[] r : table(new File(dir, "press.tsv")))
            out.add(new Press(Integer.parseInt(r[1]), Integer.parseInt(r[2]), r[3], Double.parseDouble(r[4]), Double.parseDouble(r[5]), Integer.parseInt(r[6]), nums(r[7]), Double.parseDouble(r[8]), nums(r[9]), Double.parseDouble(r[10]), Double.parseDouble(r[11]), Double.parseDouble(r[12])));
        return out;
    }

    static BufferedImage fit(BufferedImage src, int bw, int bh) {
        double s = Math.min((double) bw / src.getWidth(), (double) bh / src.getHeight());
        int w = Math.max(1, (int) Math.round(src.getWidth() * s)), h = Math.max(1, (int) Math.round(src.getHeight() * s));
        Image sc = src.getScaledInstance(w, h, Image.SCALE_AREA_AVERAGING);
        BufferedImage t = new BufferedImage(bw, bh, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = t.createGraphics(); g.setColor(new Color(0x22262c)); g.fillRect(0, 0, bw, bh);
        g.drawImage(sc, (bw - w) / 2, (bh - h) / 2, null); g.dispose();
        return t;
    }

    static void caption(BufferedImage t, String text) {
        Graphics2D g = t.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        FontMetrics m = g.getFontMetrics();
        int w = m.stringWidth(text) + 8;
        g.setColor(new Color(0, 0, 0, 170)); g.fillRect(0, t.getHeight() - 18, w, 18);
        g.setColor(Color.WHITE); g.drawString(text, 4, t.getHeight() - 5); g.dispose();
    }

    static void marker(BufferedImage img, double fx, double fy) {
        Graphics2D g = img.createGraphics(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        double r = Math.max(6, img.getWidth() / 100.0);
        g.setColor(Color.BLACK); g.setStroke(new BasicStroke((float) (r / 2.2 + 2))); g.drawOval((int) (fx * img.getWidth() - r), (int) (fy * img.getHeight() - r), (int) (2 * r), (int) (2 * r));
        g.setColor(Color.WHITE); g.setStroke(new BasicStroke((float) (r / 2.2))); g.drawOval((int) (fx * img.getWidth() - r), (int) (fy * img.getHeight() - r), (int) (2 * r), (int) (2 * r));
        g.dispose();
    }

    static String fmt(double v) { return Double.isNaN(v) ? "-" : String.format("%.2f", v); }

    public static void main(String[] a) throws Exception {
        System.setProperty("java.awt.headless", "true");
        File out = new File(a[1]);
        List<File> picDirs = new ArrayList<>();
        picDirs.add(new File(a[0]));
        for (int i = 2; i < a.length; i++) picDirs.add(new File(a[i]));
        List<String[]> images = table(new File(out, "slimsam/files/images.tsv"));
        if (images.isEmpty()) images = table(new File(out, "u2netp/files/images.tsv"));
        Map<Integer, String> names = new TreeMap<>();
        for (String[] r : images) names.put(Integer.parseInt(r[0]), r[1]);

        File sd = new File(out, "slimsam/files"), ed = new File(out, "edgetam/files"), ud = new File(out, "u2netp/files");
        Map<String, Press> slim = new HashMap<>(), edge = new HashMap<>();
        for (Press p : presses(sd)) slim.put(p.img + "." + p.press, p);
        for (Press p : presses(ed)) edge.put(p.img + "." + p.press, p);
        Map<Integer, U2> u2 = new HashMap<>();
        for (String[] r : table(new File(ud, "press.tsv"))) u2.put(Integer.parseInt(r[1]), new U2(Integer.parseInt(r[1]), Double.parseDouble(r[2]), Double.parseDouble(r[3]), Boolean.parseBoolean(r[4]), Double.parseDouble(r[5]), Double.parseDouble(r[6])));

        final int TW = 250, TH = 180;
        List<BufferedImage> rowsAll = new ArrayList<>(), rowsFirst = new ArrayList<>();
        StringBuilder scores = new StringBuilder("pic\tpress\ttag\tgt\tslim_best\tslim_pred_iou\tslim_iou_vs_gt\tslim_oracle_iou_vs_gt\tslim_area\tslim_grid_area\tedge_iou_vs_gt\tedge_obj\tu2_iou_vs_gt\tu2_iou_vs_all_gt\tu2_peak\tu2_cov\tu2_area\n");

        for (int idx : names.keySet()) {
            String name = names.get(idx), stem = name.substring(0, name.lastIndexOf('.'));
            File dir = null;
            for (File d : picDirs) if (new File(d, name).isFile()) dir = d;
            BufferedImage pic = ImageIO.read(new File(dir, name));
            // press list from the slimsam run, else u2netp run (one centre press)
            List<Press> list = new ArrayList<>();
            for (int j = 0; ; j++) { Press p = slim.get(idx + "." + j); if (p == null) break; list.add(p); }
            BufferedImage u2ov = read(new File(ud, String.format("i%03d.ov.png", idx)));
            BufferedImage u2mask = read(new File(ud, String.format("i%03d.mask.png", idx)));
            List<BufferedImage> gts = new ArrayList<>();
            for (int k = 0; ; k++) { BufferedImage g = read(new File(dir, stem + ".gt" + k + ".png")); if (g == null) break; gts.add(g); }
            BufferedImage allGt = null;
            if (!gts.isEmpty()) { allGt = new BufferedImage(pic.getWidth(), pic.getHeight(), BufferedImage.TYPE_INT_RGB); for (BufferedImage g : gts) for (int y = 0; y < g.getHeight(); y++) for (int x = 0; x < g.getWidth(); x++) if ((g.getRGB(x, y) & 0xFF) > 127) allGt.setRGB(x, y, 0xFFFFFF); }
            U2 u = u2.get(idx);
            boolean firstDone = false;
            for (Press p : list) {
                int gtIdx = -1;
                int c = p.tag.indexOf(':');
                if (c > 0 && !gts.isEmpty()) gtIdx = Integer.parseInt(p.tag.substring(c + 1));
                BufferedImage gt = gtIdx >= 0 ? gts.get(gtIdx) : null;
                // slimsam: chosen candidate and oracle
                double chosen = Double.NaN, oracle = Double.NaN;
                if (gt != null) {
                    for (int k = 0; k < p.iou.length; k++) {
                        BufferedImage m = read(new File(sd, String.format("i%03d_p%d_c%d.png", idx, p.press, k)));
                        double v = iou(m, gt);
                        if (k == p.best) chosen = v;
                        if (Double.isNaN(oracle) || v > oracle) oracle = v;
                    }
                }
                double edgeIou = Double.NaN, edgeObj = Double.NaN;
                Press ep = edge.get(idx + "." + p.press);
                BufferedImage edgeOv = null;
                if (ep != null) {
                    edgeObj = ep.obj; edgeOv = read(new File(ed, String.format("i%03d_p%d.ov.png", idx, p.press)));
                    if (gt != null) edgeIou = iou(read(new File(ed, String.format("i%03d_p%d_c%d.png", idx, p.press, ep.best))), gt);
                }
                double u2Gt = (gt != null && u2mask != null) ? iou(u2mask, gt) : Double.NaN;
                double u2All = (allGt != null && u2mask != null) ? iou(u2mask, allGt) : Double.NaN;
                scores.append(String.join("\t", stem, "" + p.press, p.tag, gtIdx >= 0 ? "" + gtIdx : "-", "" + p.best, fmt(p.iou[p.best]), fmt(chosen), fmt(oracle), String.format("%.4f", p.area), String.format("%.4f", p.grid[p.best]), fmt(edgeIou), fmt(edgeObj), fmt(u2Gt), fmt(u2All), u == null ? "-" : fmt(u.peak), u == null ? "-" : String.format("%.3f", u.coverage), u == null ? "-" : String.format("%.4f", u.area))).append('\n');

                BufferedImage t0 = fit(pic, TW, TH);
                BufferedImage withMarker = new BufferedImage(pic.getWidth(), pic.getHeight(), BufferedImage.TYPE_INT_RGB);
                withMarker.getGraphics().drawImage(pic, 0, 0, null); marker(withMarker, p.fx, p.fy);
                t0 = fit(withMarker, TW, TH); caption(t0, (stem.length() > 18 ? stem.substring(0, 18) : stem) + " " + p.press + " " + p.tag);
                BufferedImage t1 = u2ov != null ? fit(u2ov, TW, TH) : fit(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), TW, TH);
                caption(t1, "u2netp" + (u2Gt == u2Gt ? " IoU " + fmt(u2Gt) : "") + (u != null ? " cov " + String.format("%.2f", u.coverage) : ""));
                BufferedImage t2;
                if (edgeOv != null) { t2 = fit(edgeOv, TW, TH); caption(t2, "EdgeTAM" + (edgeIou == edgeIou ? " IoU " + fmt(edgeIou) : "") + " obj " + fmt(edgeObj)); }
                else {
                    t2 = fit(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), TW, TH);
                    Graphics2D g = t2.createGraphics(); g.setColor(new Color(0xe0a050)); g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
                    g.drawString("EdgeTAM int8: encoder", 12, 70); g.drawString("does not load on ORT 1.22", 12, 90); g.drawString("CPU (ConvInteger, int8 W)", 12, 110); g.dispose();
                }
                BufferedImage ov = read(new File(sd, String.format("i%03d_p%d.ov.png", idx, p.press)));
                BufferedImage t3 = fit(ov, TW, TH);
                caption(t3, "SlimSAM" + (chosen == chosen ? " IoU " + fmt(chosen) : "") + " pred " + fmt(p.iou[p.best]) + " area " + String.format("%.1f%%", p.area * 100));
                BufferedImage row = new BufferedImage(4 * TW + 15, TH + 3, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = row.createGraphics(); g.setColor(Color.BLACK); g.fillRect(0, 0, row.getWidth(), row.getHeight());
                g.drawImage(t0, 0, 0, null); g.drawImage(t1, TW + 5, 0, null); g.drawImage(t2, 2 * TW + 10, 0, null); g.drawImage(t3, 3 * TW + 15 - 5, 0, null); g.dispose();
                rowsAll.add(row);
                if (!firstDone && (p.tag.startsWith("sub") || p.tag.equals("center"))) { rowsFirst.add(row); firstDone = true; }
            }
            if (!firstDone && !list.isEmpty()) rowsFirst.add(rowsAll.get(rowsAll.size() - list.size()));
        }
        try (PrintWriter w = new PrintWriter(new File(out, "scores.tsv"))) { w.print(scores); }
        stack(rowsFirst, new File(out, "sheet.png"));
        int page = 0;
        for (int i = 0; i < rowsAll.size(); i += 12) stack(rowsAll.subList(i, Math.min(rowsAll.size(), i + 12)), new File(out, "sheet-all-" + (++page) + ".png"));
        System.out.println("rows " + rowsAll.size() + ", sheets: sheet.png (" + rowsFirst.size() + " rows) and " + page + " pages of every press; scores.tsv written");
    }

    static void stack(List<BufferedImage> rows, File f) throws Exception {
        if (rows.isEmpty()) return;
        int w = rows.get(0).getWidth(), h = 0;
        for (BufferedImage r : rows) h += r.getHeight();
        BufferedImage s = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = s.createGraphics(); int y = 0;
        for (BufferedImage r : rows) { g.drawImage(r, 0, y, null); y += r.getHeight(); }
        g.dispose();
        ImageIO.write(s, "png", f);
    }
}
