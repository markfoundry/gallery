@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryBucket
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryKit
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryVisit
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.VisitParts
import com.markfoundry.sealedbucket.backup.cloud.restore.FakeRestorePhone
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
 * The tiles of the real Cloud library ([LibraryVisit]) over a fake bucket, through the app's tile code (`CloudThumbs`): while the "on this phone" marks
 * are still coming or could not be had, a tile of a file on this phone asks the phone first and the bucket nothing, and a slow look holds a tile only
 * a while. The visit's other cases are `LibraryVisitTest` in :cloudcore-jdk (moved from BucketLibraryTest with these four).
 */
class LibraryVisitTilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val dir by lazy { tmp.newFolder() }
    private val scopes = CopyOnWriteArrayList<CoroutineScope>()

    @After
    fun stop() {
        for (s in scopes) s.cancel()
        rig.close()
    }

    /** The phone's parts of a visit over the rig ([VisitParts]), with the caches in the test's own folder. */
    @Suppress("FunctionName")
    private fun Parts(
        link: Link = Link.UNMETERED,
        refuse: CloudWhy? = null,
        phone: FakeRestorePhone? = null,
        onPhone: Map<String, String> = emptyMap(),
        copies: Map<String, String> = emptyMap(),
        holdMatch: CompletableDeferred<Unit>? = null,
        slowPhone: java.util.concurrent.CountDownLatch? = null,
        warmThrows: Throwable? = null,
    ) = VisitParts(rig, dir, link, refuse, phone, onPhone, copies, holdMatch, slowPhone, warmThrows)

    private fun scope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }

    /** [segments] segments of 3 files each; files 4 and 5 sit in a private folder. */
    private fun fill(segments: Int = 3) {
        for (k in 1..segments) {
            LibraryBucket.put(rig, LibraryKit.name(k), k, (0 until 3).map { j ->
                val n = (k - 1) * 3 + j + 1
                LibraryKit.entry(n, folder = if (n in 4..5) "Private/" else "DCIM/Camera/")
            })
        }
    }

    private fun thumb(n: Int) {
        val id = LibraryKit.id(n)
        rig.server.objects["t/$id"] = Stored(rig.sealThumb(id, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), n.toByte())), emptyMap())
    }

    /** The state a read ends in; [after]: a state that is still the one before this read does not count. */
    private fun settled(library: LibraryVisit, after: LibraryState? = null, ms: Long = 15_000): LibraryState {
        val end = System.currentTimeMillis() + ms
        while (true) {
            val s = library.state.value
            if (s !is LibraryState.Idle && s !is LibraryState.Reading && s !== after) return s
            if (System.currentTimeMillis() > end) fail("the visit did not settle: ${s.javaClass.simpleName}")
            Thread.sleep(10)
        }
    }

    private fun ready(s: LibraryState) = s as? LibraryState.Ready ?: throw AssertionError("not ready: $s")

    private fun requests() = rig.server.requests.size

    private fun writes() = LibraryBucket.writes(rig)

    // ------------------------------------------------------------------------------------------------------------- state

    @Test
    fun aTileOfAFileOnThisPhoneAsksTheBucketNothingWhileTheMarksAreStillComing() {
        fill()
        for (n in 1..9) thumb(n)
        val first = LibraryVisit(Parts())
        first.screenStarted()
        first.read(scope(), allowMetered = false)
        ready(settled(first))
        first.end()
        val held = CompletableDeferred<Unit>()
        val here = "content://media/external/images/media/2"
        val phone = FakeRestorePhone().apply { add("IMG_2.jpg", ByteArray(1002)) }
        val library = LibraryVisit(Parts(phone = phone, onPhone = mapOf("IMG_2.jpg" to LibraryKit.id(2)), copies = mapOf(LibraryKit.id(2) to here), holdMatch = held))
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        val end = System.currentTimeMillis() + 15_000
        var rows = (library.state.value as? LibraryState.Reading)?.rows
        while (rows == null || rows.size < 9) {
            if (System.currentTimeMillis() > end) fail("the saved list was not drawn")
            Thread.sleep(10)
            rows = (library.state.value as? LibraryState.Reading)?.rows
        }
        val two = rows.indexOf(LibraryKit.id(2))
        val three = rows.indexOf(LibraryKit.id(3))
        assertNull("not known yet", CloudThumbs.phoneOf(rows, two))
        fun tile(i: Int) = CloudThumb(rows.id(i), 64, rows.isPrivate(i), rows.isVideo(i), rows.hasThumb(i), 0, 0, phone = CloudThumbs.phoneOf(rows, i))
        val gate = LaneGate(4)
        val before = rig.server.requests("GET", "t/").size
        assertEquals(TileAnswer.Phone(here), runBlocking { CloudThumbs.answer(tile(two), gate, { true }, library.thumbs, false) })
        assertEquals("the file on this phone asked the bucket nothing", before, rig.server.requests("GET", "t/").size)
        assertTrue(runBlocking { CloudThumbs.answer(tile(three), gate, { true }, library.thumbs, false) } is TileAnswer.Bucket)
        assertEquals("the one that is not on it asked the bucket once", before + 1, rig.server.requests("GET", "t/").size)
        held.complete(Unit)
        val s = ready(settled(library))
        assertEquals(true, CloudThumbs.phoneOf(s.rows, s.rows.indexOf(LibraryKit.id(2))))
        assertEquals(false, CloudThumbs.phoneOf(s.rows, s.rows.indexOf(LibraryKit.id(3))))
    }

    @Test
    fun aFirstVisitsPartsAreDrawnWithTheMarksNotKnownYet() {
        fill(6)
        val held = CompletableDeferred<Unit>()
        val copies = (1..18).filter { it % 2 == 1 }.associate { LibraryKit.id(it) to "content://media/external/images/media/$it" }
        val library = LibraryVisit(Parts(phone = FakeRestorePhone(), copies = copies, holdMatch = held))
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        val end = System.currentTimeMillis() + 15_000
        var rows = (library.state.value as? LibraryState.Reading)?.rows
        while (rows == null || rows.size == 0) {
            if (System.currentTimeMillis() > end) fail("no part was drawn")
            Thread.sleep(10)
            rows = (library.state.value as? LibraryState.Reading)?.rows
        }
        for (i in 0 until rows.size) assertNull("row $i", CloudThumbs.phoneOf(rows, i))
        val here = (0 until rows.size).first { copies.containsKey(rows.id(it)) }
        val tile = CloudThumb(rows.id(here), 64, rows.isPrivate(here), rows.isVideo(here), rows.hasThumb(here), 0, 0, phone = CloudThumbs.phoneOf(rows, here))
        val before = rig.server.requests("GET", "t/").size
        assertEquals(TileAnswer.Phone(copies.getValue(rows.id(here))), runBlocking { CloudThumbs.answer(tile, LaneGate(4), { true }, library.thumbs, false) })
        assertEquals(before, rig.server.requests("GET", "t/").size)
        held.complete(Unit)
        ready(settled(library))
    }

    @Test
    fun aTileWaitsForASlowLookAtThePhoneOnlyAWhile() {
        fill()
        thumb(3)
        val slow = java.util.concurrent.CountDownLatch(1)
        // The look ends by itself after 5 s at the latest, so a tile that waited for all of it fails below instead of never ending.
        Thread {
            Thread.sleep(5_000)
            slow.countDown()
        }.apply { isDaemon = true }.start()
        try {
            val library = LibraryVisit(Parts(slowPhone = slow))
            library.screenStarted()
            library.read(scope(), allowMetered = false)
            val tile = CloudThumb(LibraryKit.id(3), 64, isPrivate = false, video = false, hasThumb = true, paper = 0, ink = 0, phone = null)
            val started = System.nanoTime()
            val answer = runBlocking { CloudThumbs.answer(tile, LaneGate(4), { true }, library.thumbs, false, waitMs = 200) }
            assertTrue("the bucket's thumbnail after the wait: $answer", answer is TileAnswer.Bucket)
            assertTrue("it did not wait for the look to end", System.nanoTime() - started < 3_000_000_000L)
        } finally {
            slow.countDown()
        }
    }

    @Test
    fun aFirstLookThatFailsLeavesTheMarksNotKnownUntilOneSucceeds() {
        fill()
        for (n in 1..9) thumb(n)
        val here = "content://media/external/images/media/2"
        val phone = FakeRestorePhone().apply {
            add("IMG_2.jpg", ByteArray(1002))
            libraryFails = true
        }
        val parts = Parts(phone = phone, onPhone = mapOf("IMG_2.jpg" to LibraryKit.id(2)), copies = mapOf(LibraryKit.id(2) to here))
        val first = LibraryVisit(parts)
        first.screenStarted()
        first.read(scope(), allowMetered = false)
        val s = ready(settled(first))
        val two = s.rows.indexOf(LibraryKit.id(2))
        assertNull("not known, not \"not on this phone\"", CloudThumbs.phoneOf(s.rows, two))
        assertFalse("and no row says it is on the phone", (0 until s.rows.size).any(s.rows::onPhone))
        val tile = CloudThumb(LibraryKit.id(2), 64, false, false, true, 0, 0, phone = CloudThumbs.phoneOf(s.rows, two))
        val before = rig.server.requests("GET", "t/").size
        assertEquals(TileAnswer.Phone(here), runBlocking { CloudThumbs.answer(tile, LaneGate(4), { true }, first.thumbs, false) })
        assertEquals("the bucket was asked nothing for it", before, rig.server.requests("GET", "t/").size)
        first.end()
        phone.libraryFails = false
        val second = LibraryVisit(parts)
        second.screenStarted()
        second.read(scope(), allowMetered = false)
        val again = ready(settled(second))
        assertEquals(true, CloudThumbs.phoneOf(again.rows, again.rows.indexOf(LibraryKit.id(2))))
        assertEquals(false, CloudThumbs.phoneOf(again.rows, again.rows.indexOf(LibraryKit.id(3))))
    }
}
