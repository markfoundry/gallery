package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.restore.FakeRestorePhone
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.io.File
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
class LibraryVisitTest {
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
            // A list that is shown while the bucket's objects are still compared with it ("Checking your library") has not settled yet.
            val comparing = s is LibraryState.Ready && s.health.objects == ObjectsCheck.CHECKING
            if (s !is LibraryState.Idle && s !is LibraryState.Reading && !comparing && s !== after) return s
            if (System.currentTimeMillis() > end) fail("the visit did not settle: ${s.javaClass.simpleName}")
            Thread.sleep(10)
        }
    }

    private fun ready(s: LibraryState) = s as? LibraryState.Ready ?: throw AssertionError("not ready: $s")

    private fun requests() = rig.server.requests.size

    private fun writes() = LibraryBucket.writes(rig)

    // ------------------------------------------------------------------------------------------------------------- state

    @Test
    fun theSavedThumbnailOfADeletedItemGoesOnceItsHoldIsOverAndStaysWhileItIsHeld() {
        fill(1)
        (1..3).forEach(::thumb)
        fun kept(n: Int) = dir.walkTopDown().any { it.isFile && it.name == LibraryKit.id(n) }
        val first = LibraryVisit(Parts())
        first.screenStarted()
        first.read(scope(), allowMetered = false)
        ready(settled(first))
        runBlocking { (1..3).forEach { assertTrue(first.thumbs.jpeg(LibraryKit.id(it), allowMetered = false) is ThumbResult.Jpeg) } }
        assertEquals(listOf(true, true, true), (1..3).map(::kept))
        first.screenStopped()
        // Item 1 is deleted and its purge time has come; item 2 is deleted and held; item 3 is live.
        val lines = listOf("""{"seg":1,"seq":2,"replaces":[]}""", rig.tombstone(LibraryKit.id(1), 1_000, 1_000), rig.tombstone(LibraryKit.id(2), 1_000, Long.MAX_VALUE))
        LibraryBucket.put(rig, LibraryKit.name(2), lines.joinToString("\n").toByteArray())
        val next = LibraryVisit(Parts())
        next.screenStarted()
        next.read(scope(), allowMetered = false)
        assertEquals("neither deleted item is a tile", listOf(LibraryKit.id(3)), ready(settled(next)).rows.let { r -> (0 until r.size).map(r::id) })
        assertEquals("due: gone from this phone; held: kept for the list of deleted items; live: kept", listOf(false, true, true), (1..3).map(::kept))
    }

    @Test
    fun aFirstVisitReadsTheBucketAndIsReadyWithTheFilesOnThisPhoneMarked() {
        fill()
        val phone = FakeRestorePhone().apply { add("IMG_2.jpg", ByteArray(1002)) }
        val library = LibraryVisit(Parts(phone = phone, onPhone = mapOf("IMG_2.jpg" to LibraryKit.id(2))))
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
    /** A first visit draws the list's parts as they come: those too are not known yet while the look at the phone is out, and a file on it asks the bucket nothing. */
    /** A slow first look at the phone holds a tile whose row is not known yet only for its time limit, and holds no thread while it waits. */
    /**
     * Review of 29 Dec: a first look at the phone that fails leaves the list's marks not known (not "none is on this phone"), so a tile of a file on
     * the phone still asks the phone and the bucket nothing; once the phone answers, the next read marks it.
     */
    /** Review of 29 Dec: whatever the first look at the phone throws, the session goes on (its job is not cancelled, its reader not closed). */
    @Test
    fun aFirstLookThatThrowsAnythingDoesNotEndTheSession() {
        fill()
        val parts = Parts(warmThrows = IllegalStateException("unforeseen"))
        val library = LibraryVisit(parts)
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

            override fun library(): List<com.markfoundry.sealedbucket.domain.BackupSource> {
                asked++
                return super.library()
            }
        }.apply { libraryFails = true }
        val library = LibraryVisit(Parts(phone = phone))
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
        val library = LibraryVisit(Parts(phone = phone, onPhone = mapOf("IMG_2.jpg" to LibraryKit.id(2))))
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
        val library = LibraryVisit(Parts(phone = phone, onPhone = mapOf("IMG_2.jpg" to LibraryKit.id(2))))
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
    fun aVisitShowsTheListAtOnceSaysItIsCheckingAndThenAddsTheFilesTheListDoesNotName() {
        fill()
        // Two files a run uploaded and never listed (it was killed before it stored a segment).
        val unlisted = (101..102).map { rig.putObject(LibraryKit.entry(it, sha = null)) }
        val library = LibraryVisit(Parts())
        library.screenStarted()
        val atObjects = CopyOnWriteArrayList<LibraryState>()
        rig.server.onRequest = { r -> if (r.method == "GET" && r.key.isEmpty() && r.param("prefix") == "o%2F") atObjects += library.state.value }
        library.read(scope(), allowMetered = false)
        val s = ready(settled(library))
        // While the bucket's objects were listed the grid was already there, and said so.
        val during = ready(atObjects.single())
        assertEquals("the list's own rows show before the look at the objects", 9, during.rows.size)
        assertEquals(ObjectsCheck.CHECKING, during.health.objects)
        assertFalse("never complete while the look goes on", during.health.complete)
        assertEquals(11, s.rows.size)
        assertTrue(unlisted.all { s.rows.indexOf(it) >= 0 })
        assertEquals(LibraryHealth(objects = ObjectsCheck.CHECKED, unlisted = 2), s.health)
        assertEquals("IMG_101.jpg", runBlocking { library.details(unlisted[0]) }!!.name)
        assertEquals("browse writes nothing, ever", emptyList<Any>(), writes())
    }

    @Test
    fun aComparisonTheScreenStopCutShortIsStartedAgainWhenTheScreenComesBackAtOnce() {
        fill()
        rig.putObject(LibraryKit.entry(101, sha = null))
        fun objectLists() = rig.server.requests.count { it.method == "GET" && it.key.isEmpty() && it.param("prefix") == "o%2F" }
        // The comparison is slow: the list is on the screen, "Checking your library", when the viewer opens over it and the app is left.
        rig.server.inject(1, com.markfoundry.sealedbucket.net.FakeS3Server.Fault.Slow(4_000)) { it.method == "GET" && it.key.isEmpty() && it.param("prefix") == "o%2F" }
        val library = LibraryVisit(Parts())
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        val end = System.currentTimeMillis() + 10_000
        while (objectLists() == 0) {
            if (System.currentTimeMillis() > end) fail("the comparison did not start")
            Thread.sleep(10)
        }
        assertEquals(ObjectsCheck.CHECKING, ready(library.state.value).health.objects)
        library.screenStopped()
        // Back within the minute: nothing compares any more, so "Checking" must not count as a list that was just checked.
        library.screenStarted()
        var s = library.state.value
        val until = System.currentTimeMillis() + 12_000
        while (System.currentTimeMillis() < until) {
            library.read(scope(), allowMetered = false)
            Thread.sleep(200)
            s = library.state.value
            if (s is LibraryState.Ready && s.health.objects != ObjectsCheck.CHECKING) break
        }
        assertEquals("the comparison ran again and ended", LibraryHealth(objects = ObjectsCheck.CHECKED, unlisted = 1), ready(s).health)
        assertEquals(10, ready(s).rows.size)
        assertTrue("the bucket's objects were listed again", objectLists() >= 2)
    }

    @Test
    fun aLookThatCouldNotBeFinishedIsNotCompleteAndTryAgainAsksAgainAtOnce() {
        fill()
        rig.putObject(LibraryKit.entry(101, sha = null))
        var broken = true
        rig.server.inject(100, com.markfoundry.sealedbucket.net.FakeS3Server.Fault.Status(503)) { broken && it.method == "GET" && it.key.isEmpty() && it.param("prefix") == "o%2F" }
        var clock = 1_000_000L
        val library = LibraryVisit(Parts()) { clock }
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        val partial = ready(settled(library))
        assertEquals(ObjectsCheck.PARTIAL, partial.health.objects)
        assertFalse(partial.health.complete)
        assertEquals(9, partial.rows.size)
        // Try again a moment later: a whole list would not be listed again so soon, this one is.
        broken = false
        clock += 1_000
        library.read(scope(), allowMetered = false)
        val whole = ready(settled(library, after = partial))
        assertTrue(whole.health.complete)
        assertEquals(10, whole.rows.size)
    }

    @Test
    fun aSecondVisitShowsTheSavedListAtOnceThenChecksTheBucket() {
        fill()
        val parts = Parts()
        val first = LibraryVisit(parts)
        first.screenStarted()
        first.read(scope(), allowMetered = false)
        ready(settled(first))
        first.end()
        fill(4)
        val second = LibraryVisit(parts)
        second.screenStarted()
        val seenAtListing = CopyOnWriteArrayList<LibraryState>()
        rig.server.onRequest = { r -> if (r.method == "GET" && r.key.isEmpty() && r.param("list-type") == "2" && r.param("prefix") == "x%2F") seenAtListing += second.state.value }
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
        val first = LibraryVisit(parts)
        first.screenStarted()
        first.read(scope(), allowMetered = false)
        val saved = ready(settled(first))
        first.end()
        parts.link = Link.NONE
        val before = requests()
        val second = LibraryVisit(parts)
        second.screenStarted()
        second.read(scope(), allowMetered = false)
        val s = settled(second) as LibraryState.Offline
        assertEquals(9, s.rows!!.size)
        assertEquals(saved.savedAtMs, s.savedAtMs)
        assertEquals("no request offline", before, requests())
        // No saved list at all: nothing to show.
        File(dir, SegmentCache.ROOT).deleteRecursively()
        val third = LibraryVisit(parts)
        third.screenStarted()
        third.read(scope(), allowMetered = false)
        assertNull((settled(third) as LibraryState.Offline).rows)
    }

    @Test
    fun aBucketThatDoesNotAnswerIsTryAgainWithTheSavedListAndARefusalShowsNothing() {
        fill()
        val parts = Parts()
        val first = LibraryVisit(parts)
        first.screenStarted()
        first.read(scope(), allowMetered = false)
        ready(settled(first))
        first.end()
        rig.server.inject(10, Fault.Status(503)) { it.method == "GET" && it.key.isEmpty() && it.param("list-type") == "2" }
        val second = LibraryVisit(parts)
        second.screenStarted()
        second.read(scope(), allowMetered = false)
        val unreachable = settled(second) as LibraryState.Refused
        assertEquals(CloudWhy.NO_CONNECTION, unreachable.why)
        assertEquals("what is saved shows meanwhile", 9, unreachable.rows!!.size)
        second.end()
        // A key object that does not open to this phone's key: a different backup, and nothing of the list.
        rig.server.objects["k"] = Stored(CloudRepo.wrapMaster(CloudCode.generate(), CloudRepo.newMaster()), emptyMap())
        val third = LibraryVisit(parts)
        third.screenStarted()
        third.read(scope(), allowMetered = false)
        val refused = settled(third) as LibraryState.Refused
        assertEquals(CloudWhy.WRONG_CODE, refused.why)
        assertNull(refused.rows)
    }

    @Test
    fun noSessionIsRefusedWithItsReason() {
        val library = LibraryVisit(Parts(refuse = CloudWhy.NOT_ALLOWED))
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
        val library = LibraryVisit(parts)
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
        val next = LibraryVisit(parts)
        next.screenStarted()
        next.read(scope(), allowMetered = false)
        assertTrue(settled(next) is LibraryState.NeedsMeteredOk)
    }

    // ------------------------------------------------------------------------------------------------------------- the session

    @Test
    fun theSessionClosesWhenNoScreenOfTheVisitIsOnAndANewOneReadsNamesFromTheSavedList() {
        fill()
        val parts = Parts()
        val library = LibraryVisit(parts)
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
        val library = LibraryVisit(parts)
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
        LibraryVisit(parts).apply {
            screenStarted()
            read(scope(), allowMetered = false)
            ready(settled(this))
            end()
        }
        // The process ended with the viewer on top: a new visit, nothing read yet, the photo asked for at once.
        parts.link = Link.METERED
        val library = LibraryVisit(parts)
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
        val library = LibraryVisit(Parts()) { clock }
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        ready(settled(library))
        // A visit lists the segments once and the objects once (to compare them with the list).
        fun lists(prefix: String) = LibraryBucket.lists(rig).count { it.param("prefix") == prefix }
        assertEquals(1 to 1, lists("x%2F") to lists("o%2F"))
        library.read(scope(), allowMetered = false)
        Thread.sleep(200)
        assertEquals(1 to 1, lists("x%2F") to lists("o%2F"))
        clock += LibraryVisit.RECHECK_MS + 1
        library.read(scope(), allowMetered = false)
        val end = System.currentTimeMillis() + 10_000
        while (lists("o%2F") == 1 && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals(2 to 2, lists("x%2F") to lists("o%2F"))
    }

    @Test
    fun clearSavedCopiesForgetsTheListAndTheThumbnailsAndTheNextReadFetchesEverything() {
        fill()
        thumb(1)
        val parts = Parts()
        val library = LibraryVisit(parts)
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
        val library = LibraryVisit(parts)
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
        val library = LibraryVisit(parts)
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        val s = ready(settled(library))
        val end = System.currentTimeMillis() + 5_000
        while (parts.asked.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals("warmed when the session opened, with no tile asked", listOf(LibraryVisit.WARM_ID), parts.asked.toList())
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
        val library = LibraryVisit(Parts())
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
