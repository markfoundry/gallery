package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudUnavailable
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The restore's list (`Repository.restore` makes it with each run's session) over the library's index, and the index's names on demand: a run is told "missing" only by a list read
 * whole now; anything less pauses it. A selection's look-ups open each segment once.
 */
class LibraryRestoreListTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    @Volatile private var link = Link.UNMETERED
    private val reader by lazy { rig.reader(link = { link }) }
    private val root by lazy { File(tmp.newFolder(), SegmentCache.ROOT) }

    @After
    fun stop() {
        reader.close()
        rig.close()
    }

    private fun index() = LibraryIndex(reader, SegmentCache(root, reader.stamp) { 1L shl 40 })

    private fun fill(segments: Int = 3) {
        for (k in 1..segments) LibraryBucket.put(rig, LibraryKit.name(k), k, (0 until 3).map { j -> LibraryKit.entry((k - 1) * 3 + j + 1) })
    }

    private fun missingIsNotDecided(list: LibraryRestoreList, id: String) {
        try {
            list.entry(id)
            fail("an id a list that is not whole does not name must not read as missing")
        } catch (e: InterruptedIOException) {
            throw AssertionError("a pause, not a stop", e)
        } catch (_: IOException) {
        }
    }

    @Test
    fun aListReadWholeNamesWhatItHoldsAndSaysMissingForTheRest() {
        fill()
        val list = LibraryRestoreList(index(), allowMetered = false)
        assertEquals("IMG_4.jpg", list.entry(LibraryKit.id(4))!!.name)
        assertNull("not in a whole list: missing", list.entry(LibraryKit.id(99)))
        assertEquals("the bucket's list is read once a run", 1, LibraryBucket.lists(rig).count { it.param("prefix") == "x%2F" })
        assertEquals("and its objects are listed once, to compare", 1, LibraryBucket.lists(rig).count { it.param("prefix") == "o%2F" })
        assertTrue(LibraryBucket.writes(rig).isEmpty())
    }

    @Test
    fun anIdIsSaidDeletedOnlyByAListReadWhole() {
        fill()
        val late = 4_000_000_000_000L
        LibraryBucket.put(rig, LibraryKit.name(4), ("""{"seg":1,"seq":4,"replaces":[]}""" + "\n" + rig.tombstone(LibraryKit.id(1), late, late)).toByteArray())
        val whole = LibraryRestoreList(index(), allowMetered = false)
        assertFalse("nothing is said before the list was read", whole.deleted(LibraryKit.id(1)))
        assertNull(whole.entry(LibraryKit.id(1)))
        assertTrue(whole.deleted(LibraryKit.id(1)))
        assertFalse("an id nobody deleted", whole.deleted(LibraryKit.id(99)))
        // The bucket stops answering: the saved list is served, and it decides nothing, a deletion included.
        rig.server.inject(10, Fault.Status(503)) { it.method == "GET" && it.key.isEmpty() && it.param("list-type") == "2" }
        val saved = LibraryRestoreList(index(), allowMetered = false)
        assertEquals("IMG_4.jpg", saved.entry(LibraryKit.id(4))!!.name)
        assertFalse("a list that is not whole says nothing of a deletion", saved.deleted(LibraryKit.id(1)))
    }

    @Test
    fun aDeletedIdWhoseObjectIsHeldIsNotSaidDeletedWhileAPartOfTheListCannotBeRead() {
        fill()
        val id = LibraryKit.id(1)
        val late = 4_000_000_000_000L
        LibraryBucket.put(rig, LibraryKit.name(4), ("""{"seg":1,"seq":4,"replaces":[]}""" + "\n" + rig.tombstone(id, late, late)).toByteArray())
        rig.putObject(LibraryKit.entry(1))
        // The list read whole: the tombstone is the last word, the held object is not a file that is missing from the rows.
        val whole = LibraryRestoreList(index(), allowMetered = false)
        assertNull(whole.entry(id))
        assertTrue(whole.deleted(id))
        // A later part does not open: it may hold the entry that put the file back.
        rig.server.objects["x/" + LibraryKit.name(5)] = Stored(ByteArray(64) { 7 }, emptyMap())
        val index = index()
        val list = LibraryRestoreList(index, allowMetered = false)
        missingIsNotDecided(list, id)
        assertFalse("not from a list with a part that cannot be read", list.deleted(id))
        val health = kotlinx.coroutines.runBlocking { index.checkObjects(allowMetered = false) }!!.health
        assertEquals("the held object is counted as not shown", 1, health.hidden)
        assertFalse(health.complete)
        // The object is gone: nothing the bucket holds is left out, the id is missing, and still not said deleted on purpose.
        rig.server.objects.remove(rig.prefix + "o/" + id)
        val gone = LibraryRestoreList(index(), allowMetered = false)
        assertNull(gone.entry(id))
        assertFalse(gone.deleted(id))
    }

    @Test
    fun aFileOfAPartThatDoesNotOpenIsNamedFromItsOwnRecordAndNeverSaidMissing() {
        fill()
        // Part 2 (files 4 to 6) does not open; their objects are in the bucket.
        rig.server.objects["x/" + LibraryKit.name(2)] = Stored(ByteArray(64) { 7 }, emptyMap())
        for (n in 4..6) rig.putObject(LibraryKit.entry(n))
        val list = LibraryRestoreList(index(), allowMetered = false)
        assertEquals("IMG_1.jpg", list.entry(LibraryKit.id(1))!!.name)
        assertEquals("from the object's own block", "IMG_4.jpg", list.entry(LibraryKit.id(4))!!.name)
        assertNull("every object was compared and none has this id: it is missing, whatever the damaged part named", list.entry(LibraryKit.id(99)))
    }

    @Test
    fun whileTheBucketsObjectsCannotBeComparedNothingIsSaidMissing() {
        fill()
        rig.server.objects["x/" + LibraryKit.name(2)] = Stored(ByteArray(64) { 7 }, emptyMap())
        for (n in 4..6) rig.putObject(LibraryKit.entry(n))
        // The listing of o/ does not come: what the damaged part named cannot be told from what is gone.
        rig.server.inject(100, Fault.Status(503)) { it.method == "GET" && it.key.isEmpty() && it.param("prefix") == "o%2F" }
        val list = LibraryRestoreList(index(), allowMetered = false)
        assertEquals("IMG_1.jpg", list.entry(LibraryKit.id(1))!!.name)
        missingIsNotDecided(list, LibraryKit.id(4))
        missingIsNotDecided(list, LibraryKit.id(99))
    }

    @Test
    fun aBucketThatDoesNotAnswerServesTheSavedListAndDecidesNothingMissing() {
        fill()
        runBlocking { index().visit(allowMetered = false) }
        rig.server.inject(10, Fault.Status(503)) { it.method == "GET" && it.key.isEmpty() && it.param("list-type") == "2" }
        val list = LibraryRestoreList(index(), allowMetered = false)
        assertEquals("IMG_8.jpg", list.entry(LibraryKit.id(8))!!.name)
        missingIsNotDecided(list, LibraryKit.id(99))
    }

    @Test
    fun onMobileDataTheListIsReadOnlyWhenThisRestoreAllowedIt() {
        fill()
        link = Link.METERED
        missingIsNotDecided(LibraryRestoreList(index(), allowMetered = false), LibraryKit.id(1))
        assertEquals("nothing asked on mobile data without the restore's switch", 0, rig.server.requests.size)
        assertEquals("IMG_1.jpg", LibraryRestoreList(index(), allowMetered = true).entry(LibraryKit.id(1))!!.name)
    }

    @Test
    fun aRefusalStopsWithItsReasonAndAListTheNetworkWithholdsPausesForTheNetwork() {
        fill()
        rig.consent = false
        rig.reader().use { refused ->
            try {
                LibraryRestoreList(LibraryIndex(refused, SegmentCache(root, refused.stamp) { 1L shl 40 }), allowMetered = false).entry(LibraryKit.id(1))
                fail("a refusal must end the look-up")
            } catch (e: CloudUnavailable) {
                assertEquals(CloudWhy.NOT_ALLOWED, e.why)
            }
        }
        rig.consent = true
        // No saved list: offline, on mobile data without the restore's switch, a bucket that does not answer.
        for ((now, why) in listOf(Link.NONE to OpenWhy.OFFLINE, Link.METERED to OpenWhy.NEEDS_METERED)) {
            link = now
            try {
                LibraryRestoreList(index(), allowMetered = false).entry(LibraryKit.id(1))
                fail("$now: nothing can be decided")
            } catch (e: ListUnreachable) {
                assertEquals(why, e.why)
            }
        }
        link = Link.UNMETERED
        var broken = true
        rig.server.inject(10, Fault.Status(503)) { broken && it.method == "GET" && it.key.isEmpty() && it.param("list-type") == "2" }
        try {
            LibraryRestoreList(index(), allowMetered = false).entry(LibraryKit.id(1))
            fail("an unreachable bucket decides nothing")
        } catch (e: ListUnreachable) {
            assertEquals(OpenWhy.UNREACHABLE, e.why)
        }
        // With the saved list there, an id it does not name is the same pause, not "missing".
        broken = false
        runBlocking { index().visit(allowMetered = false) }
        link = Link.NONE
        try {
            LibraryRestoreList(index(), allowMetered = false).entry(LibraryKit.id(99))
            fail("not whole: nothing decided")
        } catch (e: ListUnreachable) {
            assertEquals(OpenWhy.OFFLINE, e.why)
        }
    }

    @Test
    fun aClosedSessionIsTheRunsStop() {
        fill()
        val list = LibraryRestoreList(index(), allowMetered = false)
        reader.close()
        try {
            list.entry(LibraryKit.id(1))
            fail("a closed session must end the look-up")
        } catch (_: InterruptedIOException) {
        }
    }

    @Test
    fun aSavedPartThatWentAfterTheListWasReadNeverSaysMissingAndIsReadAgainOnceItIsBack() {
        fill()
        val index = index()
        val list = LibraryRestoreList(index, allowMetered = false)
        assertEquals("IMG_1.jpg", list.entry(LibraryKit.id(1))!!.name)
        val part = File(root, "x/" + LibraryKit.name(2))
        val bytes = part.readBytes()
        // "Clear saved copies" on the library screen while the restore runs: the screen's own index over the same folder.
        index().clear()
        assertTrue(!part.exists())
        missingIsNotDecided(list, LibraryKit.id(4))
        missingIsNotDecided(list, LibraryKit.id(7))
        assertNull("a screen gets nothing for it now", runBlocking { index.entry(LibraryKit.id(5)) })
        // Nothing was remembered for the part that could not be read: once its copy is back, it is read.
        part.parentFile!!.mkdirs()
        part.writeBytes(bytes)
        assertEquals("IMG_5.jpg", runBlocking { index.entry(LibraryKit.id(5)) }!!.name)
        assertEquals("IMG_4.jpg", list.entry(LibraryKit.id(4))!!.name)
    }

    @Test
    fun withThePartOfTheNewestWriteOrOfTheHashGoneNoOlderOrHashlessEntryIsHandedOut() {
        // File 1: an older write with its hash in part 1, then a newer full write without one in part 2.
        LibraryBucket.put(rig, LibraryKit.name(1), 1, listOf(LibraryKit.entry(1, at = 1)))
        LibraryBucket.put(rig, LibraryKit.name(2), 2, listOf(LibraryKit.entry(1, name = "IMG_1 edited.jpg", at = 2, sha = null)))
        val whole = LibraryRestoreList(index(), allowMetered = false).entry(LibraryKit.id(1))!!
        assertEquals("the newest write, with the hash of the older one", "IMG_1 edited.jpg" to LibraryKit.sha("h1"), whole.name to whole.sha256)
        for (gone in listOf(2, 1)) {
            // A new index, so nothing is parsed yet; then the part goes.
            val fresh = index()
            runBlocking { fresh.visit(allowMetered = false) }
            val part = File(root, "x/" + LibraryKit.name(gone))
            val bytes = part.readBytes()
            part.delete()
            try {
                runBlocking { fresh.entryOrThrow(LibraryKit.id(1)) }
                fail("part $gone gone: nothing may be handed out for the file")
            } catch (e: InterruptedIOException) {
                throw AssertionError("a pause, not a stop", e)
            } catch (_: IOException) {
            }
            part.writeBytes(bytes)
            assertEquals(whole, runBlocking { fresh.entryOrThrow(LibraryKit.id(1)) })
        }
        // A part whose saved copy changed and no longer names the file (it opens, for its own name): nothing is handed out either.
        val changed = index()
        runBlocking { changed.visit(allowMetered = false) }
        File(root, "x/" + LibraryKit.name(2)).writeBytes(LibraryBucket.sealed(rig, LibraryKit.name(2), LibraryKit.plain(2, listOf(LibraryKit.entry(9)))))
        try {
            runBlocking { changed.entryOrThrow(LibraryKit.id(1)) }
            fail("a part that no longer names the file: nothing may be handed out")
        } catch (_: IOException) {
        }
        try {
            runBlocking { index().entryOrThrow(LibraryKit.id(1)) }
            fail("no list read yet: nothing is decided")
        } catch (_: IOException) {
        }
    }

    @Test
    fun aSessionClosedAfterTheListWasReadIsTheRunsStopNeverMissing() {
        fill()
        val list = LibraryRestoreList(index(), allowMetered = false)
        assertEquals("IMG_1.jpg", list.entry(LibraryKit.id(1))!!.name)
        reader.close()
        try {
            list.entry(LibraryKit.id(4))
            fail("a look-up after the session closed must end as the stop")
        } catch (_: InterruptedIOException) {
        }
    }

    @Test
    fun aSelectionsLookUpsOpenEachSegmentOnce() {
        fill(4)
        val index = index()
        runBlocking { index.visit(allowMetered = false) }
        val before = CoreKit.segmentsParsed(index)
        runBlocking { for (n in 1..12) assertEquals("IMG_$n.jpg", index.entry(LibraryKit.id(n))!!.name) }
        assertEquals("12 names from 4 segments", 4, CoreKit.segmentsParsed(index) - before)
        // A new list is a new snapshot: what was parsed for the old one is not used for it.
        runBlocking { index.visit(allowMetered = false) }
        runBlocking { index.entry(LibraryKit.id(1)) }
        assertEquals(5, CoreKit.segmentsParsed(index) - before)
    }
}
