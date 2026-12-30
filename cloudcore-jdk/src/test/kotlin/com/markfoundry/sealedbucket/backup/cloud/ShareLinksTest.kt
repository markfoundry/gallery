package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.share.ServiceFailed
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ShareId
import com.markfoundry.sealedbucket.backup.cloud.share.ShareList
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRecord
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSite
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import com.markfoundry.sealedbucket.net.FakeShareService
import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.net.ShareDoor
import com.markfoundry.sealedbucket.net.ShareGateway
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The links a device made and its share site (docs/WEB_SHARING.md section 7), as a host gets them from its repository: the list opens only with
 * this destination's own usable key and whatever the bucket's consent, its keys go after every call, a throw too; Stop using's count; one door of
 * its own for each operation on the fake share service, the site's consent and token read again for every request; and what goes with forget.
 */
class ShareLinksTest {
    @get:Rule val tmp = TemporaryFolder()

    private val now = 1_767_004_200_000L
    private val place = Destination("s3.example.com", "photos", "phone/", "r1")
    private val master = ByteArray(32) { (it + 3).toByte() }
    private val keep by lazy { tmp.newFolder() }
    private val wrap = FakeDeviceWrap()
    private val log = RecordingLog()
    private val loads = ArrayList<Pair<ByteArray, CloudCode>>()
    @Volatile private var bucketAllowed = true
    private val owner = FakeShareService.claim(4)
    private val service = FakeShareService(owner)
    private val viewer = "https://viewer.example"
    private val site by lazy { ShareSite(viewer, owner, "viewer.example", place.targetId) }
    private var seed = 1

    /** The host each door was asked for, in order, and the door it gave (null: none). */
    private val opened = CopyOnWriteArrayList<Pair<String, ShareDoor?>>()

    @After
    fun stop() = service.close()

    /** As the app's: a new gateway for each operation (here to the fake service on this machine), asking the consent it is given for the site's host. */
    private fun doors(reachable: Boolean = true) = ShareDoors { h, consent, claim ->
        val door = if (reachable) ShareGateway(LoopbackNet.sharePolicy("127.0.0.1", service.port), LoopbackNet.transport(), { consent.allows(h) }, claim, FakeShareService.AGENT) else null
        door.also { opened += h to it }
    }

    private fun links(destination: () -> Destination? = { place }, doors: ShareDoors = doors()): ShareLinks =
        CoreKit.watchedRepository(Host(keep, tmp.newFolder(), wrap, { _, _ -> null }, { _, _ -> bucketAllowed }, log), destination, loads).links(doors)

    private fun save(targetId: String = place.targetId, m: ByteArray = master) =
        CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save("id", "k", CloudCode.generate(), m.copyOf(), targetId)

    private fun record(end: Long = 0): ShareRecord {
        val id = ShareId.random { ByteArray(it) { (seed++).toByte() } }
        return ShareRecord(id, ByteArray(32) { 2 }, ShareTier.SERVICE, now - 1_000, end, 1, 0, "$viewer/#2.x.${id.hex}", "viewer.example")
    }

    private fun assertWiped(what: String) {
        assertTrue("$what: something was loaded", loads.isNotEmpty())
        for ((m, code) in loads) {
            assertTrue("$what: the master key", m.all { it == 0.toByte() })
            assertTrue("$what: the code", CoreKit.codeBytes(code).all { it == 0.toByte() })
        }
    }

    private fun why(block: () -> Unit): ServiceWhy = try {
        block()
        fail("the call was taken")
        error("unreachable")
    } catch (e: ServiceFailed) {
        e.why
    }

    @Test
    fun theListOpensOnlyWithThisDestinationsOwnUsableKeyWhateverTheBucketsConsentAndNothingItLoadedOutlivesIt() {
        save()
        links().list { it.add(record()) }
        for (allowed in listOf(true, false)) {
            bucketAllowed = allowed
            loads.clear()
            assertEquals("the bucket's switch on: $allowed", 1, links().list { it.all().size })
            assertWiped("opened, the switch on: $allowed")
        }
        loads.clear()
        assertNull("no destination", links({ null }).list { 1 })
        assertTrue("nothing is loaded without a destination", loads.isEmpty())
        File(keep, "cloud-secrets.bin").delete()
        assertNull("no key", links().list { 1 })
        save(targetId = "cloud:other.example/x/")
        assertNull("another destination's key", links().list { 1 })
        save(m = ByteArray(32))
        assertNull("a key of zeros", links().list { 1 })
        assertEquals(2, loads.size)
        assertWiped("refused")
    }

    @Test
    fun theListsKeysGoAfterTheBlockAndAfterAThrowFromItToo() {
        save()
        val kept = checkNotNull(links().list { it })
        assertWiped("after the block")
        assertThrows("a list kept past its call has no keys", IllegalStateException::class.java) { kept.add(record()) }
        loads.clear()
        var inside: ShareList? = null
        val thrown = assertThrows(IOException::class.java) {
            links().list {
                inside = it
                it.add(record())
                throw IOException("the block failed")
            }
        }
        assertEquals("the block's own throw comes out", "the block failed", thrown.message)
        assertWiped("after a throw")
        assertThrows("the list of a call that threw has no keys either", IllegalStateException::class.java) { checkNotNull(inside).add(record()) }
        assertEquals("what the block saved before it threw stays", 1, links().list { it.all().size })
    }

    @Test
    fun stopUsingCountsTheLinksThatStillWorkZeroWithoutAListAndUnknownWhenItCannotBeRead() {
        assertEquals("no list, no destination", 0, links({ null }).liveCount(now))
        assertEquals("no list, no key", 0, links().liveCount(now))
        assertTrue("nothing is loaded to count no list", loads.isEmpty())
        save()
        links().list { list ->
            list.add(record())
            list.add(record(end = now + 60_000))
            list.add(record(end = now - 1))
            val gone = record()
            list.add(gone)
            list.markCancelled(gone.id)
        }
        bucketAllowed = false
        assertEquals("the switch off too", 2, links().liveCount(now))
        File(keep, "cloud-secrets.bin").delete()
        assertNull("its key is not here", links().liveCount(now))
        save()
        File(keep, "cloud-shares.json").writeBytes(ByteArray(64) { 9 })
        assertNull("damaged", links().liveCount(now))
        assertWiped("counted")
    }

    @Test
    fun eachOperationGetsADoorOfItsOwnAndAnAddressTheHostMayNotUseGetsNone() {
        assertNull("no destination", links({ null }).service())
        assertNull("no site", links().service())
        links().saveSite(site.withToken(null))
        assertNull("no token", links().service())
        assertTrue("no door is asked for without a token", opened.isEmpty())
        links().saveSite(site)
        assertNull("an address the host may not use", links(doors = doors(reachable = false)).service())
        assertEquals("the door is asked for the saved site's host", listOf("viewer.example"), opened.map { it.first })
        opened.clear()
        val one = checkNotNull(links().service())
        val same = links()
        val two = checkNotNull(same.service())
        val three = checkNotNull(same.service())
        assertEquals("one door for each operation", 3, opened.size)
        assertNotSame(opened[0].second, opened[1].second)
        assertNotSame(opened[1].second, opened[2].second)
        one.stop()
        assertEquals(ServiceWhy.STOPPED, why { one.ping() })
        two.ping()
        three.ping()
        assertEquals("a stop ends only its own operation", 2, service.requests.size)
        assertTrue(service.problems.isEmpty())
    }

    @Test
    fun aRegistrarReadsTheSavedSitesConsentAndTokenForEveryRequestAndWritesToTheHostsLog() {
        val links = links()
        links.saveSite(site)
        val r = checkNotNull(links.service())
        r.ping()
        assertTrue(log.lines.toString(), "ping: 200" in log.lines)
        // The same registrar's next request sees each change at once: nothing is sent without the consent, a token or the host it was for.
        links.saveSite(site.withConsent(false))
        assertEquals(ServiceWhy.NOT_ALLOWED, why { r.ping() })
        links.saveSite(site.withToken(null))
        assertEquals(ServiceWhy.NO_TOKEN, why { r.ping() })
        links.saveSite(site.withViewer("https://other.example"))
        assertEquals(ServiceWhy.NOT_ALLOWED, why { r.ping() })
        assertEquals("nothing reached the service", 1, service.requests.size)
        links.saveSite(site.withToken(FakeShareService.claim(8)))
        assertEquals("the new token is the one sent", ServiceWhy.TOKEN_REFUSED, why { r.ping() })
        assertEquals(FakeShareService.claim(8), service.requests.last().headers["x-gallery-owner"])
        links.saveSite(site)
        r.ping()
        links.forget()
        assertEquals("no site, no consent", ServiceWhy.NOT_ALLOWED, why { r.ping() })
        assertEquals(3, service.requests.size)
    }

    @Test
    fun theSiteIsTheDestinationsOwn() {
        assertNull("none saved", links().site())
        links().saveSite(site)
        val read = checkNotNull(links().site())
        assertEquals(viewer, read.viewer)
        assertEquals(owner, read.tokenText())
        assertTrue(read.serviceReady)
        read.wipe()
        assertNull("no destination", links({ null }).site())
        assertNull("another destination's", links({ place.copy(bucket = "other") }).site())
    }

    @Test
    fun forgetTakesTheSiteTheListAndWhatWasLeftBesideThemWithNoKeyOrDestination() {
        save()
        links().saveSite(site)
        links().list { it.add(record()) }
        File(keep, "share-site.bin.tmp").writeBytes(ByteArray(1))
        File(keep, "cloud-shares.json.tmp").writeBytes(ByteArray(1))
        val names = listOf("share-site.bin", "share-site.bin.tmp", "cloud-shares.json", "cloud-shares.json.tmp")
        assertEquals("the files have these names", names, names.filter { File(keep, it).isFile })
        File(keep, "cloud-secrets.bin").delete()
        File(keep, "cloud-index.journal").writeBytes(ByteArray(1))
        loads.clear()
        links({ null }).forget()
        assertEquals(emptyList<String>(), names.filter { File(keep, it).exists() })
        assertTrue("no key is loaded to forget", loads.isEmpty())
        assertTrue("nothing else of the destination's", File(keep, "cloud-index.journal").isFile)
    }
}
