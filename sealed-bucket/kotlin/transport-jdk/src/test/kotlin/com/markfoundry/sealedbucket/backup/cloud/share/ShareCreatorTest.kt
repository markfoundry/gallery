package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ShareExpiry.Fixed
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import com.markfoundry.sealedbucket.net.PlainGet
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudFormat as OracleFormat
import com.markfoundry.sealedbucket.oracle.backup.cloud.SealedBucketInternal as OracleInternal
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The creator end to end against the fake bucket (spec/WEB_SHARING.md sections 3, 4 and 7), which checks every presigned request on its own: a tier 1
 * link's addresses really read the manifest and the items with ranged GETs and stop at the end; a tier 2 link registers exactly its objects; every way a
 * link is not made, and a stop at each step. The fake signing key is built at runtime (the fake's own).
 */
class ShareCreatorTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder(), prefix = "phone/").also { it.writeRepo() } }
    private val registrar = ShareKit.Registrar()
    @Volatile private var stop = false
    private val at = Instant.parse("2026-12-29T10:30:00.250Z").toEpochMilli()
    private val second = at - 250
    private val hour = 3_600_000L
    private val viewer = "https://viewer.example"
    private val random = java.util.Random(11)
    private val given = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
    private val rng: (Int) -> ByteArray = { n -> ByteArray(n).also(random::nextBytes).also { given += it } }

    @After
    fun close() = rig.close()

    private fun creator(reader: CloudReader = rig.reader(), service: ShareRegistrar? = registrar, prefix: String = rig.prefix) =
        ShareCreator(reader, { name, bytes -> rig.s3().put(name, bytes) }, ShareSigning(rig.server.credentials, rig.server.region, "127.0.0.1:${rig.server.port}", rig.server.bucket, prefix), service, { at }, rng)

    private fun request(items: List<ShareKit.Item>, expiry: ShareExpiry = Fixed.HOUR_1, tier: ShareTier = ShareTier.PRESIGNED, allowMetered: Boolean = false) =
        ShareRequest(items.map { it.entry }, expiry, tier, viewer, allowMetered = allowMetered)

    private fun failed(why: OpenWhy, block: () -> Unit): ShareFailed {
        try {
            block()
        } catch (e: ShareFailed) {
            assertEquals(why, e.why)
            return e
        }
        fail("a link was made")
        throw AssertionError()
    }

    private fun writes() = rig.server.requests.filter { it.method != "GET" && it.method != "HEAD" }

    private fun manifestOf(made: ShareCreated, tier: ShareTier): ShareManifest {
        val bytes = rig.server.objects.getValue(rig.prefix + made.link.id.objectName).bytes
        return (ShareManifest.read(ShareCoreKit.openManifest(made.link.s(), made.link.id, bytes), tier) as ShareManifest.Read.Ok).manifest
    }

    @Test
    fun aTierOneLinksAddressesReadTheManifestAndEveryItemWithRangedGetsUntilTheLinkEnds() {
        val a = ShareKit.put(rig, 1)
        val b = ShareKit.put(rig, 2, size = (1 shl 20) + 100, mime = "video/mp4")
        val c = ShareKit.put(rig, 3, thumb = false)
        val made = creator().create(request(listOf(a, b, c)))
        val link = ShareLink.parse(made.link.text)!!
        assertEquals(ShareTier.PRESIGNED, link.tier)
        assertEquals(second + hour, made.endMs)
        // The creator read headers only (24 bytes of each o/ and of each t/ the entry names) and wrote the manifest only.
        val creatorReads = rig.server.requests("GET").filter { !it.has("X-Amz-Signature") && (it.key.contains("/o/") || it.key.contains("/t/")) }
        assertEquals(setOf("bytes=0-23"), creatorReads.map { it.headers["range"] }.toSet())
        assertEquals(listOf(a, b, c).map { "o/${it.entry.id}" }.toSet() + listOf(a, b).map { "t/${it.entry.id}" }, creatorReads.map { it.key.removePrefix("phone/") }.toSet())
        assertEquals(listOf("PUT phone/${link.id.objectName}"), writes().map { "${it.method} ${it.key}" })

        rig.server.presignClockMs = { second + 1000 }
        val got = PlainGet.get(link.manifestUrl!!)
        assertEquals(200, got.code)
        val m = (ShareManifest.read(ShareCoreKit.openManifest(link.s(), link.id, got.body), ShareTier.PRESIGNED) as ShareManifest.Read.Ok).manifest
        assertEquals(second, m.createdMs)
        assertEquals(second + hour, m.endMs)
        assertEquals(listOf(a, b, c).map { it.entry.id }, m.items.map { it.id })
        for ((item, kit) in m.items.zip(listOf(a, b, c))) {
            assertEquals(listOf(kit.entry.name, kit.entry.mime, kit.entry.size, kit.entry.width, kit.entry.height, kit.entry.takenMs), listOf(item.name, item.mime, item.size, item.width, item.height, item.takenMs))
            assertArrayEquals("the original, with K_o alone", kit.plain, ShareKit.openOriginal(item.urls!!.original, item))
            if (kit.thumb == null) {
                assertNull(item.thumb)
                assertNull(item.urls!!.thumb)
            } else {
                assertArrayEquals("the thumbnail, with K_t alone", kit.thumb, ShareKit.openThumb(item.urls!!.thumb!!, item))
            }
        }
        // A seek: the second chunk of the video alone, one ranged GET.
        val video = m.items[1]
        val length = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, video.size)
        val from = CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, 1)
        val part = PlainGet.get(video.urls!!.original, range = "bytes=$from-${length - 1}")
        assertEquals(206, part.code)
        val header = PlainGet.get(video.urls!!.original, range = "bytes=0-23").body
        // Opened by the oracle (the old JCA code) with K_o alone, as a viewer would: not by the code that made the key.
        @OptIn(OracleInternal::class)
        val opened = OracleFormat.gcm(Cipher.DECRYPT_MODE, video.original, OracleFormat.nonce(1, true), OracleFormat.aad(header, CloudKeys.fromHex(video.id)!!)).doFinal(part.body)
        assertArrayEquals(b.plain.copyOfRange(1 shl 20, b.plain.size), opened)
        assertTrue("every presigned request passed the fake's own check", rig.server.requests.filter { it.has("X-Amz-Signature") }.all { it.signatureOk })
        assertFalse("the manifest names no folder", String(ShareCoreKit.openManifest(link.s(), link.id, got.body)).contains("DCIM"))

        rig.server.presignClockMs = { second + hour }
        assertEquals("the last moment still reads", 200, PlainGet.get(link.manifestUrl!!).code)
        rig.server.presignClockMs = { second + hour + 1 }
        assertEquals(403, PlainGet.get(link.manifestUrl!!).code)
        for (item in m.items) {
            assertEquals(403, PlainGet.get(item.urls!!.original, range = "bytes=0-23").code)
            item.urls!!.thumb?.let { assertEquals(403, PlainGet.get(it).code) }
        }

        val r = made.record
        assertEquals(listOf<Any>(2, 1, second, second + hour), listOf<Any>(r.photos, r.videos, r.createdMs, r.endMs))
        assertEquals(made.link.text, r.link)
        assertArrayEquals(link.s(), r.s())
        assertNull(r.serviceHost)
        assertTrue("no request went to the viewer or a service", registrar.made.isEmpty())
        assertTrue("the creator's own S is wiped once the link holds its copy", given.single { it.size == 32 }.all { it == 0.toByte() })
    }

    @Test
    fun aTierTwoLinkRegistersItsManifestAndTheItemsObjectsAndCarriesNoAddresses() {
        val a = ShareKit.put(rig, 1)
        val c = ShareKit.put(rig, 3, thumb = false)
        val made = creator().create(request(listOf(a, c), Fixed.DAYS_30, ShareTier.SERVICE))
        assertTrue(made.link.text, made.link.text.startsWith("$viewer/#2.") && made.link.text.count { it == '.' } == 3)
        val reg = registrar.made.single()
        assertEquals(made.link.id, reg.id)
        assertEquals(second + 30 * 24 * hour, reg.expMs)
        assertEquals(listOf(made.link.id.objectName, "o/${a.entry.id}", "t/${a.entry.id}", "o/${c.entry.id}"), reg.keys)
        assertTrue(manifestOf(made, ShareTier.SERVICE).items.all { it.urls == null })
        assertEquals("share.example", made.record.serviceHost)
        assertFalse("no address is presigned for tier 2", rig.server.requests.any { it.has("X-Amz-Signature") } || String(ShareCoreKit.openManifest(made.link.s(), made.link.id, rig.server.objects.getValue("phone/" + made.link.id.objectName).bytes)).contains("X-Amz"))
        val never = creator().create(request(listOf(a), Fixed.NEVER, ShareTier.SERVICE))
        assertEquals(0L, registrar.made.last().expMs)
        assertEquals(0L, never.endMs)
        assertEquals(ShareState.LIVE, never.record.state(Long.MAX_VALUE))
    }

    @Test
    fun aThumbnailThatIsMissingOrNotOursLeavesTheItemWithoutOne() {
        val a = ShareKit.put(rig, 1)
        val b = ShareKit.put(rig, 2)
        rig.server.objects.remove("phone/t/${a.entry.id}")
        rig.server.objects["phone/t/${b.entry.id}"] = Stored(ByteArray(30) { 7 }, emptyMap())
        val made = creator().create(request(listOf(a, b), tier = ShareTier.SERVICE))
        assertTrue(manifestOf(made, ShareTier.SERVICE).items.all { it.thumb == null })
        assertEquals(listOf(made.link.id.objectName, "o/${a.entry.id}", "o/${b.entry.id}"), registrar.made.single().keys)
        val one = creator().create(request(listOf(a)))
        val item = manifestOf(one, ShareTier.PRESIGNED).items.single()
        assertNull(item.thumb)
        assertNull(item.urls!!.thumb)
    }

    @Test
    fun anOriginalThatIsMissingOrNotWhatTheListSaysStopsTheShareBeforeAnythingIsWritten() {
        val a = ShareKit.put(rig, 1)
        val b = ShareKit.put(rig, 2)
        val c = ShareKit.put(rig, 3)
        rig.server.objects.remove("phone/o/${b.entry.id}")
        val gone = failed(OpenWhy.MISSING) { creator().create(request(listOf(a, b))) }
        assertEquals(listOf(b.entry.id), gone.missing)
        val cBytes = rig.server.objects.getValue("phone/o/${c.entry.id}").bytes
        rig.server.objects["phone/o/${c.entry.id}"] = Stored(cBytes + 0, emptyMap())
        assertEquals(listOf(c.entry.id), failed(OpenWhy.DAMAGED) { creator().create(request(listOf(a, c))) }.damaged)
        rig.server.objects["phone/o/${c.entry.id}"] = Stored(cBytes.copyOf().also { it[4] = 2 }, emptyMap())
        assertEquals("a thumbnail's header where an original's should be", listOf(c.entry.id), failed(OpenWhy.DAMAGED) { creator().create(request(listOf(c))) }.damaged)
        val both = failed(OpenWhy.MISSING) { creator().create(request(listOf(a, b, c))) }
        assertEquals(listOf(b.entry.id) to listOf(c.entry.id), both.missing to both.damaged)
        assertTrue(writes().isEmpty())
        assertTrue(registrar.made.isEmpty())
    }

    @Test
    fun aBucketWhoseRangedAnswersCannotBeUsedOrThatRefusesTheKeyStopsTheShareInItsOwnWords() {
        val a = ShareKit.put(rig, 1)
        rig.server.ignoresRange = true
        failed(OpenWhy.BAD_ANSWERS) { creator().create(request(listOf(a))) }
        rig.server.ignoresRange = false
        rig.server.rangeShift = 1
        failed(OpenWhy.BAD_ANSWERS) { creator().create(request(listOf(a))) }
        rig.server.rangeShift = 0
        // A thumbnail's total too long for any number: the bucket's answer cannot be used, said in words, never a crash.
        rig.server.contentRangeTotal = { if (it.contains("/t/")) "9".repeat(20) else null }
        failed(OpenWhy.BAD_ANSWERS) { creator().create(request(listOf(a))) }
        rig.server.contentRangeTotal = { null }
        assertTrue(writes().isEmpty())
        rig.server.inject(5, FakeS3Server.Fault.Status(403, "AccessDenied")) { it.method == "PUT" }
        val e = failed(OpenWhy.REFUSED) { creator().create(request(listOf(a))) }
        assertEquals(CloudWhy.WRONG_KEY, e.refused)
    }

    @Test
    fun headersAreReadSixAtATime() {
        val items = (1..20).map { ShareKit.put(rig, it) }
        val now = AtomicInteger()
        val most = AtomicInteger()
        rig.server.onRequest = { r ->
            if (r.headers["range"] == "bytes=0-23") {
                most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
                Thread.sleep(120)
                now.decrementAndGet()
            }
        }
        creator().create(request(items))
        assertEquals(6, most.get())
        assertEquals(40, rig.server.requests.count { it.headers["range"] == "bytes=0-23" })
    }

    /** The sheet's progress (spec/WEB_SHARING.md section 7): one count per item whose headers are read, every one of them, of the whole. */
    @Test
    fun progressCountsEachItemAsItsHeadersAreReadUpToTheTotal() {
        val items = (1..9).map { ShareKit.put(rig, it, thumb = it % 2 == 0) }
        val seen = java.util.concurrent.CopyOnWriteArrayList<Pair<Int, Int>>()
        creator().create(request(items), progress = { done, total -> seen += done to total })
        assertEquals((1..9).toSet(), seen.map { it.first }.toSet())
        assertTrue(seen.all { it.second == 9 })
    }

    @Test
    fun aStopEndsTheCreatorCleanlyAtEveryStep() {
        val a = ShareKit.put(rig, 1)
        // During the header reads: nothing is written.
        rig.server.onRequest = { if (it.key.contains("/o/")) stop = true }
        failed(OpenWhy.CLOSED) { creator().create(request(listOf(a), tier = ShareTier.SERVICE)) { stop } }
        assertTrue(writes().isEmpty())
        // At the manifest's PUT: a stray s/ object, nothing registered.
        stop = false
        rig.server.onRequest = { if (it.method == "PUT") stop = true }
        failed(OpenWhy.CLOSED) { creator().create(request(listOf(a), tier = ShareTier.SERVICE)) { stop } }
        assertEquals(1, rig.server.objects.keys.count { it.startsWith("phone/s/") })
        assertTrue(registrar.made.isEmpty())
        // During the registration: the share is cancelled again.
        stop = false
        rig.server.onRequest = null
        registrar.onRegister = { stop = true }
        failed(OpenWhy.CLOSED) { creator().create(request(listOf(a), tier = ShareTier.SERVICE)) { stop } }
        assertEquals(registrar.made.map { it.id }, registrar.cancelled)
        assertTrue("every S made before a stop is wiped", given.filter { it.size == 32 }.let { s -> s.size == 2 && s.all { k -> k.all { it == 0.toByte() } } })
        // A closed session asks nothing.
        val reader = rig.reader().also { it.close() }
        val before = rig.server.requests.size
        failed(OpenWhy.CLOSED) { creator(reader).create(request(listOf(a))) }
        assertEquals(before, rig.server.requests.size)
    }

    @Test
    fun aStopWhileAHeaderReadHangsEndsTheCreatorAtOnceAndAsksNoMore() {
        val items = (1..30).map { ShareKit.put(rig, it) }
        val held = java.util.concurrent.CountDownLatch(1)
        rig.server.onRequest = { if (it.key.contains("/o/")) held.await(20, java.util.concurrent.TimeUnit.SECONDS) }
        val started = System.nanoTime()
        try {
            failed(OpenWhy.CLOSED) { creator().create(request(items, tier = ShareTier.SERVICE)) { System.nanoTime() - started > 300_000_000 } }
        } finally {
            held.countDown()
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        // The bucket holds the read for 20 s; a busy machine gets room.
        assertTrue("$ms ms: the stop waited for the bucket", ms < 5_000)
        val asked = rig.server.requests.count { it.headers["range"] == "bytes=0-23" }
        assertTrue("$asked header reads: only the items already started", asked <= 2 * ShareCoreKit.LANES)
        assertTrue(writes().isEmpty())
        assertTrue(registrar.made.isEmpty())
    }

    @Test
    fun aRegistrationThatFailsWipesItsSAndTheFallbackIsANewTierOneLinkAfterACancel() {
        val a = ShareKit.put(rig, 1)
        registrar.fail = IOException("the service is down")
        registrar.kept = true
        val failed = try {
            creator().create(request(listOf(a), Fixed.DAYS_7, ShareTier.SERVICE))
            fail("a link was made")
            throw AssertionError()
        } catch (e: ShareRegistrationFailed) {
            e
        }
        assertTrue("the failed S is wiped", given.single { it.size == 32 }.all { it == 0.toByte() })
        assertEquals("a stray manifest, never named by a link that was shown", setOf("phone/${failed.id.objectName}"), rig.server.objects.keys.filter { it.startsWith("phone/s/") }.toSet())
        val heads = rig.server.requests.count { it.headers["range"] == "bytes=0-23" }
        val made = creator().fallBack(failed, request(listOf(a), Fixed.DAYS_7))
        assertEquals(listOf(failed.id), registrar.cancelled)
        assertEquals("the failed run's salts are used again", heads, rig.server.requests.count { it.headers["range"] == "bytes=0-23" })
        assertNotEquals(failed.id, made.link.id)
        assertEquals(ShareTier.PRESIGNED, made.link.tier)
        rig.server.presignClockMs = { second + 1000 }
        assertEquals(200, PlainGet.get(made.link.manifestUrl!!).code)
        try {
            creator().fallBack(failed, request(listOf(a), Fixed.DAYS_7, ShareTier.SERVICE))
            fail("a fallback is tier 1")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun aFallbackNeitherWaitsLongOnTheFailedServiceNorPastAStop() {
        val a = ShareKit.put(rig, 1)
        val b = ShareKit.put(rig, 2)
        registrar.fail = IOException("the service is down")
        val failed = try {
            creator().create(request(listOf(a), Fixed.DAYS_7, ShareTier.SERVICE))
            throw AssertionError("a link was made")
        } catch (e: ShareRegistrationFailed) {
            e
        }
        val held = java.util.concurrent.CountDownLatch(1)
        val asked = java.util.concurrent.atomic.AtomicInteger()
        registrar.onCancel = {
            asked.incrementAndGet()
            held.await(20, java.util.concurrent.TimeUnit.SECONDS)
        }
        try {
            // A service that does not answer: the link is made and the wait for the cancel ends at its bound.
            var started = System.nanoTime()
            val made = creator().fallBack(failed, request(listOf(a), Fixed.DAYS_7))
            val ms = (System.nanoTime() - started) / 1_000_000
            assertTrue("$ms ms", ms in ShareCreator.CANCEL_WAIT_MS..ShareCreator.CANCEL_WAIT_MS + 5_000)
            assertEquals(ShareTier.PRESIGNED, made.link.tier)
            // A stop already given: no request, no wait, and the cancel is still sent.
            val before = rig.server.requests.size
            started = System.nanoTime()
            failed(OpenWhy.CLOSED) { creator().fallBack(failed, request(listOf(a), Fixed.DAYS_7)) { true } }
            assertTrue("a stop waited", (System.nanoTime() - started) / 1_000_000 < 3_000)
            assertEquals(before, rig.server.requests.size)
            val deadline = System.nanoTime() + 2_000_000_000
            while (asked.get() < 2 && System.nanoTime() < deadline) Thread.sleep(10)
            assertEquals("both cancels were sent", 2, asked.get())
        } finally {
            held.countDown()
        }
        // Salts of another destination are not used: every header is read again; the items the failed run did not read are read too.
        registrar.onCancel = {}
        val other = ShareCoreKit.registrationFailed(failed.id, IOException(), ShareCoreKit.saltsOf(failed), "another place")
        val heads = rig.server.requests.count { it.headers["range"] == "bytes=0-23" }
        creator().fallBack(other, request(listOf(a), Fixed.DAYS_7))
        assertEquals(heads + 2, rig.server.requests.count { it.headers["range"] == "bytes=0-23" })
        creator().fallBack(failed, request(listOf(a, b), Fixed.DAYS_7))
        assertEquals("b alone", heads + 4, rig.server.requests.count { it.headers["range"] == "bytes=0-23" })
    }

    @Test
    fun whatTheSheetCannotAskIsRefusedBeforeAnyRequest() {
        val a = ShareKit.put(rig, 1)
        val before = rig.server.requests.size
        for ((what, block) in mapOf<String, () -> Unit>(
            "no items" to { creator().create(request(emptyList())) },
            "501 items" to { creator().create(ShareRequest((1..501).map { ShareKit.put(rig, 100 + it).entry }, Fixed.HOUR_1, ShareTier.PRESIGNED, viewer)) },
            "no end in tier 1" to { creator().create(request(listOf(a), Fixed.NEVER)) },
            "30 days in tier 1" to { creator().create(request(listOf(a), Fixed.DAYS_30)) },
            "tier 2 without a service" to { creator(service = null).create(request(listOf(a), tier = ShareTier.SERVICE)) },
            "a viewer typed, not checked (tier 2)" to { creator().create(ShareRequest(listOf(a.entry), Fixed.DAY_1, ShareTier.SERVICE, "https://Viewer.example/")) },
            "a viewer typed, not checked (tier 1)" to { creator().create(ShareRequest(listOf(a.entry), Fixed.DAY_1, ShareTier.PRESIGNED, "viewer.example")) },
            "a title over its cap" to { creator().create(ShareRequest(listOf(a.entry), Fixed.DAY_1, ShareTier.SERVICE, viewer, "t".repeat(ShareManifest.MAX_TITLE + 1))) },
            "a folder prefix without its slash" to { creator(prefix = "phone").create(request(listOf(a))) },
        )) {
            try {
                block()
                fail("$what made a link")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertEquals(before, rig.server.requests.size)
        assertTrue("nothing registered", registrar.made.isEmpty())
        failed(OpenWhy.NEEDS_METERED) { creator(rig.reader(link = { Link.METERED })).create(request(listOf(a))) }
        failed(OpenWhy.OFFLINE) { creator(rig.reader(link = { Link.NONE })).create(request(listOf(a))) }
        assertEquals("nothing is asked on mobile data without the tap", before, rig.server.requests.size)
        creator(rig.reader(link = { Link.METERED })).create(request(listOf(a), allowMetered = true))
        val twice = creator().create(ShareRequest(listOf(a.entry, a.entry), Fixed.HOUR_1, ShareTier.PRESIGNED, viewer))
        assertEquals("an item chosen twice is shared once", 1, manifestOf(twice, ShareTier.PRESIGNED).items.size)
    }

    @Test
    fun aNewerRepositoryOrAnotherBackupIsRefusedInItsOwnWords() {
        val a = ShareKit.put(rig, 1)
        rig.server.objects["phone/repo.json"] = Stored("{\"gcb\":3}".toByteArray(), emptyMap())
        assertEquals(CloudWhy.NEWER_FORMAT, failed(OpenWhy.REFUSED) { creator().create(request(listOf(a))) }.refused)
        rig.writeRepo()
        rig.server.objects["phone/k"] = Stored(CloudRepo.wrapMaster(CloudCode.generate(), rig.master), emptyMap())
        assertEquals(CloudWhy.WRONG_CODE, failed(OpenWhy.REFUSED) { creator().create(request(listOf(a))) }.refused)
        assertTrue(writes().isEmpty())
    }

    @Test
    fun theListGivesBackEachLinkByteForByteWhateverTheViewerAddressIsNow() {
        val a = ShareKit.put(rig, 1)
        val list = ShareList(java.io.File(tmp.root, ShareList.FILE), rig.keys, rig.keys.stamp(rig.targetId))
        val first = creator().create(request(listOf(a)))
        list.add(first.record)
        // The owner changes the viewer's address: a new link is made with the new one, and the old link is still the one that was made.
        val second = creator().create(ShareRequest(listOf(a.entry), Fixed.HOUR_1, ShareTier.SERVICE, "https://new-viewer.example"))
        list.add(second.record)
        val again = ShareList(java.io.File(tmp.root, ShareList.FILE), rig.keys, rig.keys.stamp(rig.targetId)).all()
        assertEquals(listOf(first.link.text, second.link.text), again.map { it.link })
        assertEquals(viewer, ShareLink.parse(again[0].link)!!.viewer)
        assertArrayEquals(first.link.s(), again[0].s())
    }
}
