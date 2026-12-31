import com.markfoundry.sealedbucket.net.FakeS3Server;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The rebuild drill's bucket (docs/REBUILD_DRILL.md): the package's fake S3 server (`FakeS3Server`, the tests' own, which checks the
 * Signature Version 4 of every request) kept running on this computer, so an emulator reaches it at 10.0.2.2 and it is still there
 * after `pm clear`. Run by `tools/drill/drill.sh bucket`; it holds everything in memory and is gone when it ends.
 *
 * It is driven through files in its control folder: a command written to `cmd` is run and answered in `out` (`cmd` is then removed).
 *   mark         count requests from here on
 *   stats        the requests since the mark, by method and kind, the bytes written under o/, and what the bucket holds
 *   ls           every object, its size
 *   rm KEY       delete one object
 *   quit         end
 */
public final class DrillBucket {
    public static void main(String[] args) throws Exception {
        if (args.length != 5) {
            System.err.println("usage: DrillBucket <bucket> <region> <key id> <secret> <control folder>");
            System.exit(2);
        }
        Path control = Path.of(args[4]);
        Files.createDirectories(control);
        Path cmd = control.resolve("cmd");
        Path out = control.resolve("out");
        Files.deleteIfExists(cmd);
        try (FakeS3Server server = new FakeS3Server(args[0], args[1], args[2], args[3])) {
            Files.writeString(control.resolve("port"), Integer.toString(server.getPort()));
            System.out.println("DrillBucket: listening on 127.0.0.1:" + server.getPort());
            int mark = 0;
            while (true) {
                if (!Files.isRegularFile(cmd)) {
                    Thread.sleep(150);
                    continue;
                }
                String line = Files.readString(cmd).trim();
                Files.delete(cmd);
                StringBuilder answer = new StringBuilder();
                if (line.equals("mark")) {
                    mark = server.getRequests().size();
                    answer.append("marked at request ").append(mark).append('\n');
                } else if (line.equals("stats")) {
                    stats(server, mark, answer);
                } else if (line.equals("ls")) {
                    for (Map.Entry<String, FakeS3Server.Stored> e : new TreeMap<>(server.getObjects()).entrySet()) {
                        answer.append(e.getKey()).append(' ').append(e.getValue().getBytes().length).append('\n');
                    }
                } else if (line.startsWith("rm ")) {
                    answer.append(server.getObjects().remove(line.substring(3).trim()) != null ? "removed" : "no such object").append('\n');
                } else if (line.equals("quit")) {
                    Files.writeString(out, "bye\n");
                    return;
                } else {
                    answer.append("unknown command\n");
                }
                Path tmp = control.resolve("out.tmp");
                Files.writeString(tmp, answer.toString(), StandardCharsets.UTF_8);
                Files.move(tmp, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** `PUT o/`, `GET x/`, `GET list o/`, `POST create-upload`, `PUT part`, ...: one word for what a request was for. */
    private static String kind(FakeS3Server.Seen r) {
        String key = r.getKey();
        String method = r.getMethod();
        if (key.isEmpty()) {
            if (r.has("uploads")) return method + " list-uploads";
            String prefix = r.param("prefix");
            return method + " list " + (prefix == null ? "" : java.net.URLDecoder.decode(prefix, StandardCharsets.UTF_8));
        }
        String top = key.contains("/") ? key.substring(0, key.indexOf('/') + 1) : key;
        if (r.has("uploads")) return method + " create-upload " + top;
        if (r.has("partNumber")) return method + " part " + top;
        if (r.has("uploadId")) return method + (method.equals("POST") ? " complete-upload " : method.equals("DELETE") ? " abort-upload " : " list-parts ") + top;
        boolean ranged = r.getHeaders().containsKey("range");
        return method + " " + top + (ranged ? " (range)" : "");
    }

    private static void stats(FakeS3Server server, int mark, StringBuilder answer) {
        List<FakeS3Server.Seen> all = new ArrayList<>(server.getRequests());
        Map<String, Integer> counts = new TreeMap<>();
        long written = 0;
        int unsigned = 0;
        for (FakeS3Server.Seen r : all.subList(Math.min(mark, all.size()), all.size())) {
            counts.merge(kind(r), 1, Integer::sum);
            if (!r.getSignatureOk()) unsigned++;
            if (r.getMethod().equals("PUT") && r.getKey().startsWith("o/")) written += r.getBody().length;
        }
        answer.append("requests since the mark: ").append(all.size() - Math.min(mark, all.size())).append(", with a bad signature: ").append(unsigned).append('\n');
        for (Map.Entry<String, Integer> e : counts.entrySet()) answer.append("  ").append(e.getValue()).append("  ").append(e.getKey()).append('\n');
        answer.append("bytes sent to o/ since the mark: ").append(written).append('\n');
        Map<String, long[]> held = new TreeMap<>();
        for (Map.Entry<String, FakeS3Server.Stored> e : server.getObjects().entrySet()) {
            String key = e.getKey();
            String top = key.contains("/") ? key.substring(0, key.indexOf('/') + 1) : key;
            long[] n = held.computeIfAbsent(top, k -> new long[2]);
            n[0]++;
            n[1] += e.getValue().getBytes().length;
        }
        answer.append("the bucket holds:\n");
        for (Map.Entry<String, long[]> e : held.entrySet()) answer.append("  ").append(e.getKey()).append("  ").append(e.getValue()[0]).append(" objects, ").append(e.getValue()[1]).append(" bytes\n");
        answer.append("unfinished uploads: ").append(server.getUploads().size()).append(", most requests at once: ").append(server.getMostAtOnce().get()).append('\n');
    }
}
