package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.backup.cloud.CloudCode
import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CloudRepo
import com.markfoundry.gallery.backup.cloud.CloudRig
import com.markfoundry.gallery.backup.cloud.CloudSeal
import com.markfoundry.gallery.backup.cloud.CloudWhy
import com.markfoundry.gallery.backup.cloud.library.ChunkSourceException
import com.markfoundry.gallery.backup.cloud.library.CloudOriginals
import com.markfoundry.gallery.backup.cloud.library.CloudReader
import com.markfoundry.gallery.backup.cloud.library.LibraryBucket
import com.markfoundry.gallery.backup.cloud.library.LibraryIndex
import com.markfoundry.gallery.backup.cloud.library.LibraryKit
import com.markfoundry.gallery.backup.cloud.library.LibraryState
import com.markfoundry.gallery.backup.cloud.library.Link
import com.markfoundry.gallery.backup.cloud.library.OpenResult
import com.markfoundry.gallery.backup.cloud.library.OpenWhy
import com.markfoundry.gallery.backup.cloud.library.PhonePlace
import com.markfoundry.gallery.backup.cloud.library.SegmentCache
import com.markfoundry.gallery.backup.cloud.library.SessionPhone
import com.markfoundry.gallery.backup.cloud.library.ThumbResult
import com.markfoundry.gallery.backup.cloud.library.ThumbStore
import com.markfoundry.gallery.backup.cloud.restore.FakeRestorePhone
import com.markfoundry.gallery.backup.cloud.restore.LocalMatch
import com.markfoundry.gallery.net.FakeS3Server.Fault
import com.markfoundry.gallery.net.FakeS3Server.Stored
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The real Cloud library behind the screens (design 3.1 to 3.4) over a fake bucket: the state of a visit (the saved list at once, then the bucket's
 * parts; offline, mobile data, a bucket that did not answer, a refusal), the mobile-data tap (once a visit for the list and thumbnails, never for an
 * original), the "on this phone" marks, the session's life (closed when no screen of the visit is on), names on demand and Clear saved copies.
 */
class BucketLibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val dir by lazy { tmp.newFolder() }
    private val scopes = CopyOnWriteArrayList<CoroutineScope>()

    @After
    fun stop() {
        for (s in scopes) s.cancel()
        rig.close()
    }

    /** The phone's parts of a visit, over the rig: a reader per session (closed with its scope), the caches in a folder of the test's own. */
    private inner class Parts(
        @Volatile var link: Link = Link.UNMETERED,
        @Volatile var refuse: CloudWhy? = null,
        @Volatile var phone: FakeRestorePhone? = null,
        val onPhone: Map<String, String> = emptyMap(),
        /** The phone's own files by object id, as the engine's LocalCopies answers them; every question is recorded. */
        val copies: Map<String, String> = emptyMap(),
        /** The look at the phone for the marks comes back only once this is complete (a slow phone). */
        val holdMatch: CompletableDeferred<Unit>? = null,
        /** Every question to the phone's files blocks until this opens, as the engine's does while its first look runs (a slow phone). */
        val slowPhone: java.util.concurrent.CountDownLatch? = null,
        /** The session's first look at the phone throws this (a failure no one foresaw). */
        val warmThrows: Throwable? = null,
    ) : LibraryParts {
        val readers = CopyOnWriteArrayList<CloudReader>()
        val asked = CopyOnWriteArrayList<String>()
        val dates = CopyOnWriteArrayList<(String) -> Long?>()
        @Volatile var clearedCopies = 0
        private val local = com.markfoundry.gallery.backup.cloud.library.LocalCopies { id ->
            if (id == BucketLibrary.WARM_ID) warmThrows?.let { throw it }
            slowPhone?.await()
            asked += id
            copies[id]
        }

        override fun open(scope: CoroutineScope): LibraryOpen {
            refuse?.let { return LibraryOpen.Cannot(it) }
            val r = rig.reader(link = { link })
            r.closeWith(scope.coroutineContext.job)
            readers += r
            return LibraryOpen.Ready(r)
        }

        override fun index(reader: CloudReader) = LibraryIndex(reader, SegmentCache(File(dir, SegmentCache.ROOT), reader.stamp) { FREE }, privateFolder = { it == "Private/" })

        override fun thumbs(reader: CloudReader, takenOf: (String) -> Long?): ThumbStore {
            dates += takenOf
            return ThumbStore(reader, File(dir, ThumbStore.DIR), freeBytes = { FREE }, takenOf = takenOf, phone = local)
        }

        override fun originals(reader: CloudReader, sizeOf: (String) -> Long?) = CloudOriginals(reader, File(dir, "cloud-open"), sizeOf, { FREE }, phone = local)

        /** Tier B: the id a backup would give a library file now, here by name. */
        override suspend fun match(reader: CloudReader): LocalMatch? {
            holdMatch?.await()
            return phone?.let { p -> SessionPhone({ p }, { emptyMap() }, { s -> onPhone[s.name] ?: "none" }, { "" }).match() }
        }

        override fun forgetSaved() {
            File(dir, SegmentCache.ROOT).deleteRecursively()
            ThumbStore.forget(File(dir, ThumbStore.DIR))
        }

        override fun clearSavedCopies() {
            clearedCopies++
        }
    }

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
        rig.server.objects["t/$id"] = Stored(CloudSeal.seal(rig.master, CloudFormat.KIND_THUMB, CloudKeys.fromHex(id)!!, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), n.toByte())), emptyMap())
    }

    /** The state a read ends in; [after]: a state that is still the one before this read does not count. */
    private fun settled(library: BucketLibrary, after: LibraryState? = null, ms: Long = 15_000): LibraryState {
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
    fun aFirstVisitReadsTheBucketAndIsReadyWithTheFilesOnThisPhoneMarked() {
        fill()
        val phone = FakeRestorePhone().apply { add("IMG_2.jpg", ByteArray(1002)) }
        val library = BucketLibrary(Parts(phone = phone, onPhone = mapOf("IMG_2.jpg" to LibraryKit.id(2))))
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        val s = ready(settled(library))
        assertTrue(s.fresh)
        assertEquals(9, s.rows.size)
        assertTrue(s.health.complete)
        val marked = (0 until s.rows.size).filter(s.rows::onPhone).map(s.rows::id)
        assertEquals("tier B marks the one file the phone has", listOf(LibraryKit.id(2)), marked)
        assertTrue("a private folder now blurs its tiles", s.rows.isPrivate(s.rows.indexOf(LibraryKit.id(4))))
        assertEquals("browse writes nothing, ever", emptyList<Any>(), writes())
    }

    /**
     * docs/CLOUD_BACKUP.md 13.10: a visit draws the saved list (or a first visit the list's parts) before the look at the phone is back. A tile of a
     * file on this phone then asks the phone first and the bucket nothing; one that is not on it asks the phone, then the bucket; once the marks are
     * known, each says so.
     */
    @Test
    fun aTileOfAFileOnThisPhoneAsksTheBucketNothingWhileTheMarksAreStillComing() {
        fill()
        for (n in 1..9) thumb(n)
        val first = BucketLibrary(Parts())
        first.screenStarted()
        first.read(scope(), allowMetered = false)
        ready(settled(first))
        first.end()
        val held = CompletableDeferred<Unit>()
        val here = "content://media/external/images/media/2"
        val phone = FakeRestorePhone().apply { add("IMG_2.jpg", ByteArray(1002)) }
        val library = BucketLibrary(Parts(phone = phone, onPhone = mapOf("IMG_2.jpg" to LibraryKit.id(2)), copies = mapOf(LibraryKit.id(2) to here), holdMatch = held))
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

    /** A first visit draws the list's parts as they come: those too are not known yet while the look at the phone is out, and a file on it asks the bucket nothing. */
    @Test
    fun aFirstVisitsPartsAreDrawnWithTheMarksNotKnownYet() {
        fill(6)
        val held = CompletableDeferred<Unit>()
        val copies = (1..18).filter { it % 2 == 1 }.associate { LibraryKit.id(it) to "content://media/external/images/media/$it" }
        val library = BucketLibrary(Parts(phone = FakeRestorePhone(), copies = copies, holdMatch = held))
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

    /** A slow first look at the phone holds a tile whose row is not known yet only for its time limit, and holds no thread while it waits. */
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
            val library = BucketLibrary(Parts(slowPhone = slow))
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

    /**
     * Review of 29 Dec: a first look at the phone that fails leaves the list's marks not known (not "none is on this phone"), so a tile of a file on
     * the phone still asks the phone and the bucket nothing; once the phone answers, the next read marks it.
     */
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
        val first = BucketLibrary(parts)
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
        val second = BucketLibrary(parts)
        second.screenStarted()
        second.read(scope(), allowMetered = false)
        val again = ready(settled(second))
        assertEquals(true, CloudThumbs.phoneOf(again.rows, again.rows.indexOf(LibraryKit.id(2))))
        assertEquals(false, CloudThumbs.phoneOf(again.rows, again.rows.indexOf(LibraryKit.id(3))))
    }

    /** Review of 29 Dec: whatever the first look at the phone throws, the session goes on (its job is not cancelled, its reader not closed). */
    @Test
    fun aFirstLookThatThrowsAnythingDoesNotEndTheSession() {
        fill()
        val parts = Parts(warmThrows = IllegalStateException("unforeseen"))
        val library = BucketLibrary(parts)
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        ready(settled(library))
        Thread.sleep(200)
        assertEquals("one session", 1, parts.readers.size)
        assertFalse("still open", parts.readers.single().closed)
        assertNotNull(runBlocking { library.details(LibraryKit.id(1)) })
        assertEquals(1, parts.readers.size)
    }

    @Test
    fun aPhoneThatCannotBeAskedMarksNothingAndIsAskedOnce() {
        fill()
        val phone = object : FakeRestorePhone() {
            var asked = 0

            override fun library(): List<com.markfoundry.gallery.domain.BackupSource> {
                asked++
                return super.library()
            }
        }.apply { libraryFails = true }
        val library = BucketLibrary(Parts(phone = phone))
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        val s = ready(settled(library))
        assertTrue((0 until s.rows.size).none(s.rows::onPhone))
        assertEquals("a library that cannot be read is asked once, not once per row", 1, phone.asked)
    }

    @Test
    fun aPhoneThatCouldNotBeAskedForTheListIsAskedAgainWhenInfoOpens() {
        fill()
        val phone = FakeRestorePhone().apply {
            add("IMG_2.jpg", ByteArray(1002))
            libraryFails = true
        }
        val library = BucketLibrary(Parts(phone = phone, onPhone = mapOf("IMG_2.jpg" to LibraryKit.id(2))))
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        ready(settled(library))
        // Access to photos was given back since the list was read.
        phone.libraryFails = false
        assertEquals(PhonePlace.Here("DCIM/Camera/"), runBlocking { library.phonePlace(LibraryKit.id(2)) })
    }

    /** Info asks the phone as it is now: a file restored after the list was read is "on this phone" in Info at once, not at the next read. */
    @Test
    fun infoFindsAFileRestoredAfterTheListWasRead() {
        fill()
        val phone = FakeRestorePhone()
        val library = BucketLibrary(Parts(phone = phone, onPhone = mapOf("IMG_2.jpg" to LibraryKit.id(2))))
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        val s = ready(settled(library))
        assertFalse(s.rows.onPhone(s.rows.indexOf(LibraryKit.id(2))))
        assertEquals(PhonePlace.NotFound, runBlocking { library.phonePlace(LibraryKit.id(2)) })
        // Restored meanwhile.
        phone.add("IMG_2.jpg", ByteArray(1002))
        assertEquals(PhonePlace.Here("DCIM/Camera/"), runBlocking { library.phonePlace(LibraryKit.id(2)) })
    }

    @Test
    fun aSecondVisitShowsTheSavedListAtOnceThenChecksTheBucket() {
        fill()
        val parts = Parts()
        val first = BucketLibrary(parts)
        first.screenStarted()
        first.read(scope(), allowMetered = false)
        ready(settled(first))
        first.end()
        fill(4)
        val second = BucketLibrary(parts)
        second.screenStarted()
        val seenAtListing = CopyOnWriteArrayList<LibraryState>()
        rig.server.onRequest = { r -> if (r.method == "GET" && r.key.isEmpty() && r.param("list-type") == "2") seenAtListing += second.state.value }
        second.read(scope(), allowMetered = false)
        val s = ready(settled(second))
        val checking = seenAtListing.single() as LibraryState.Reading
        assertEquals("the saved list shows while the bucket is asked", 9, checking.rows!!.size)
        assertTrue("and says when it was saved (\"Checking for new items\")", checking.savedAtMs > 0)
        assertEquals("the new part merged in", 12, s.rows.size)
    }

    @Test
    fun offlineShowsTheSavedListAndAsksNothing() {
        fill()
        val parts = Parts()
        val first = BucketLibrary(parts)
        first.screenStarted()
        first.read(scope(), allowMetered = false)
        val saved = ready(settled(first))
        first.end()
        parts.link = Link.NONE
        val before = requests()
        val second = BucketLibrary(parts)
        second.screenStarted()
        second.read(scope(), allowMetered = false)
        val s = settled(second) as LibraryState.Offline
        assertEquals(9, s.rows!!.size)
        assertEquals(saved.savedAtMs, s.savedAtMs)
        assertEquals("no request offline", before, requests())
        // No saved list at all: nothing to show.
        File(dir, SegmentCache.ROOT).deleteRecursively()
        val third = BucketLibrary(parts)
        third.screenStarted()
        third.read(scope(), allowMetered = false)
        assertNull((settled(third) as LibraryState.Offline).rows)
    }

    @Test
    fun aBucketThatDoesNotAnswerIsTryAgainWithTheSavedListAndARefusalShowsNothing() {
        fill()
        val parts = Parts()
        val first = BucketLibrary(parts)
        first.screenStarted()
        first.read(scope(), allowMetered = false)
        ready(settled(first))
        first.end()
        rig.server.inject(10, Fault.Status(503)) { it.method == "GET" && it.key.isEmpty() && it.param("list-type") == "2" }
        val second = BucketLibrary(parts)
        second.screenStarted()
        second.read(scope(), allowMetered = false)
        val unreachable = settled(second) as LibraryState.Refused
        assertEquals(CloudWhy.NO_CONNECTION, unreachable.why)
        assertEquals("what is saved shows meanwhile", 9, unreachable.rows!!.size)
        second.end()
        // A key object that does not open to this phone's key: a different backup, and nothing of the list.
        rig.server.objects["k"] = Stored(CloudRepo.wrapMaster(CloudCode.generate(), CloudRepo.newMaster()), emptyMap())
        val third = BucketLibrary(parts)
        third.screenStarted()
        third.read(scope(), allowMetered = false)
        val refused = settled(third) as LibraryState.Refused
        assertEquals(CloudWhy.WRONG_CODE, refused.why)
        assertNull(refused.rows)
    }

    @Test
    fun noSessionIsRefusedWithItsReason() {
        val library = BucketLibrary(Parts(refuse = CloudWhy.NOT_ALLOWED))
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        assertEquals(LibraryState.Refused(CloudWhy.NOT_ALLOWED), settled(library))
        assertEquals("nothing is asked of a bucket the consent does not allow", 0, requests())
        runBlocking {
            assertEquals(ThumbResult.Unavailable(OpenWhy.REFUSED, CloudWhy.NOT_ALLOWED), library.thumbs.jpeg(LibraryKit.id(1), allowMetered = true))
            assertNull(library.details(LibraryKit.id(1)))
        }
    }

    // ------------------------------------------------------------------------------------------------------------- mobile data

    @Test
    fun onMobileDataNothingIsFetchedUntilTheTapWhichHoldsForTheVisitsListAndThumbnailsButNeverForAnOriginal() {
        fill()
        for (n in 1..9) thumb(n)
        val parts = Parts(link = Link.METERED)
        val library = BucketLibrary(parts)
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        assertTrue(settled(library) is LibraryState.NeedsMeteredOk)
        runBlocking { assertEquals(ThumbResult.Unavailable(OpenWhy.NEEDS_METERED), library.thumbs.jpeg(LibraryKit.id(1), allowMetered = false)) }
        assertEquals("nothing at all is asked of the bucket before the tap", 0, requests())

        // "Use mobile data this time".
        val asked = library.state.value
        library.read(scope(), allowMetered = true)
        ready(settled(library, after = asked))
        // The library screen comes back from the viewer: its own flag starts again, the visit's tap still holds.
        library.read(scope(), allowMetered = false)
        assertTrue(settled(library) is LibraryState.Ready)
        runBlocking { assertTrue("the tap holds for the thumbnails", library.thumbs.jpeg(LibraryKit.id(2), allowMetered = false) is ThumbResult.Jpeg) }
        // An original asks for its own tap: a photo or a video of the list is not fetched on the visit's.
        val photo = runBlocking { library.originals.photo(LibraryKit.id(3), allowMetered = false) { _, _ -> } }
        assertEquals(OpenResult.Failed(OpenWhy.NEEDS_METERED), photo)
        val video = library.originals.video(LibraryKit.id(3), allowMetered = false)
        val e = runCatching { video.source.open() }.exceptionOrNull() as ChunkSourceException
        assertEquals(OpenWhy.NEEDS_METERED, e.why)
        video.close()
        assertEquals("no original was asked for", 0, rig.server.requests("GET", "o/").size)

        // A new visit asks again.
        library.end()
        val next = BucketLibrary(parts)
        next.screenStarted()
        next.read(scope(), allowMetered = false)
        assertTrue(settled(next) is LibraryState.NeedsMeteredOk)
    }

    // ------------------------------------------------------------------------------------------------------------- the session

    @Test
    fun theSessionClosesWhenNoScreenOfTheVisitIsOnAndANewOneReadsNamesFromTheSavedList() {
        fill()
        val parts = Parts()
        val library = BucketLibrary(parts)
        library.screenStarted() // the library
        library.read(scope(), allowMetered = false)
        ready(settled(library))
        library.screenStarted() // the viewer, over it
        library.screenStopped() // the library goes under
        assertFalse("the viewer keeps the session", parts.readers.single().closed)
        library.screenStopped() // the app went to the background
        assertTrue("no screen on: every request ends, the keys are wiped", parts.readers.single().closed)
        library.screenStarted()
        val e = runBlocking { library.details(LibraryKit.id(5)) }
        assertEquals(2, parts.readers.size)
        assertEquals("IMG_5.jpg", e!!.name)
        assertEquals("Private/", e.folder)
        library.end()
        assertTrue(parts.readers.all { it.closed })
        assertNull("nothing of an ended visit runs on", runBlocking { library.details(LibraryKit.id(5)) })
    }

    /**
     * Nothing opens a session behind a screen that went off (a video's player loading ahead, a thumbnail or Info that comes late): no keys are loaded
     * and nothing is asked of the bucket, and each is told CLOSED, which the screens say nothing for. The screen coming back opens one again.
     */
    @Test
    fun noNewSessionOpensWhileNoScreenOfTheVisitIsOn() {
        fill()
        thumb(1)
        val parts = Parts()
        val library = BucketLibrary(parts)
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        ready(settled(library))
        val video = library.originals.video(LibraryKit.id(3), allowMetered = false)
        library.screenStopped() // the screen went off, with the video still bound to the player
        assertTrue(parts.readers.single().closed)
        val asked = requests()
        val e = runCatching { video.source.open() }.exceptionOrNull() as ChunkSourceException
        assertEquals("nothing to say: the screen is off", OpenWhy.CLOSED, e.why)
        runBlocking {
            assertEquals(ThumbResult.Unavailable(OpenWhy.CLOSED), library.thumbs.jpeg(LibraryKit.id(1), allowMetered = false))
            assertEquals(OpenResult.Failed(OpenWhy.CLOSED), library.originals.photo(LibraryKit.id(2), allowMetered = false) { _, _ -> })
            assertNull(library.details(LibraryKit.id(2)))
        }
        assertEquals("no session was opened and no key loaded", 1, parts.readers.size)
        assertEquals("nothing was asked of the bucket", asked, requests())
        assertTrue("what was shown stays", library.state.value is LibraryState.Ready)
        library.screenStarted()
        runBlocking { assertTrue("the screen is back: a new session at the next need", library.thumbs.jpeg(LibraryKit.id(1), allowMetered = false) is ThumbResult.Jpeg) }
        assertEquals(2, parts.readers.size)
        video.close()
    }

    @Test
    fun aViewerBeforeAnyListOfThisProcessKnowsTheSizesFromTheSavedList() {
        fill()
        val parts = Parts()
        BucketLibrary(parts).apply {
            screenStarted()
            read(scope(), allowMetered = false)
            ready(settled(this))
            end()
        }
        // The process ended with the viewer on top: a new visit, nothing read yet, the photo asked for at once.
        parts.link = Link.METERED
        val library = BucketLibrary(parts)
        library.screenStarted()
        assertEquals(LibraryState.Idle, library.state.value)
        val photo = runBlocking { library.originals.photo(LibraryKit.id(7), allowMetered = false) { _, _ -> } }
        assertEquals("known from the saved list, so it asks for mobile data rather than saying it is not in the bucket", OpenResult.Failed(OpenWhy.NEEDS_METERED), photo)
        assertEquals(PhonePlace.NotChecked, runBlocking { library.phonePlace(LibraryKit.id(7)) })
    }

    @Test
    fun aListCheckedAMomentAgoIsNotListedAgainWhenAScreenComesBack() {
        fill()
        var clock = 1_000_000L
        val library = BucketLibrary(Parts()) { clock }
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        ready(settled(library))
        val lists = LibraryBucket.lists(rig).size
        library.read(scope(), allowMetered = false)
        Thread.sleep(200)
        assertEquals(lists, LibraryBucket.lists(rig).size)
        clock += BucketLibrary.RECHECK_MS + 1
        library.read(scope(), allowMetered = false)
        val end = System.currentTimeMillis() + 10_000
        while (LibraryBucket.lists(rig).size == lists && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals(lists + 1, LibraryBucket.lists(rig).size)
    }

    @Test
    fun clearSavedCopiesForgetsTheListAndTheThumbnailsAndTheNextReadFetchesEverything() {
        fill()
        thumb(1)
        val parts = Parts()
        val library = BucketLibrary(parts)
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        ready(settled(library))
        runBlocking { assertTrue(library.thumbs.jpeg(LibraryKit.id(1), allowMetered = false) is ThumbResult.Jpeg) }
        val gets = LibraryBucket.segmentGets(rig).size
        runBlocking { library.clearSaved() }
        assertEquals(LibraryState.Idle, library.state.value)
        assertEquals("the copies of what was opened go too", 1, parts.clearedCopies)
        assertTrue(File(dir, SegmentCache.ROOT + "/x").listFiles().isNullOrEmpty())
        assertTrue(File(dir, ThumbStore.DIR).walkTopDown().none { it.isFile })
        library.read(scope(), allowMetered = false)
        ready(settled(library))
        assertEquals(gets + 3, LibraryBucket.segmentGets(rig).size)
    }

    /** Review of 28 Dec, saved copies: with no session (the bucket cannot be used now) Clear saved copies clears the copies of what was opened too. */
    @Test
    fun clearSavedCopiesWithNoSessionClearsTheCopiesOfWhatWasOpened() {
        val parts = Parts(refuse = CloudWhy.NO_SECRETS)
        val library = BucketLibrary(parts)
        library.screenStarted()
        runBlocking { library.clearSaved() }
        assertEquals(1, parts.clearedCopies)
    }

    /**
     * Saved copies (docs/CLOUD_BACKUP.md 13.9): the screens ask the phone's own file through the visit, for a tile and for a page; the session's first
     * question (the whole library and the ledger) is asked when it opens, off the main thread, before any tile; the thumbnails get the list's dates.
     */
    @Test
    fun theVisitAsksThePhonesOwnFileWarmsTheFirstQuestionAndPassesTheDates() {
        fill()
        val parts = Parts(copies = mapOf(LibraryKit.id(2) to "content://media/external/images/media/2"))
        val library = BucketLibrary(parts)
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        val s = ready(settled(library))
        val end = System.currentTimeMillis() + 5_000
        while (parts.asked.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals("warmed when the session opened, with no tile asked", listOf(BucketLibrary.WARM_ID), parts.asked.toList())
        runBlocking {
            assertEquals("content://media/external/images/media/2", library.thumbs.onPhone(LibraryKit.id(2)))
            assertEquals("content://media/external/images/media/2", library.originals.onPhone(LibraryKit.id(2)))
            assertNull(library.thumbs.onPhone(LibraryKit.id(3)))
        }
        val takenOf = parts.dates.single()
        val row = s.rows.indexOf(LibraryKit.id(3))
        assertEquals(s.rows.takenMs(row), takenOf(LibraryKit.id(3)))
        assertNull("an id the list does not name", takenOf(LibraryKit.id(99)))
        library.screenStopped()
        runBlocking { assertNull("no screen on: no session is opened to ask", library.thumbs.onPhone(LibraryKit.id(2))) }
    }

    @Test
    fun namesAreReadWhenAsked() {
        fill()
        val library = BucketLibrary(Parts())
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        ready(settled(library))
        runBlocking {
            for (n in 1..9) assertEquals("IMG_$n.jpg", library.details(LibraryKit.id(n))!!.name)
            assertNull(library.details(LibraryKit.id(99)))
            assertTrue(library.olderCopies(LibraryKit.id(1)).isEmpty())
        }
    }
}

private const val FREE = 1L shl 40
