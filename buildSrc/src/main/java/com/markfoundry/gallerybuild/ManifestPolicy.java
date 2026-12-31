package com.markfoundry.gallerybuild;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * What the shipped app may ask Android for and how it may use the network, as checks on XML read with a real parser (never
 * substring searches, which pass {@code cleartextTrafficPermitted = 'true'} and a custom certificate authority). Used by the
 * Gradle task that runs before assembleRelease, bundleRelease and every unit test task (on the MERGED manifest and the MERGED
 * resources), and by the unit tests, which feed it files that must fail. Plain Java 17, no dependencies, so it compiles in
 * buildSrc and in the unit test source set alike.
 */
public final class ManifestPolicy {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    /** Permissions the release manifest may hold (the app-specific receiver permission is added from the application id). */
    public static final Set<String> ALLOWED_PERMISSIONS = Set.of(
            "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED", "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.ACCESS_MEDIA_LOCATION", "android.permission.MANAGE_MEDIA",
            // A foreground service the user started: People and Smart search scans, and model downloads.
            "android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            // Android 15+: the scans and the converters run as mediaProcessing, so they do not spend dataSync's hours (ForegroundTypes).
            "android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING",
            "android.permission.POST_NOTIFICATIONS", "android.permission.WAKE_LOCK",
            // Android 14+: "Back up now" to a bucket as a user-initiated data transfer job (backup/BackupJobs.kt).
            "android.permission.RUN_USER_INITIATED_JOBS",
            // Model downloads only (owner decision 12-25): the connection, and whether the phone is on Wi-Fi.
            "android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE",
            // Vault fingerprint unlock.
            "android.permission.USE_BIOMETRIC",
            // Utilities > Audio, asked for only when it opens (formats).
            "android.permission.READ_MEDIA_AUDIO");

    /** Permissions that must never be in the release manifest, whoever adds them. */
    public static final Set<String> NEVER = Set.of("android.permission.RECEIVE_BOOT_COMPLETED");

    private ManifestPolicy() {}

    /** The problems of a (merged) manifest: permissions, cleartext, and a network security config that must be named. */
    public static List<String> checkManifest(String manifestXml, String applicationId) {
        List<String> problems = new ArrayList<>();
        Document doc;
        try {
            doc = parse(manifestXml);
        } catch (Exception e) {
            problems.add("the manifest cannot be read as XML: " + e.getMessage());
            return problems;
        }
        String receiverPermission = applicationId + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION";
        List<String> used = new ArrayList<>(names(doc, "uses-permission"));
        used.addAll(names(doc, "uses-permission-sdk-23"));
        for (String p : used) {
            if (NEVER.contains(p)) {
                problems.add(p + " must never be in the release manifest");
            } else if (!ALLOWED_PERMISSIONS.contains(p) && !p.equals(receiverPermission)) {
                problems.add(p + " is not on the allow-list (buildSrc ManifestPolicy)");
            }
        }
        for (String p : names(doc, "permission")) {
            if (!p.equals(receiverPermission)) problems.add("custom permission " + p + " is not on the allow-list");
        }
        NodeList apps = doc.getElementsByTagName("application");
        if (apps.getLength() != 1) {
            problems.add("the manifest must have exactly one application element");
            return problems;
        }
        Element app = (Element) apps.item(0);
        String cleartext = app.getAttributeNS(ANDROID, "usesCleartextTraffic").trim();
        if (!cleartext.equals("false")) problems.add("the application must set android:usesCleartextTraffic=\"false\" (it is \"" + cleartext + "\")");
        String config = app.getAttributeNS(ANDROID, "networkSecurityConfig").trim();
        if (!config.startsWith("@xml/") || config.length() == "@xml/".length()) problems.add("the application must name an android:networkSecurityConfig as @xml/<name>");
        return problems;
    }

    /** The xml resource name the manifest's application gives as its network security config, or null. */
    public static String networkConfigName(String manifestXml) {
        try {
            NodeList apps = parse(manifestXml).getElementsByTagName("application");
            if (apps.getLength() != 1) return null;
            String value = ((Element) apps.item(0)).getAttributeNS(ANDROID, "networkSecurityConfig").trim();
            return value.startsWith("@xml/") && value.length() > 5 ? value.substring(5) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The problems of a release network security config: a base-config that turns cleartext off, no other element than
     * trust anchors that name the system store, no per-domain exception, no debug override, and no attribute value that
     * allows cleartext or is not a literal (a resource reference cannot be checked here).
     */
    public static List<String> checkNetworkConfig(String xml) {
        return checkNetworkConfig(xml, Set.of());
    }

    /**
     * As [checkNetworkConfig], but for the debug build: {@code domain-config} entries are allowed for exactly the
     * [cleartextHosts] given (the emulator's host), each naming no subdomains, and nowhere else may cleartext be allowed.
     */
    public static List<String> checkDebugNetworkConfig(String xml, Set<String> cleartextHosts) {
        return checkNetworkConfig(xml, cleartextHosts);
    }

    private static List<String> checkNetworkConfig(String xml, Set<String> cleartextHosts) {
        List<String> problems = new ArrayList<>();
        Document doc;
        try {
            doc = parse(xml);
        } catch (Exception e) {
            problems.add("the network security config cannot be read as XML: " + e.getMessage());
            return problems;
        }
        Element root = doc.getDocumentElement();
        if (!root.getTagName().equals("network-security-config")) {
            problems.add("the network security config must start with network-security-config");
            return problems;
        }
        NodeList bases = doc.getElementsByTagName("base-config");
        if (bases.getLength() != 1) {
            problems.add("the network security config must have exactly one base-config");
        } else if (!isFalse(((Element) bases.item(0)).getAttribute("cleartextTrafficPermitted"))) {
            problems.add("the base-config must set cleartextTrafficPermitted=\"false\" (it is \"" + ((Element) bases.item(0)).getAttribute("cleartextTrafficPermitted") + "\")");
        }
        boolean debug = !cleartextHosts.isEmpty();
        walk(root, (Element e) -> {
            String tag = e.getTagName();
            switch (tag) {
                case "network-security-config", "base-config", "trust-anchors" -> { }
                case "certificates" -> {
                    String src = e.getAttribute("src");
                    if (!src.equals("system")) problems.add("certificates src must be \"system\" (it is \"" + src + "\"): no user, resource or custom authority");
                }
                case "domain-config" -> {
                    if (!debug) {
                        problems.add("no per-domain exception is allowed in the release network security config");
                    } else {
                        Set<String> domains = new LinkedHashSet<>();
                        NodeList list = e.getElementsByTagName("domain");
                        for (int i = 0; i < list.getLength(); i++) {
                            Element d = (Element) list.item(i);
                            domains.add(d.getTextContent().trim());
                            if (!d.getAttribute("includeSubdomains").equals("false")) problems.add("a debug domain must set includeSubdomains=\"false\"");
                        }
                        if (!cleartextHosts.containsAll(domains) || domains.isEmpty()) problems.add("debug domain-config may name only " + cleartextHosts + ", not " + domains);
                    }
                }
                case "domain" -> { }
                default -> problems.add("<" + tag + "> is not allowed in the network security config");
            }
            NamedNodeMap attrs = e.getAttributes();
            for (int i = 0; i < attrs.getLength(); i++) {
                Node a = attrs.item(i);
                if (a.getNodeName().equals("cleartextTrafficPermitted")) {
                    String value = a.getNodeValue().trim();
                    boolean allowedHere = tag.equals("domain-config") && debug && value.equalsIgnoreCase("true");
                    if (!isFalse(value) && !allowedHere) problems.add("cleartextTrafficPermitted on <" + tag + "> must be \"false\" (it is \"" + value + "\")");
                }
            }
        });
        return problems;
    }

    private static boolean isFalse(String value) {
        return value.trim().equals("false");
    }

    private interface Visitor {
        void visit(Element e);
    }

    private static void walk(Element e, Visitor v) {
        v.visit(e);
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element child) walk(child, v);
        }
    }

    private static List<String> names(Document doc, String tag) {
        List<String> out = new ArrayList<>();
        NodeList nodes = doc.getElementsByTagName(tag);
        for (int i = 0; i < nodes.getLength(); i++) out.add(((Element) nodes.item(i)).getAttributeNS(ANDROID, "name"));
        return out;
    }

    private static Document parse(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }
}
