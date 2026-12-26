import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Throwaway spike tool: prints the opsets, the op histogram and, for the integer conv/matmul ops, the element types of their
 * inputs (an initializer's own type, or what the producing QuantizeLinear/DynamicQuantizeLinear makes). Reads only the
 * .onnx protobuf (external weight files are not opened). java tools/spike/OnnxOps.java <file.onnx>...
 */
public class OnnxOps {
    static byte[] b; static int pos;
    static long varint() { long r = 0; int s = 0; while (true) { int c = b[pos++] & 0xFF; r |= (long) (c & 0x7F) << s; if ((c & 0x80) == 0) return r; s += 7; } }
    record Field(int no, int wire, long num, int off, int len) {}
    static List<Field> fields(int start, int end) {
        List<Field> out = new ArrayList<>(); pos = start;
        while (pos < end) {
            long key = varint(); int no = (int) (key >> 3), w = (int) (key & 7);
            if (w == 0) out.add(new Field(no, w, varint(), 0, 0));
            else if (w == 2) { int len = (int) varint(); out.add(new Field(no, w, 0, pos, len)); pos += len; }
            else if (w == 1) { out.add(new Field(no, w, 0, pos, 8)); pos += 8; }
            else if (w == 5) { out.add(new Field(no, w, 0, pos, 4)); pos += 4; }
            else throw new IllegalStateException("wire " + w);
        }
        return out;
    }
    static String str(Field f) { return new String(b, f.off, f.len); }
    static final String[] TYPES = {"undef", "float", "uint8", "int8", "uint16", "int16", "int32", "int64", "string", "bool", "float16", "double", "uint32", "uint64"};
    static String type(long t) { return t >= 0 && t < TYPES.length ? TYPES[(int) t] : "type" + t; }

    public static void main(String[] args) throws Exception {
        for (String file : args) {
            b = Files.readAllBytes(Path.of(file));
            System.out.println("== " + Path.of(file).getFileName());
            Map<String, Long> initType = new HashMap<>();
            Map<String, String[]> producer = new HashMap<>(); // output -> {op, name, input0...}
            List<String[]> nodes = new ArrayList<>(); // op, name, inputs joined
            Map<String, Integer> hist = new TreeMap<>();
            int gStart = -1, gLen = 0;
            for (Field f : fields(0, b.length)) {
                if (f.no == 8) { String dom = ""; long ver = 0; for (Field g : fields(f.off, f.off + f.len)) { if (g.no == 1) dom = str(g); if (g.no == 2) ver = g.num; } System.out.println("opset " + (dom.isEmpty() ? "ai.onnx" : dom) + " " + ver); }
                if (f.no == 2) System.out.println("producer " + str(f));
                if (f.no == 7) { gStart = f.off; gLen = f.len; }
            }
            for (Field f : fields(gStart, gStart + gLen)) {
                if (f.no == 5) { String name = ""; long dt = 0; for (Field g : fields(f.off, f.off + f.len)) { if (g.no == 8) name = str(g); if (g.no == 2) dt = g.num; } initType.put(name, dt); }
            }
            for (Field f : fields(gStart, gStart + gLen)) {
                if (f.no == 1) {
                    String op = "", name = ""; List<String> in = new ArrayList<>(), outs = new ArrayList<>();
                    for (Field g : fields(f.off, f.off + f.len)) { if (g.no == 4) op = str(g); if (g.no == 3) name = str(g); if (g.no == 1) in.add(str(g)); if (g.no == 2) outs.add(str(g)); }
                    hist.merge(op, 1, Integer::sum);
                    String[] rec = new String[2 + in.size()]; rec[0] = op; rec[1] = name; for (int i = 0; i < in.size(); i++) rec[2 + i] = in.get(i);
                    nodes.add(rec); for (String o : outs) producer.put(o, rec);
                }
            }
            System.out.println("ops " + hist);
            Set<String> shown = new HashSet<>();
            for (String[] n : nodes) {
                if (!(n[0].equals("ConvInteger") || n[0].equals("MatMulInteger") || n[0].equals("QLinearConv") || n[0].equals("QLinearMatMul")) || !shown.add(n[0])) continue;
                StringBuilder sb = new StringBuilder("first " + n[0] + " '" + n[1] + "':");
                for (int i = 2; i < n.length; i++) sb.append(" in").append(i - 2).append('=').append(describe(n[i], initType, producer));
                System.out.println(sb);
            }
        }
    }

    static String describe(String name, Map<String, Long> initType, Map<String, String[]> producer) {
        if (name.isEmpty()) return "(none)";
        if (initType.containsKey(name)) return "initializer:" + type(initType.get(name));
        String[] p = producer.get(name);
        if (p == null) return "graph-input";
        if (p[0].equals("DynamicQuantizeLinear")) return "DynamicQuantizeLinear->uint8";
        if (p[0].equals("QuantizeLinear")) { String zp = p.length > 4 ? p[4] : ""; return "QuantizeLinear->" + (initType.containsKey(zp) ? type(initType.get(zp)) : "uint8(default, no zero point)"); }
        return p[0];
    }
}
