package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.JcaKit
import com.markfoundry.sealedbucket.backup.cloud.S3Error
import com.markfoundry.sealedbucket.backup.cloud.hkdfSha256
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The key export of one item (spec/WEB_SHARING.md section 3): `K_o` and `K_t` from the master key and the headers' salts, and nothing else. */
class ShareHeadersTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }

    @After
    fun close() = rig.close()

    @Test
    fun theKeysAreTheObjectsOwnAndOpenItAndNothingElse() {
        val item = ShareKit.put(rig, 1, size = 5000)
        val headers = rig.reader().use { r -> ShareCoreKit.readHeaders(r.reads, listOf(item.entry)) { false } }
        val salts = headers.getValue(item.entry.id) as ItemHeaders.Salts
        val o = rig.objectBytes("o/${item.entry.id}")
        val t = rig.objectBytes("t/${item.entry.id}")
        assertArrayEquals(o.copyOfRange(8, 24), salts.original)
        assertArrayEquals(t.copyOfRange(8, 24), salts.thumb)
        val id = CloudKeys.fromHex(item.entry.id)!!
        val k = ShareCoreKit.itemKeys(rig.keys, id, salts)
        // HKDF(M, salt, "gcb1/obj" || kind || id), worked out here by hand.
        assertArrayEquals(hkdfSha256(rig.master, salts.original, "gcb1/obj".toByteArray() + byteArrayOf(1) + id, 32), k.original)
        assertArrayEquals(hkdfSha256(rig.master, salts.thumb!!, "gcb1/obj".toByteArray() + byteArrayOf(2) + id, 32), k.thumb)
        val start = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)
        assertArrayEquals(item.plain, JcaKit.Opening(ByteArrayInputStream(o, start, o.size - start), k.original.copyOf(), o.copyOf(24), id, 1 shl 20).readBytes())
        assertArrayEquals(item.thumb, JcaKit.Opening(ByteArrayInputStream(t, 24, t.size - 24), k.thumb!!.copyOf(), t.copyOf(24), id, 1 shl 16).readBytes())
        for (other in listOf(rig.master, CoreKit.metaKey(rig.master, 1, id, salts.original), k.thumb)) assertFalse("K_o is no other key", other.contentEquals(k.original))
        k.wipe()
        assertFalse(k.original.any { it != 0.toByte() } || k.thumb!!.any { it != 0.toByte() })
    }

    @Test
    fun anEntryWithoutAThumbnailReadsNoThumbnail() {
        val item = ShareKit.put(rig, 2, thumb = false)
        val salts = rig.reader().use { r -> ShareCoreKit.readHeaders(r.reads, listOf(item.entry)) { false } }.getValue(item.entry.id) as ItemHeaders.Salts
        assertNull(salts.thumb)
        assertFalse(rig.server.requests.any { it.key.startsWith("t/") })
        rig.server.objects.remove("o/${item.entry.id}")
        assertSame(ItemHeaders.Missing, rig.reader().use { r -> ShareCoreKit.readHeaders(r.reads, listOf(item.entry)) { false } }.getValue(item.entry.id))
    }

    @Test
    fun aStopEndsTheReadsThatHaveNotStarted() {
        val items = (1..30).map { ShareKit.put(rig, it) }
        val stopped = AtomicBoolean()
        rig.server.onRequest = { if (it.key.startsWith("o/")) stopped.set(true) }
        try {
            rig.reader().use { r -> ShareCoreKit.readHeaders(r.reads, items.map { it.entry }) { stopped.get() } }
            fail("the reads went on after the stop")
        } catch (_: InterruptedIOException) {
        }
        val asked = rig.server.requests.count { it.headers["range"] == "bytes=0-23" }
        assertTrue("$asked header reads: only the items already started are read", asked <= 2 * ShareCoreKit.LANES)
    }

    @Test
    fun aStopEndsAReadThatHangsAtOnce() {
        val items = (1..3).map { ShareKit.put(rig, it) }
        val held = CountDownLatch(1)
        rig.server.onRequest = { if (it.key.startsWith("o/")) held.await(20, TimeUnit.SECONDS) }
        val started = System.nanoTime()
        val stopAt = started + 300_000_000
        try {
            rig.reader().use { r -> ShareCoreKit.readHeaders(r.newReads(), items.map { it.entry }) { System.nanoTime() > stopAt } }
            fail("the reads went on after the stop")
        } catch (_: InterruptedIOException) {
        } finally {
            held.countDown()
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        // The bucket holds the read for 20 s; a busy machine gets room.
        assertTrue("$ms ms: the stop waited for the bucket", ms < 5_000)
    }

    @Test
    fun theReadsClientIsLetGoWhenTheyEnd() {
        val item = ShareKit.put(rig, 1)
        rig.reader().use { r ->
            val reads = r.newReads()
            ShareCoreKit.readHeaders(reads, listOf(item.entry)) { false }
            val before = rig.server.requests.size
            try {
                reads.getRanged("o/${item.entry.id}", 0, 23)
                fail("the client still reads")
            } catch (_: IOException) {
            }
            assertEquals("nothing more was asked", before, rig.server.requests.size)
        }
    }

    @Test
    fun aFailureThatClearsUpIsTriedAgainAndARefusalIsNot() {
        val a = ShareKit.put(rig, 1, thumb = false)
        fun asked() = rig.server.requests.count { it.key == "o/${a.entry.id}" }
        // The client tries twice; a 503 on both tries of the first two reads, then an answer: the third read of three.
        rig.server.inject(4, FakeS3Server.Fault.Status(503, "SlowDown")) { it.key == "o/${a.entry.id}" }
        val got = rig.reader().use { r -> ShareCoreKit.readHeaders(r.newReads(), listOf(a.entry)) { false } }
        assertTrue(got.getValue(a.entry.id) is ItemHeaders.Salts)
        assertEquals(5, asked())
        rig.server.inject(6, FakeS3Server.Fault.Status(503, "SlowDown")) { it.key == "o/${a.entry.id}" }
        try {
            rig.reader().use { r -> ShareCoreKit.readHeaders(r.newReads(), listOf(a.entry)) { false } }
            fail("three failed reads made a link")
        } catch (e: S3Error) {
            assertEquals(503, e.status)
        }
        assertEquals("three reads of two tries each", 11, asked())
        rig.server.inject(1, FakeS3Server.Fault.Status(403, "AccessDenied")) { it.key == "o/${a.entry.id}" }
        try {
            rig.reader().use { r -> ShareCoreKit.readHeaders(r.newReads(), listOf(a.entry)) { false } }
            fail("a refused key made a link")
        } catch (_: IOException) {
        }
        assertEquals("a refusal is asked once", 12, asked())
    }

    @Test
    fun aThumbnailShorterThanAHeaderOrOfALengthNoThumbnailHasIsLeftOut() {
        val items = (1..4).map { ShareKit.put(rig, it) }
        val t = items.map { "t/${it.entry.id}" }
        rig.server.objects[t[0]] = Stored(rig.objectBytes(t[0]).copyOf(10), emptyMap())
        rig.server.objects[t[1]] = Stored(ByteArray(0), emptyMap())
        rig.server.objects[t[2]] = Stored(rig.objectBytes(t[2]).copyOf(CloudFormat.HEADER + 10), emptyMap())
        val got = rig.reader().use { r -> ShareCoreKit.readHeaders(r.newReads(), items.map { it.entry }) { false } }
        for (i in 0..2) assertNull("thumbnail $i", (got.getValue(items[i].entry.id) as ItemHeaders.Salts).thumb)
        assertArrayEquals("a whole one is kept", rig.objectBytes(t[3]).copyOfRange(8, 24), (got.getValue(items[3].entry.id) as ItemHeaders.Salts).thumb)
    }

    @Test
    fun aReadThatFailsAsTheStopLandsIsTheStop() {
        val a = ShareKit.put(rig, 1, thumb = false)
        val stopped = AtomicBoolean()
        rig.server.onRequest = { if (it.key.startsWith("o/")) stopped.set(true) }
        rig.server.inject(1, FakeS3Server.Fault.Status(403, "AccessDenied")) { it.key.startsWith("o/") }
        try {
            rig.reader().use { r -> ShareCoreKit.readHeaders(r.newReads(), listOf(a.entry)) { stopped.get() } }
            fail("a link was made")
        } catch (_: InterruptedIOException) {
        }
    }
}
