@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.log.AppLog
import com.markfoundry.gallery.vault.FakeDeviceKey
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.ShareDoors
import com.markfoundry.sealedbucket.backup.cloud.ShareLinks
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceFailed
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceRegistrar
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ShareId
import com.markfoundry.sealedbucket.backup.cloud.share.ShareList
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRecord
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSite
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSiteStore
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.FakeShareService
import com.markfoundry.sealedbucket.net.JdkTransport
import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.net.NetError
import com.markfoundry.sealedbucket.net.ShareConsent
import com.markfoundry.sealedbucket.net.ShareGateway
import com.markfoundry.sealedbucket.net.SharePolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The phone's share stores (sealed-bucket/spec/WEB_SHARING.md section 7) as the app runs them, through the package's links over the app's repository: the list
 * opens from what is on the phone alone (the bucket's switch off too, so the owner can still copy and cancel), its live count for Stop using, the
 * registrar's consent and token, read from the sealed site again for every request, and the app's own doors to the service.
 */
class ShareStoresTest {
    @get:Rule val tmp = TemporaryFolder()
    private val now = 1_767_004_200_000L
    private val on = CloudConfig(host = "s3.example.com", region = "r1", bucket = "photos", prefix = "phone", consentHost = "s3.example.com", consentBucket = "photos")
    private val off = on.copy(consentHost = "", consentBucket = "")
    private val target = BackupTargetIds.cloud(on.host, on.bucket, on.prefix)
    private val master = ByteArray(32) { (it + 3).toByte() }
    private val keep by lazy { tmp.newFolder() }
    private val file by lazy { File(keep, ShareList.FILE) }
    private val phoneKey = FakeDeviceKey()
    private var seed = 1

    /** The secrets the phone keeps: written where the app's repository reads them by [kept]. */
    private class Secrets(val m: ByteArray, val t: String)

    private fun secrets(m: ByteArray = master, t: String = target) = Secrets(m, t)

    private fun kept(s: Secrets?) {
        val at = File(keep, CloudStores.SECRETS_FILE)
        at.delete()
        if (s != null) CloudSecrets(at, phoneKey).save("id", "k", CoreKit.newCode(), s.m.copyOf(), s.t)
    }

    /** The app's links of [config] over the test's folders. */
    private fun links(config: CloudConfig, s: Secrets?): ShareLinks {
        kept(s)
        return CloudSession.repository({ config }, keep, tmp.newFolder(), phoneKey).links()
    }

    private fun listable(config: CloudConfig, s: Secrets?) = links(config, s).list { true } == true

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
            assertTrue(listable(config, secrets()))
            assertEquals(1, links(config, secrets()).list { list -> list.all().size })
        }
        assertFalse("no destination", listable(CloudConfig(), secrets()))
        assertFalse("no key", listable(off, null))
        assertFalse("another destination's key", listable(off, secrets(t = "cloud:other/x/")))
        assertFalse("a key of zeros", listable(off, secrets(m = ByteArray(32))))
        assertNull(links(off, secrets(t = "cloud:other/x/")).list { 1 })
        // The secrets are wiped, used or not (what the repository loaded, read through the package's fixture).
        kept(secrets())
        val loads = ArrayList<Pair<ByteArray, CloudCode>>()
        val consent = BucketConsent { host, bucket -> off.consents(host, bucket) }
        CoreKit.watchedRepository(Host(keep, tmp.newFolder(), phoneKey, { _, _ -> null }, consent, AppLog), { CloudSession.destinationOf(off) }, loads)
            .links(doors).list { Unit }
        assertTrue(loads.single().first.all { it == 0.toByte() })
        assertTrue("and the code", CoreKit.codeBytes(loads.single().second).all { it == 0.toByte() })
    }

    @Test
    fun stopUsingCountsTheLiveLinksWithTheSwitchOffZeroWithoutAListAndUnknownWhenItCannotBeRead() {
        assertEquals("no list", 0, links(off, secrets()).liveCount(now))
        add(0)
        add(now + 60_000)
        add(now - 1)
        add(0, cancelled = true)
        assertEquals(2, links(off, secrets()).liveCount(now))
        assertEquals(2, links(on, secrets()).liveCount(now))
        assertNull("its key is not here", links(off, null).liveCount(now))
        file.writeBytes(ByteArray(64) { 9 })
        assertNull("damaged", links(off, secrets()).liveCount(now))
    }

    @Test
    fun theShareServiceSeesTheSameUserAgentAsBeforeTheGatewayLeftTheApp() {
        assertEquals("${com.markfoundry.gallery.AppInfo.NAME}-share-links", ShareStores.USER_AGENT)
    }

    private class Built(val consent: ShareConsent, val token: () -> String?)

    @Test
    fun theRegistrarReadsTheConsentAndTheTokenFromTheSealedSiteForEveryRequest() {
        val store = ShareSiteStore(File(keep, ShareSiteStore.FILE), phoneKey)
        val owner = FakeShareService.claim(4)
        var built: Built? = null
        // A host with no network of the engine's: the registrar is Kotlin's, over these doors. The engine's is the test below.
        val consent = BucketConsent { host, bucket -> on.consents(host, bucket) }
        fun registrar(policy: (String) -> SharePolicy? = { LoopbackNet.sharePolicy("127.0.0.1", 9) }) =
            CoreKit.watchedRepository(Host(keep, tmp.newFolder(), phoneKey, { _, _ -> null }, consent, AppLog), { CloudSession.destinationOf(on) }, ArrayList()).links { h, c, t ->
                policy(h)?.let { p ->
                    built = Built(c, t)
                    ShareGateway(p, LoopbackNet.transport(), c, t, FakeShareService.AGENT)
                }
            }.service()
        assertNull("no site", registrar())
        store.save(ShareSite("https://viewer.example", null, "viewer.example", target))
        assertNull("no token", registrar())
        val site = ShareSite("https://viewer.example", owner, "viewer.example", target)
        store.save(site)
        assertNull("an address the app may not use", registrar { null })
        val asked = mutableListOf<String>()
        assertNotNull(registrar { h -> asked += h; LoopbackNet.sharePolicy("127.0.0.1", 9) })
        assertEquals("the policy is the saved host's", listOf("viewer.example"), asked)
        val b = checkNotNull(built)
        assertTrue(b.consent.allows("viewer.example"))
        assertFalse(b.consent.allows("other.example"))
        assertEquals(owner, b.token())
        // Withdrawn, a new token, another host: the same registrar's next request sees each at once.
        store.save(site.withConsent(false))
        assertFalse(b.consent.allows("viewer.example"))
        store.save(site.withToken(FakeShareService.claim(8)))
        assertTrue(b.consent.allows("viewer.example"))
        assertEquals(FakeShareService.claim(8), b.token())
        store.save(site.withViewer("https://other.example"))
        assertFalse(b.consent.allows("viewer.example"))
        assertFalse(b.consent.allows("other.example"))
        store.clear()
        assertFalse(b.consent.allows("viewer.example"))
        assertNull(b.token())
    }

    @Test
    fun theEnginesRegistrarReadsTheConsentAndTheTokenFromTheSealedSiteForEveryRequestAsTheApp() {
        val store = ShareSiteStore(File(keep, ShareSiteStore.FILE), phoneKey)
        val owner = FakeShareService.claim(4)
        // The fake takes only the app's own `User-Agent`, which the engine's fixed one must equal.
        FakeShareService(owner, ShareStores.USER_AGENT).use { service ->
            var reachable = true
            fun registrar() = CloudSession.repository({ on }, keep, tmp.newFolder(), phoneKey, transports = {
                check(reachable) { "no connection" }
                LoopbackNet.named("viewer.example", service.port)
            }).links().service()
            fun why(r: ServiceRegistrar) = assertThrows(ServiceFailed::class.java) { r.ping() }.why
            assertNull("no site", registrar())
            store.save(ShareSite("https://viewer.example", null, "viewer.example", target))
            assertNull("no token", registrar())
            val site = ShareSite("https://viewer.example", owner, "viewer.example", target)
            store.save(site)
            reachable = false
            assertNull("no connection to be had", registrar())
            reachable = true
            val r = checkNotNull(registrar())
            r.ping()
            store.save(site.withConsent(false))
            assertEquals(ServiceWhy.NOT_ALLOWED, why(r))
            store.save(site.withToken(FakeShareService.claim(8)))
            assertEquals("the new token is the one sent", ServiceWhy.TOKEN_REFUSED, why(r))
            assertEquals(FakeShareService.claim(8), service.requests.last().headers["x-gallery-owner"])
            store.save(site.withViewer("https://other.example"))
            assertEquals(ServiceWhy.NOT_ALLOWED, why(r))
            store.clear()
            assertEquals(ServiceWhy.NOT_ALLOWED, why(r))
            assertEquals("the ping and the refused token only", 2, service.requests.size)
            assertEquals(emptyList<String>(), service.problems)
        }
    }

    /**
     * The doors the app gave the Kotlin share service until the engine made every request (R31). The app builds none now (`NetworkOnlyInNetTest`); the
     * gateway behind them is still the oracle's, so its rules stay checked here.
     */
    private val doors = ShareDoors { host, consent, token -> SharePolicy.forSite(host)?.let { ShareGateway(it, JdkTransport(), consent, token, ShareStores.USER_AGENT) } }

    @Test
    fun theAppsDoorsAreANewGatewayForEachOperationOnlyForASiteHostAndAskTheConsentTheyAreGiven() {
        val owner = FakeShareService.claim(4)
        val one = checkNotNull(doors.open("viewer.example", { true }, { owner }))
        assertEquals("viewer.example", one.host)
        assertNotSame(one, doors.open("viewer.example", { true }, { owner }))
        for (refused in listOf("127.0.0.1", "viewer", "", "Viewer.Example")) assertNull(refused, doors.open(refused, { true }, { owner }))
        // The consent given is the one asked. With no token as well, a door that ignored it would stop at the token, still before any
        // socket: this case never reaches the network, even when it fails. That the token given is the one sent is NetworkOnlyInNetTest's count.
        assertThrows(NetError.ConsentRequired::class.java) { doors.open("viewer.example", { false }, { null })!!.send("GET", "/api/owner/ping") }
    }
}
