package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.backup.BackupTargetIds
import com.markfoundry.gallery.backup.cloud.share.ShareId
import com.markfoundry.gallery.backup.cloud.share.ShareList
import com.markfoundry.gallery.backup.cloud.share.ShareRecord
import com.markfoundry.gallery.backup.cloud.share.ShareSite
import com.markfoundry.gallery.backup.cloud.share.ShareSiteStore
import com.markfoundry.gallery.backup.cloud.share.ShareTier
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.net.FakeShareService
import com.markfoundry.gallery.net.JdkTransport
import com.markfoundry.gallery.net.ShareConsent
import com.markfoundry.gallery.net.ShareGateway
import com.markfoundry.gallery.net.ShareGatewayTest
import com.markfoundry.gallery.net.SharePolicy
import com.markfoundry.gallery.vault.FakeDeviceKey
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The phone's share stores (docs/WEB_SHARING.md section 7) as the app runs them: the list opens from what is on the phone alone (the bucket's switch
 * off too, so the owner can still copy and cancel), its live count for Stop using, and the registrar's consent and token, read from the sealed site
 * again for every request.
 */
class ShareStoresTest {
    @get:Rule val tmp = TemporaryFolder()
    private val now = 1_767_004_200_000L
    private val on = CloudConfig(host = "s3.example.com", region = "r1", bucket = "photos", prefix = "phone", consentHost = "s3.example.com", consentBucket = "photos")
    private val off = on.copy(consentHost = "", consentBucket = "")
    private val target = BackupTargetIds.cloud(on.host, on.bucket, on.prefix)
    private val master = ByteArray(32) { (it + 3).toByte() }
    private val file by lazy { File(tmp.root, ShareList.FILE) }
    private var seed = 1

    private fun secrets(m: ByteArray = master, t: String = target) = CloudSecrets.Saved("id", "secret", CloudCode.generate(), m.copyOf(), t)

    private fun add(end: Long, cancelled: Boolean = false) {
        val keys = CloudKeys(master.copyOf())
        val id = ShareId.random { ByteArray(it) { (seed++).toByte() } }
        val list = ShareList(file, keys, keys.stamp(target))
        list.add(ShareRecord(id, ByteArray(32) { 2 }, ShareTier.SERVICE, now - 1_000, end, 1, 0, "https://viewer.example/#2.x.${id.hex}", "viewer.example"))
        if (cancelled) list.markCancelled(id)
        keys.wipe()
    }

    @Test
    fun theListOpensWithTheBucketSwitchOffAndOnlyWithThisDestinationsOwnUsableKey() {
        add(0)
        assertFalse(off.allowed)
        for (config in listOf(on, off)) {
            assertTrue(ShareStores.listable(config, secrets()))
            assertEquals(1, ShareStores.withList(config, secrets(), file) { list, id -> list.all().size.also { assertEquals(target, id) } })
        }
        assertFalse("no destination", ShareStores.listable(CloudConfig(), secrets()))
        assertFalse("no key", ShareStores.listable(off, null))
        assertFalse("another destination's key", ShareStores.listable(off, secrets(t = "cloud:other/x/")))
        assertFalse("a key of zeros", ShareStores.listable(off, secrets(m = ByteArray(32))))
        assertNull(ShareStores.withList(off, secrets(t = "cloud:other/x/"), file) { _, _ -> 1 })
        // The secrets are wiped, used or not.
        val s = secrets()
        ShareStores.withList(off, s, file) { _, _ -> Unit }
        assertTrue(s.master.all { it == 0.toByte() })
    }

    @Test
    fun stopUsingCountsTheLiveLinksWithTheSwitchOffZeroWithoutAListAndUnknownWhenItCannotBeRead() {
        assertEquals("no list", 0, ShareStores.liveLinks(off, secrets(), file, now))
        add(0)
        add(now + 60_000)
        add(now - 1)
        add(0, cancelled = true)
        assertEquals(2, ShareStores.liveLinks(off, secrets(), file, now))
        assertEquals(2, ShareStores.liveLinks(on, secrets(), file, now))
        assertNull("its key is not here", ShareStores.liveLinks(off, null, file, now))
        file.writeBytes(ByteArray(64) { 9 })
        assertNull("damaged", ShareStores.liveLinks(off, secrets(), file, now))
    }

    @Test
    fun theShareServiceSeesTheSameUserAgentAsBeforeTheGatewayLeftTheApp() {
        assertEquals("${com.markfoundry.gallery.AppInfo.NAME}-share-links", ShareStores.USER_AGENT)
    }

    private class Built(val consent: ShareConsent, val token: () -> String?)

    @Test
    fun theRegistrarReadsTheConsentAndTheTokenFromTheSealedSiteForEveryRequest() {
        val store = ShareSiteStore(File(tmp.root, ShareSiteStore.FILE), FakeDeviceKey())
        val owner = ShareGatewayTest.token(4)
        var built: Built? = null
        fun registrar(policy: (String) -> SharePolicy? = { SharePolicy.forLocalService("127.0.0.1", 9) }) =
            ShareStores.registrarOf(store, target, policy) { p, c, t ->
                built = Built(c, t)
                ShareGateway(p, JdkTransport(allowCleartext = true), c, t, FakeShareService.AGENT)
            }
        assertNull("no site", registrar())
        store.save(ShareSite("https://viewer.example", null, "viewer.example", target))
        assertNull("no token", registrar())
        val site = ShareSite("https://viewer.example", owner, "viewer.example", target)
        store.save(site)
        assertNull("an address the app may not use", registrar { null })
        val asked = mutableListOf<String>()
        assertNotNull(registrar { h -> asked += h; SharePolicy.forLocalService("127.0.0.1", 9) })
        assertEquals("the policy is the saved host's", listOf("viewer.example"), asked)
        val b = checkNotNull(built)
        assertTrue(b.consent.allows("viewer.example"))
        assertFalse(b.consent.allows("other.example"))
        assertEquals(owner, b.token())
        // Withdrawn, a new token, another host: the same registrar's next request sees each at once.
        store.save(site.withConsent(false))
        assertFalse(b.consent.allows("viewer.example"))
        store.save(site.withToken(ShareGatewayTest.token(8)))
        assertTrue(b.consent.allows("viewer.example"))
        assertEquals(ShareGatewayTest.token(8), b.token())
        store.save(site.withViewer("https://other.example"))
        assertFalse(b.consent.allows("viewer.example"))
        assertFalse(b.consent.allows("other.example"))
        store.clear()
        assertFalse(b.consent.allows("viewer.example"))
        assertNull(b.token())
    }
}
