package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.Gcm
import com.markfoundry.sealedbucket.backup.cloud.hkdfSha256
import java.io.File
import java.io.IOException
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The sealed list of links (spec/WEB_SHARING.md section 7): what it keeps, that it is sealed and stamped, and that a kill mid-write leaves the old list. */
class ShareListTest {
    @get:Rule val tmp = TemporaryFolder()

    private val master = ByteArray(32) { (it + 1).toByte() }
    private val keys = CloudKeys(master)
    private val stamp = keys.stamp("bucket-target")
    private val file by lazy { File(tmp.root, ShareList.FILE) }
    private val rnd = java.util.Random(3)
    private fun bytes(n: Int) = ByteArray(n).also(rnd::nextBytes)

    private fun list(k: CloudKeys = keys, st: String = stamp, sync: (java.io.FileOutputStream) -> Unit = { it.fd.sync() }) = ShareList(file, k, st, sync)

    private fun record(tier: ShareTier = ShareTier.PRESIGNED, end: Long = 2_000, s: ByteArray = bytes(32)): ShareRecord {
        val id = ShareId.random(::bytes)
        val text = "https://viewer.example/#${tier.number}.${Base64.getUrlEncoder().withoutPadding().encodeToString(s)}.${id.hex}"
        return ShareRecord(id, s, tier, 1_000, end, 3, 1, text, if (tier == ShareTier.SERVICE) "share.example" else null)
    }

    @Test
    fun whatIsAddedIsReadBackByTheNextListOfTheSameFile() {
        val a = record()
        val b = record(ShareTier.SERVICE, end = 0)
        list().apply {
            add(a)
            add(b)
        }
        val back = list().all()
        assertEquals(listOf(a.id, b.id), back.map { it.id })
        for ((x, y) in listOf(a, b).zip(back)) {
            assertArrayEquals(x.s(), y.s())
            assertEquals(listOf(x.tier, x.createdMs, x.endMs, x.photos, x.videos, x.link, x.serviceHost, x.cancelled), listOf(y.tier, y.createdMs, y.endMs, y.photos, y.videos, y.link, y.serviceHost, y.cancelled))
        }
        assertFalse(list().unreadable())
    }

    @Test
    fun aServiceLinkCanBeCancelledATierOneLinkCannotAndEitherCanBeRemoved() {
        val a = record()
        val b = record(ShareTier.SERVICE)
        list().apply {
            add(a)
            add(b)
            assertFalse("tier 1 cannot be cancelled", markCancelled(a.id))
            assertTrue(markCancelled(b.id))
        }
        assertEquals(listOf(false, true), list().all().map { it.cancelled })
        assertEquals(ShareState.CANCELLED, list().all()[1].state(0))
        assertTrue(list().remove(a.id))
        assertFalse(list().remove(a.id))
        assertEquals(listOf(b.id), list().all().map { it.id })
        try {
            list().add(b)
            fail("one id twice")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun aLinkHasEndedOnceItsEndHasPassedAndOneWithNoEndNever() {
        val ends = record(end = 2_000)
        val never = record(ShareTier.SERVICE, end = 0)
        assertEquals(ShareState.LIVE, ends.state(1_999))
        assertEquals(ShareState.ENDED, ends.state(2_000))
        assertEquals(ShareState.LIVE, never.state(Long.MAX_VALUE))
        list().apply {
            add(ends)
            add(never)
            assertEquals(2, liveCount(1_999))
            assertEquals(1, liveCount(2_000))
        }
    }

    @Test
    fun theFileHoldsNothingReadableNotSAndNoName() {
        val s = bytes(32)
        val r = record(s = s)
        list().add(r)
        val raw = file.readBytes()
        assertFalse("S in clear", indexOf(raw, s) >= 0)
        val text = String(raw, Charsets.ISO_8859_1)
        for (clear in listOf(r.id.hex, Base64.getUrlEncoder().withoutPadding().encodeToString(s), "viewer.example", "links", "tier")) assertFalse("$clear in clear", clear in text)
    }

    @Test
    fun anotherRepositorysOrPlacesListIsNotReadNorWrittenOverUntilTheOwnerStartsOver() {
        list().add(record())
        val kept = file.readBytes()
        val other = list(k = CloudKeys(ByteArray(32) { 9 }))
        assertTrue(other.all().isEmpty())
        assertTrue(other.unreadable())
        assertNull("not known, never 0", other.liveCount(0))
        try {
            other.add(record())
            fail("an unreadable list was written over")
        } catch (_: ShareListUnreadable) {
        }
        assertArrayEquals(kept, file.readBytes())
        val place = list(st = keys.stamp("another-target"))
        assertTrue(place.all().isEmpty())
        assertTrue(place.unreadable())
        val changed = kept.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        file.writeBytes(changed)
        assertTrue("a changed byte", list().unreadable())
        assertTrue(list().all().isEmpty())
        val fresh = record()
        list().apply {
            startOver()
            assertFalse(unreadable())
            assertEquals(0, liveCount(0))
            add(fresh)
        }
        assertEquals(listOf(fresh.id), list().all().map { it.id })
    }

    @Test
    fun theFileIsSealedWithTheListsOwnKeyAndHoldsExactlyItsFields() {
        val s1 = bytes(32)
        val a = record(s = s1)
        val b = record(ShareTier.SERVICE)
        list().apply {
            add(a)
            add(b)
        }
        // HKDF(M, 32 zero bytes, "gcb1/shares"), the destination's stamp in the authenticated data: worked out here by hand.
        val key = hkdfSha256(master, ByteArray(32), "gcb1/shares".toByteArray(), 32)
        val o = JSONObject(String(Gcm.open(key, file.readBytes(), "gcb1/shares/$stamp".toByteArray()), Charsets.UTF_8))
        assertEquals(setOf("v", "links"), o.keys().asSequence().toSet())
        assertEquals(1, o.get("v"))
        val links = o.getJSONArray("links")
        val fields = setOf("id", "s", "tier", "c", "e", "photos", "videos", "link", "cancelled")
        assertEquals(fields, links.getJSONObject(0).keys().asSequence().toSet())
        assertEquals("tier 2 also its service's host", fields + "host", links.getJSONObject(1).keys().asSequence().toSet())
        assertEquals(a.id.hex, links.getJSONObject(0).get("id"))
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(s1), links.getJSONObject(0).get("s"))
        assertEquals(a.link, links.getJSONObject(0).get("link"))
    }

    @Test
    fun aWriteThatIsInterruptedLeavesTheOldListWhole() {
        val a = record()
        list().add(a)
        val before = file.readBytes()
        val killed = list(sync = { it.write(ByteArray(10)); throw IOException("killed") })
        try {
            killed.add(record())
            fail("the write went through")
        } catch (_: IOException) {
        }
        assertArrayEquals(before, file.readBytes())
        assertEquals(listOf(a.id), list().all().map { it.id })
        // The half-written file beside it is not read, and the next write puts a whole one over it.
        assertTrue(File(tmp.root, ShareList.FILE + ".tmp").isFile)
        val b = record()
        list().add(b)
        assertEquals(listOf(a.id, b.id), list().all().map { it.id })
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int = (0..hay.size - needle.size).firstOrNull { i -> needle.indices.all { hay[i + it] == needle[it] } } ?: -1
}
