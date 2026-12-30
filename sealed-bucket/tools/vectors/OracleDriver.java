// Drives the app's own compiled Kotlin (its debug classes) for tools/vectors/check.sh: one JSON request a line on stdin, one JSON answer a
// line on stdout (the protocol is in matrix.mjs). Keys arrive on stdin, made at runtime by the caller; nothing here is a key. The format's
// internal functions are found by name, so a module's name suffix (`sealMeta$gallery_app_debug`, or another module's) does not matter.

import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudEntry;
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudFormat;
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudSeal;
import com.markfoundry.sealedbucket.oracle.backup.cloud.SealingOutputStream;
import com.markfoundry.sealedbucket.oracle.net.BucketCredentials;
import com.markfoundry.sealedbucket.oracle.net.SigV4;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import kotlin.Pair;
import org.json.JSONArray;
import org.json.JSONObject;

public class OracleDriver {
    public static void main(String[] args) throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            JSONObject out;
            try {
                out = run(new JSONObject(line)).put("ok", true);
            } catch (InvocationTargetException e) {
                out = new JSONObject().put("ok", false).put("error", e.getCause().getClass().getSimpleName());
            } catch (Exception e) {
                out = new JSONObject().put("ok", false).put("error", e.getClass().getSimpleName());
            }
            System.out.println(out);
        }
    }

    /** An internal function of [owner] with [arity] parameters, by its name with or without the module suffix. */
    static Object call(Object owner, String name, Object... args) throws Exception {
        for (Method m : owner.getClass().getDeclaredMethods()) {
            String n = m.getName();
            if ((n.equals(name) || n.startsWith(name + "$")) && !n.endsWith("$default") && m.getParameterCount() == args.length) {
                m.setAccessible(true);
                return m.invoke(owner, args);
            }
        }
        throw new NoSuchMethodException(name);
    }

    static byte[] b64(String s) {
        return Base64.getUrlDecoder().decode(s);
    }

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static String sha(byte[] b) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    static JSONObject run(JSONObject r) throws Exception {
        switch (r.getString("op")) {
            case "seal": return seal(r);
            case "open": return open(r);
            case "sign": return sign(r.getJSONObject("case"));
            default: throw new IllegalArgumentException("op");
        }
    }

    static JSONObject seal(JSONObject r) throws Exception {
        int kind = r.getInt("kind");
        byte[] ikm = b64(r.getString("ikm")), id = hex(r.getString("id"));
        byte[] plain = Files.readAllBytes(Paths.get(r.getString("in")));
        byte[] sealed;
        if (kind == CloudFormat.KIND_ORIGINAL) {
            CloudFormat.Fresh fresh = CloudFormat.INSTANCE.fresh(ikm, kind, id);
            byte[] block = (byte[]) call(CloudFormat.INSTANCE, "sealMeta", ikm, id, fresh.getHeader(), r.getString("meta").getBytes(StandardCharsets.UTF_8));
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            SealingOutputStream s = new SealingOutputStream(bo, fresh.getKey(), fresh.getHeader(), id, block, CloudFormat.INSTANCE.chunkSize(kind), (long) plain.length);
            s.write(plain, 0, plain.length);
            s.finishStream();
            sealed = bo.toByteArray();
        } else {
            sealed = CloudSeal.INSTANCE.seal(ikm, kind, id, plain);
        }
        Files.write(Paths.get(r.getString("out")), sealed);
        return new JSONObject().put("length", sealed.length);
    }

    static JSONObject open(JSONObject r) throws Exception {
        int kind = r.getInt("kind");
        byte[] ikm = b64(r.getString("ikm")), id = hex(r.getString("id"));
        byte[] bytes = Files.readAllBytes(Paths.get(r.getString("in")));
        JSONObject out = new JSONObject();
        if (kind == CloudFormat.KIND_ORIGINAL) {
            // The block read through the app's own entry reader (StrictJson first, then org.json), and its size held to the object's.
            byte[] json = (byte[]) call(CloudFormat.INSTANCE, "openMeta", ikm, id, Arrays.copyOf(bytes, CloudFormat.INSTANCE.dataStart(kind)));
            CloudEntry e = CloudEntry.Companion.fromJson(new String(json, StandardCharsets.UTF_8));
            if (e == null || !e.getId().equals(r.getString("id"))) throw new IllegalStateException("block");
            out.put("metaSize", e.getSize());
        }
        byte[] plain = CloudSeal.INSTANCE.open(ikm, kind, id, bytes);
        if (kind == CloudFormat.KIND_INDEX) {
            CloudEntry.Companion.Segment s = CloudEntry.Companion.parseSegment(plain);
            out.put("segment", s == null ? JSONObject.NULL : new JSONObject().put("seq", s.getSeq()).put("entries", s.getEntries().size()).put("damaged", s.getMalformed()));
        }
        return out.put("size", plain.length).put("sha256", sha(plain));
    }

    static List<Pair<String, String>> pairs(JSONObject c, String k) {
        List<Pair<String, String>> out = new ArrayList<>();
        JSONArray a = c.optJSONArray(k);
        if (a != null) for (int i = 0; i < a.length(); i++) out.add(new Pair<>(a.getJSONArray(i).getString(0), a.getJSONArray(i).getString(1)));
        return out;
    }

    static JSONObject sign(JSONObject c) throws Exception {
        BucketCredentials who = new BucketCredentials(c.getString("keyId"), c.getString("secret"));
        if (c.has("expires")) {
            SigV4.Presigned p = (SigV4.Presigned) call(SigV4.INSTANCE, "presignPath", who, c.getString("region"), c.getString("host"), c.getString("path"), c.getString("date"), c.getLong("expires"), "GET");
            return new JSONObject().put("signature", p.getSignature()).put("url", p.getUrl());
        }
        Map<String, String> headers = new LinkedHashMap<>();
        for (Pair<String, String> p : pairs(c, "headers")) headers.put(p.getFirst(), p.getSecond());
        SigV4.Signed s = SigV4.INSTANCE.sign(who, c.getString("region"), c.getString("method"), c.getString("path"), pairs(c, "query"), headers, c.getString("payload"), c.getString("date"), "s3");
        return new JSONObject().put("signature", s.getSignature());
    }
}
