package com.markfoundry.gallery

import com.markfoundry.gallerybuild.ManifestPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The release privacy policy that the Gradle check runs on the MERGED manifest and resources before assembleRelease,
 * bundleRelease and every unit test: it must pass the good files and fail each bad value, including the ones a substring
 * search lets through (single quotes and spaces around `=`, other letter case, a resource reference, a custom authority).
 */
class ManifestPolicyTest {
    private val id = "com.markfoundry.gallery"

    private fun manifest(
        app: String = """android:usesCleartextTraffic="false" android:networkSecurityConfig="@xml/network_security_config"""",
        permissions: List<String> = listOf("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"),
        extra: String = "",
    ) = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
        ${permissions.joinToString("\n") { """<uses-permission android:name="$it" />""" }}
        $extra
        <application $app />
    </manifest>"""

    private fun config(base: String = """cleartextTrafficPermitted="false"""", inside: String = """<trust-anchors><certificates src="system" /></trust-anchors>""", more: String = "") =
        """<network-security-config><base-config $base>$inside</base-config>$more</network-security-config>"""

    private fun bad(problems: List<String>, vararg words: String) {
        assertTrue("expected a problem about ${words.toList()}, got $problems", problems.isNotEmpty() && problems.any { p -> words.all { p.contains(it, ignoreCase = true) } })
    }

    @Test
    fun theGoodManifestPasses() {
        assertEquals(emptyList<String>(), ManifestPolicy.checkManifest(manifest(), id))
        assertEquals("network_security_config", ManifestPolicy.networkConfigName(manifest()))
    }

    @Test
    fun anExtraPermissionFails() {
        bad(ManifestPolicy.checkManifest(manifest(permissions = listOf("android.permission.INTERNET", "android.permission.CAMERA")), id), "CAMERA", "allow-list")
        bad(ManifestPolicy.checkManifest(manifest(permissions = listOf("android.permission.CHANGE_NETWORK_STATE")), id), "CHANGE_NETWORK_STATE")
        bad(ManifestPolicy.checkManifest(manifest(permissions = listOf("android.permission.RECEIVE_BOOT_COMPLETED")), id), "RECEIVE_BOOT_COMPLETED", "never")
    }

    @Test
    fun aCustomPermissionOtherThanTheReceiverOneFails() {
        bad(ManifestPolicy.checkManifest(manifest(extra = """<permission android:name="com.other.SECRET" />"""), id), "custom permission")
        assertEquals(emptyList<String>(), ManifestPolicy.checkManifest(manifest(extra = """<permission android:name="$id.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />"""), id))
    }

    @Test
    fun cleartextMustBeTheLiteralFalse() {
        for (value in listOf("true", "TRUE", "", "@bool/cleartext", " true ")) {
            bad(ManifestPolicy.checkManifest(manifest(app = """android:usesCleartextTraffic="$value" android:networkSecurityConfig="@xml/network_security_config""""), id), "usesCleartextTraffic")
        }
        bad(ManifestPolicy.checkManifest(manifest(app = """android:networkSecurityConfig="@xml/network_security_config""""), id), "usesCleartextTraffic")
        bad(ManifestPolicy.checkManifest(manifest(app = """android:usesCleartextTraffic='true' android:networkSecurityConfig="@xml/network_security_config""""), id), "usesCleartextTraffic")
    }

    @Test
    fun theManifestMustNameANetworkConfig() {
        bad(ManifestPolicy.checkManifest(manifest(app = """android:usesCleartextTraffic="false""""), id), "networkSecurityConfig")
        bad(ManifestPolicy.checkManifest(manifest(app = """android:usesCleartextTraffic="false" android:networkSecurityConfig="@raw/x""""), id), "networkSecurityConfig")
        assertNull(ManifestPolicy.networkConfigName(manifest(app = """android:usesCleartextTraffic="false"""")))
    }

    @Test
    fun anUnreadableManifestFails() {
        bad(ManifestPolicy.checkManifest("<manifest", id), "cannot be read")
    }

    @Test
    fun theGoodNetworkConfigPasses() {
        assertEquals(emptyList<String>(), ManifestPolicy.checkNetworkConfig(config()))
        // Comments are comments.
        assertEquals(emptyList<String>(), ManifestPolicy.checkNetworkConfig("<!-- cleartextTrafficPermitted=\"true\" src=\"user\" -->" + config()))
    }

    @Test
    fun cleartextAllowedAnywhereFails() {
        for (value in listOf("true", "TRUE", " true", "@bool/x")) {
            bad(ManifestPolicy.checkNetworkConfig(config(base = """cleartextTrafficPermitted="$value"""")), "cleartextTrafficPermitted")
        }
        bad(ManifestPolicy.checkNetworkConfig(config(base = """cleartextTrafficPermitted = 'true'""")), "cleartextTrafficPermitted")
        bad(ManifestPolicy.checkNetworkConfig(config(base = "")), "cleartextTrafficPermitted")
    }

    @Test
    fun theBaseConfigIsRequired() {
        bad(ManifestPolicy.checkNetworkConfig("<network-security-config></network-security-config>"), "base-config")
        bad(ManifestPolicy.checkNetworkConfig(config() .replace("</network-security-config>", "<base-config cleartextTrafficPermitted=\"false\"/></network-security-config>")), "exactly one base-config")
    }

    @Test
    fun anyCertificateSourceButTheSystemFails() {
        for (src in listOf("user", "@raw/my_ca", "USER", "")) {
            bad(ManifestPolicy.checkNetworkConfig(config(inside = """<trust-anchors><certificates src="$src" /></trust-anchors>""")), "certificates", "system")
        }
        bad(ManifestPolicy.checkNetworkConfig(config(inside = """<trust-anchors><certificates src="system" /><certificates src='user' /></trust-anchors>""")), "certificates")
    }

    @Test
    fun perDomainExceptionsAndDebugOverridesFail() {
        bad(ManifestPolicy.checkNetworkConfig(config(more = """<domain-config cleartextTrafficPermitted="false"><domain>x.org</domain></domain-config>""")), "per-domain")
        bad(ManifestPolicy.checkNetworkConfig(config(more = """<debug-overrides><trust-anchors><certificates src="user"/></trust-anchors></debug-overrides>""")), "debug-overrides")
        bad(ManifestPolicy.checkNetworkConfig(config(more = """<domain-config><pin-set /></domain-config>""")), "domain")
    }

    @Test
    fun anUnreadableConfigFails() {
        bad(ManifestPolicy.checkNetworkConfig("<network-security-config>"), "cannot be read")
        bad(ManifestPolicy.checkNetworkConfig("<!DOCTYPE x [<!ENTITY a 'b'>]><network-security-config/>"), "cannot be read")
        bad(ManifestPolicy.checkNetworkConfig("<other/>"), "network-security-config")
    }

    @Test
    fun theDebugConfigMayAllowCleartextForTheEmulatorHostOnly() {
        val host = setOf("10.0.2.2")
        val good = config(more = """<domain-config cleartextTrafficPermitted="true"><domain includeSubdomains="false">10.0.2.2</domain></domain-config>""")
        assertEquals(emptyList<String>(), ManifestPolicy.checkDebugNetworkConfig(good, host))
        bad(ManifestPolicy.checkDebugNetworkConfig(good.replace("10.0.2.2", "192.168.1.5"), host), "debug domain-config may name only")
        bad(ManifestPolicy.checkDebugNetworkConfig(good.replace("""includeSubdomains="false"""", """includeSubdomains="true""""), host), "includeSubdomains")
        bad(ManifestPolicy.checkDebugNetworkConfig(config(base = """cleartextTrafficPermitted="true""""), host), "base-config")
        // The release check never accepts that file.
        bad(ManifestPolicy.checkNetworkConfig(good), "per-domain")
    }
}
