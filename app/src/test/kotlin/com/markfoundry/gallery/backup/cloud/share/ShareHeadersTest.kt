package com.markfoundry.gallery.backup.cloud.share

import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CloudRig
import com.markfoundry.gallery.backup.cloud.OpeningInputStream
import com.markfoundry.gallery.vault.hkdfSha256
import java.io.ByteArrayInputStream
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The key export of one item (docs/WEB_SHARING.md section 3): `K_o` and `K_t` from the master key and the headers' salts, and nothing else. */
class ShareHeadersTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }

    @After
    fun close() = rig.close()

    @Test
    fun theKeysAreTheObjectsOwnAndOpenItAndNothingElse() {
        val item = ShareKit.put(rig, 1, size = 5000)
        val headers = rig.reader().use { r -> ShareHeaders.read(r.reads, listOf(item.entry)) { false } }
        val salts = headers.getValue(item.entry.id) as ItemHeaders.Salts
        val o = rig.objectBytes("o/${item.entry.id}")
        val t = rig.objectBytes("t/${item.entry.id}")
        assertArrayEquals(o.copyOfRange(8, 24), salts.original)
        assertArrayEquals(t.copyOfRange(8, 24), salts.thumb)
        val id = CloudKeys.fromHex(item.entry.id)!!
        val k = ShareHeaders.keys(rig.keys, id, salts)
        // HKDF(M, salt, "gcb1/obj" || kind || id), worked out here by hand.
        assertArrayEquals(hkdfSha256(rig.master, salts.original, "gcb1/obj".toByteArray() + byteArrayOf(1) + id, 32), k.original)
        assertArrayEquals(hkdfSha256(rig.master, salts.thumb!!, "gcb1/obj".toByteArray() + byteArrayOf(2) + id, 32), k.thumb)
        val start = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)
        assertArrayEquals(item.plain, OpeningInputStream(ByteArrayInputStream(o, start, o.size - start), k.original.copyOf(), o.copyOf(24), id, 1 shl 20).readBytes())
        assertArrayEquals(item.thumb, OpeningInputStream(ByteArrayInputStream(t, 24, t.size - 24), k.thumb!!.copyOf(), t.copyOf(24), id, 1 shl 16).readBytes())
        for (other in listOf(rig.master, CloudFormat.metaKey(rig.master, 1, id, salts.original), k.thumb)) assertFalse("K_o is no other key", other.contentEquals(k.original))
        k.wipe()
        assertFalse(k.original.any { it != 0.toByte() } || k.thumb!!.any { it != 0.toByte() })
    }

    @Test
    fun anEntryWithoutAThumbnailReadsNoThumbnail() {
        val item = ShareKit.put(rig, 2, thumb = false)
        val salts = rig.reader().use { r -> ShareHeaders.read(r.reads, listOf(item.entry)) { false } }.getValue(item.entry.id) as ItemHeaders.Salts
        assertNull(salts.thumb)
        assertFalse(rig.server.requests.any { it.key.startsWith("t/") })
        rig.server.objects.remove("o/${item.entry.id}")
        assertSame(ItemHeaders.Missing, rig.reader().use { r -> ShareHeaders.read(r.reads, listOf(item.entry)) { false } }.getValue(item.entry.id))
    }

    @Test
    fun aStopEndsTheReadsThatHaveNotStarted() {
        val items = (1..30).map { ShareKit.put(rig, it) }
        val stopped = AtomicBoolean()
        rig.server.onRequest = { if (it.key.startsWith("o/")) stopped.set(true) }
        try {
            rig.reader().use { r -> ShareHeaders.read(r.reads, items.map { it.entry }) { stopped.get() } }
            fail("the reads went on after the stop")
        } catch (_: InterruptedIOException) {
        }
        val asked = rig.server.requests.count { it.headers["range"] == "bytes=0-23" }
        assertTrue("$asked header reads: only the items already started are read", asked <= 2 * ShareHeaders.LANES)
    }
}
