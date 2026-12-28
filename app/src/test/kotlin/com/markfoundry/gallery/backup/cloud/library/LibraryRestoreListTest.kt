package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.backup.cloud.CloudRig
import com.markfoundry.gallery.net.FakeS3Server.Fault
import com.markfoundry.gallery.net.FakeS3Server.Stored
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The restore's list (`RestoreWiring.list`) over the library's index, and the index's names on demand: a run is told "missing" only by a list read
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
        for (k in 1..segments) LibraryKit.put(rig, LibraryKit.name(k), k, (0 until 3).map { j -> LibraryKit.entry((k - 1) * 3 + j + 1) })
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
        assertEquals("the bucket's list is read once a run", 1, LibraryKit.lists(rig).size)
        assertTrue(LibraryKit.writes(rig).isEmpty())
    }

    @Test
    fun aListWithAPartThatDoesNotOpenNeverSaysMissing() {
        fill()
        rig.server.objects["x/" + LibraryKit.name(2)] = Stored(ByteArray(64) { 7 }, emptyMap())
        val list = LibraryRestoreList(index(), allowMetered = false)
        assertEquals("IMG_1.jpg", list.entry(LibraryKit.id(1))!!.name)
        missingIsNotDecided(list, LibraryKit.id(4))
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
    fun aSelectionsLookUpsOpenEachSegmentOnce() {
        fill(4)
        val index = index()
        runBlocking { index.visit(allowMetered = false) }
        val before = index.segmentsParsed
        runBlocking { for (n in 1..12) assertEquals("IMG_$n.jpg", index.entry(LibraryKit.id(n))!!.name) }
        assertEquals("12 names from 4 segments", 4, index.segmentsParsed - before)
        // A new list is a new snapshot: what was parsed for the old one is not used for it.
        runBlocking { index.visit(allowMetered = false) }
        runBlocking { index.entry(LibraryKit.id(1)) }
        assertEquals(5, index.segmentsParsed - before)
    }
}
