package com.markfoundry.gallery.actions

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import java.io.File
import java.nio.file.Files
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review P1 #6 and #14: share and trash off the main thread, in chunks, with progress and Cancel, and no lost callback. */
class ActionEngineTest {
    private val dir = Files.createTempDirectory("actions").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private class FakeLibrary(override val canManage: Boolean = true, val refuse: Set<Long> = emptySet()) : LibraryPort {
        val trashed: MutableList<Long> = Collections.synchronizedList(ArrayList())
        val threads: MutableSet<String> = Collections.synchronizedSet(HashSet())
        var onEach: (Int) -> Unit = {}

        override fun setTrashed(item: MediaItem, trashed: Boolean): Boolean {
            threads += Thread.currentThread().name
            onEach(this.trashed.size)
            if (item.id in refuse) return false
            if (trashed) this.trashed += item.id else this.trashed -= item.id
            return true
        }

        override fun setFavorite(item: MediaItem, favorite: Boolean) = item.id !in refuse
        override fun delete(item: MediaItem): Boolean {
            if (item.id in refuse) return false
            deleted += item.id
            return true
        }

        /** What was deleted for good, in order. */
        val deleted: MutableList<Long> = Collections.synchronizedList(ArrayList())

        /** The Trash cannot be read (no cursor, a provider error). */
        var trashReadFails = false

        /** Runs while the Trash is read (a test cancels the action here). */
        var onRead: () -> Unit = {}

        override fun stillTrashed(items: List<MediaItem>): Set<Long> {
            onRead()
            if (trashReadFails) throw java.io.IOException("no cursor")
            return items.mapNotNullTo(HashSet()) { it.id.takeIf { id -> id in trashed } }
        }
    }

    private class FakeScreen : ActionUi {
        val requests = ArrayList<Pair<BulkKind, List<Long>>>()
        var changed = 0
        val progress = ArrayList<ActionProgress?>()
        var stopped: Triple<BulkKind, List<Long>, Int>? = null
        var shared: List<Prepared>? = null
        var trashUnreadable = 0

        override fun request(kind: BulkKind, items: List<MediaItem>) {
            requests += kind to items.map { it.id }
        }

        override fun changed() {
            changed++
        }

        override fun progress(progress: ActionProgress?) {
            this.progress += progress
        }

        override fun stopped(kind: BulkKind, done: List<MediaItem>, total: Int) {
            stopped = Triple(kind, done.map { it.id }, total)
        }

        override fun share(prepared: List<Prepared>) {
            shared = prepared
        }

        override fun trashUnreadable() {
            trashUnreadable++
        }
    }

    private fun items(n: Int) = (1..n).map { testItem(it.toLong()) }

    private fun engine(library: LibraryPort, screen: ActionUi, scope: CoroutineScope, share: SharePort? = null) = ActionEngine(
        port = library,
        ui = screen,
        scope = scope,
        io = Dispatchers.IO,
        main = Dispatchers.Unconfined,
        preparer = { share?.let { SharePreparer(it, File(dir, "share")) } },
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Test
    fun aBigTrashRunsOffTheCallingThreadInChunksAndSaysChangedOnce() = runBlocking {
        val library = FakeLibrary()
        val screen = FakeScreen()
        val caller = Thread.currentThread().name
        engine(library, screen, scope).run(BulkKind.TRASH, items(120))!!.join()
        assertEquals(120, library.trashed.size)
        assertFalse(library.threads.contains(caller))
        assertEquals(1, screen.changed)
        assertTrue(screen.requests.isEmpty())
        // More than 50 items: the progress shows at once, moves per chunk of 50 and goes away at the end.
        val counts = screen.progress.map { it?.done }
        assertEquals(listOf(0, 50, 100, 120, null), counts)
        assertEquals("Moving 50 of 120 to Trash", screen.progress[1]!!.text)
    }

    @Test
    fun fewItemsShowNoProgressAndStillSayChangedOnce() = runBlocking {
        val screen = FakeScreen()
        engine(FakeLibrary(), screen, scope).run(BulkKind.TRASH, items(3))!!.join()
        assertEquals(listOf<ActionProgress?>(null), screen.progress)
        assertEquals(1, screen.changed)
    }

    @Test
    fun itemsTheSystemRefusesGoToOneDialog() = runBlocking {
        val screen = FakeScreen()
        engine(FakeLibrary(refuse = setOf(3L, 77L)), screen, scope).run(BulkKind.TRASH, items(120))!!.join()
        assertEquals(listOf(BulkKind.TRASH to listOf(3L, 77L)), screen.requests)
        // The dialog's answer calls changed(); the engine does not call it a second time.
        assertEquals(0, screen.changed)
    }

    @Test
    fun withoutMediaManagementEverythingGoesToOneDialogAndNothingIsWrittenFirst() = runBlocking {
        val library = FakeLibrary(canManage = false)
        val screen = FakeScreen()
        engine(library, screen, scope).run(BulkKind.TRASH, items(500))!!.join()
        assertTrue(library.trashed.isEmpty())
        assertEquals(1, screen.requests.size)
        assertEquals(500, screen.requests[0].second.size)
    }

    @Test
    fun cancelStopsBetweenItemsKeepsWhatWasDoneAndReportsIt() = runBlocking {
        val library = FakeLibrary()
        val screen = FakeScreen()
        library.onEach = { done -> if (done == 70) screen.progress.last { it != null }!!.cancel() }
        engine(library, screen, scope).run(BulkKind.TRASH, items(120))!!.join()
        val (kind, done, total) = screen.stopped!!
        assertEquals(BulkKind.TRASH, kind)
        assertEquals(120, total)
        assertEquals(library.trashed.toList(), done)
        assertTrue(done.size in 70..71)
        assertEquals(1, screen.changed)
        assertTrue(screen.requests.isEmpty())
        assertNull(screen.progress.last())
        assertEquals("Moved 70 of 120 items to Trash", ActionText.stopped(BulkKind.TRASH, 70, 120))
    }

    @Test
    fun aRowThatThrowsIsARefusalForTheSystemDialogNotACrash() = runBlocking {
        val failing = object : LibraryPort by FakeLibrary() {
            override fun setTrashed(item: MediaItem, trashed: Boolean): Boolean = if (item.id == 2L) error("row went") else true
        }
        val second = FakeScreen()
        engine(failing, second, scope).run(BulkKind.TRASH, items(3))!!.join()
        assertEquals(listOf(BulkKind.TRASH to listOf(2L)), second.requests)
        assertEquals("Could not move to Trash. Try fewer items at once.", ActionText.couldNotAsk(BulkKind.TRASH))
    }

    /** The Trash screen's list was read before "Restore all": photos 1 and 2 were restored since, 3 is still in the Trash. */
    private fun trashWithTwoRestored(canManage: Boolean = true): Pair<FakeLibrary, FakeScreen> {
        val library = FakeLibrary(canManage = canManage).apply { trashed += listOf(1L, 2L, 3L) }
        return library to FakeScreen()
    }

    @Test
    fun emptyTrashAfterRestoreAllDeletesOnlyWhatIsStillInTheTrash() = runBlocking {
        val (library, screen) = trashWithTwoRestored()
        val engine = engine(library, screen, scope)
        engine.run(BulkKind.RESTORE, items(2))!!.join()
        engine.run(BulkKind.DELETE, items(3), onlyStillTrashed = true)!!.join()
        assertEquals(listOf(3L), library.deleted) // the restored photos 1 and 2 are live: not touched
        assertEquals(2, screen.changed) // once per action
    }

    @Test
    fun theSameDeleteWithoutTheCheckWouldHaveDeletedTheRestoredPhotos() = runBlocking {
        val (library, screen) = trashWithTwoRestored()
        val engine = engine(library, screen, scope)
        engine.run(BulkKind.RESTORE, items(2))!!.join()
        engine.run(BulkKind.DELETE, items(3))!!.join() // a caller that does not ask for the check (the viewer's missing-file removal)
        assertEquals(listOf(1L, 2L, 3L), library.deleted)
    }

    @Test
    fun withoutMediaManagementTheDeleteDialogListsOnlyWhatIsStillInTheTrash() = runBlocking {
        val (library, screen) = trashWithTwoRestored(canManage = false)
        library.trashed -= listOf(1L, 2L) // the restore dialog was answered
        engine(library, screen, scope).run(BulkKind.DELETE, items(3), onlyStillTrashed = true)!!.join()
        assertEquals(listOf(BulkKind.DELETE to listOf(3L)), screen.requests)
        assertTrue(library.deleted.isEmpty())
    }

    @Test
    fun ifEverythingWasRestoredTheDeleteIsANoOpAndAsksNoOne() = runBlocking {
        val (library, screen) = trashWithTwoRestored(canManage = false)
        library.trashed.clear()
        engine(library, screen, scope).run(BulkKind.DELETE, items(3), onlyStillTrashed = true)!!.join()
        assertTrue(screen.requests.isEmpty())
        assertTrue(library.deleted.isEmpty())
        assertEquals(1, screen.changed)
    }

    @Test
    fun ifTheTrashCannotBeReadNoItemIsDeletedAndTheScreenSaysSo() = runBlocking {
        val (library, screen) = trashWithTwoRestored()
        library.trashReadFails = true
        var told = false
        engine(library, screen, scope).run(BulkKind.DELETE, items(3), onlyStillTrashed = true) { told = true }!!.join()
        assertTrue(library.deleted.isEmpty())
        assertTrue(screen.requests.isEmpty())
        assertEquals(1, screen.trashUnreadable) // its own message, not "Deleted 0 of 3 items"
        assertNull(screen.stopped)
        assertFalse(told)
        assertEquals(1, screen.changed)
        assertEquals("Could not read the Trash, so no items were deleted.", ActionText.TRASH_UNREADABLE)
    }

    @Test
    fun aCancelWhileTheTrashIsBeingReadIsStillAStopNotAnUnreadableTrash() = runBlocking {
        val (library, screen) = trashWithTwoRestored()
        lateinit var job: kotlinx.coroutines.Job
        library.onRead = { job.cancel() }
        job = engine(library, screen, scope).run(BulkKind.DELETE, items(3), onlyStillTrashed = true)!!
        job.join()
        assertTrue(library.deleted.isEmpty())
        assertEquals(0, screen.trashUnreadable)
        assertEquals(Triple(BulkKind.DELETE, emptyList<Long>(), 3), screen.stopped)
    }

    @Test
    fun theCallerLearnsWhichItemsAreReallyGoingBeforeAnyIsDeleted() = runBlocking {
        val (library, screen) = trashWithTwoRestored()
        val engine = engine(library, screen, scope)
        engine.run(BulkKind.RESTORE, items(2))!!.join()
        val calls = ArrayList<Pair<List<Long>, List<Long>>>()
        engine.run(BulkKind.DELETE, items(3), onlyStillTrashed = true) { going -> calls += going.map { it.id } to library.deleted.toList() }!!.join()
        assertEquals(listOf(listOf(3L) to emptyList<Long>()), calls) // only 3, and nothing deleted yet
    }

    @Test
    fun aDeleteThatDoesNotCheckTheTrashReportsNoFilteredList() = runBlocking {
        val (library, screen) = trashWithTwoRestored()
        var calls = 0
        engine(library, screen, scope).run(BulkKind.DELETE, items(3)) { calls++ }!!.join()
        assertEquals(0, calls)
        assertEquals(listOf(1L, 2L, 3L), library.deleted)
    }

    @Test
    fun theTrashCheckAppliesToDeletesOnly() = runBlocking {
        val library = FakeLibrary() // nothing is in the Trash
        val screen = FakeScreen()
        engine(library, screen, scope).run(BulkKind.TRASH, items(2), onlyStillTrashed = true)!!.join()
        assertEquals(listOf(1L, 2L), library.trashed.toList())
    }

    @Test
    fun anAllowedWriteDialogWhoseAskerWasLostSaysNothingChanged() {
        // Review 1225b, P2 14: the activity was recreated (or the process died) while Android asked; the new screen
        // gets the answer but nothing is waiting to do the write.
        val lost = ActionText.lostAnswer(DialogAnswer.Delivered.NOBODY, asked = true, allowed = true)
        assertEquals("Nothing changed: ${AppInfo.NAME} was closed or restarted while Android was asking. Try again.", lost)
        assertEquals(
            "a write that gave up after the time says so",
            "Nothing changed: Android was asked too long ago and ${AppInfo.NAME} had stopped waiting. Try again.",
            ActionText.lostAnswer(DialogAnswer.Delivered.TOO_LATE, asked = true, allowed = true),
        )
        assertEquals(null, ActionText.lostAnswer(DialogAnswer.Delivered.TO_WAITER, asked = true, allowed = true))
        assertEquals("another dialog's answer is not a lost write", null, ActionText.lostAnswer(DialogAnswer.Delivered.NOT_A_WRITE, asked = true, allowed = true))
        assertEquals("declined: the user knows", null, ActionText.lostAnswer(DialogAnswer.Delivered.NOBODY, asked = true, allowed = false))
        assertEquals("a Trash or Favorites dialog does the change itself", null, ActionText.lostAnswer(DialogAnswer.Delivered.NOBODY, asked = false, allowed = true))
    }

    @Test
    fun nothingToDoIsANoOp() {
        val screen = FakeScreen()
        assertNull(engine(FakeLibrary(), screen, scope).run(BulkKind.TRASH, emptyList()))
        assertEquals(0, screen.changed)
    }

    /** Bytes per item id, read as the share would. */
    private class FakeShare(val files: Map<Long, ByteArray>, override val canReadLocation: Boolean = true, val free: Long = Long.MAX_VALUE) : SharePort {
        var onOpen: (Long) -> Unit = {}
        override fun open(item: MediaItem): OpenSource? {
            onOpen(item.id)
            val bytes = files[item.id] ?: return null
            val a = ArraySource(bytes)
            return object : OpenSource, ByteSource by a {
                override fun close() {}
            }
        }

        override fun copy(item: MediaItem, to: File): Boolean {
            to.writeBytes(files[item.id] ?: return false)
            return true
        }

        override fun freeBytes() = free
    }

    @Test
    fun shareStripsWhatItCanAndSaysWhatItCouldNot() = runBlocking {
        val gps = MetadataFixtures.jpeg()
        val files = mapOf(1L to gps, 2L to MetadataFixtures.png(exif = null, xmp = MetadataFixtures.XMP_PLAIN), 3L to MetadataFixtures.gif(MetadataFixtures.XMP_WITH_GPS))
        val screen = FakeScreen()
        engine(FakeLibrary(), screen, scope, FakeShare(files)).run(BulkKind.SHARE, items(3), stripLocation = true)!!.join()
        val shared = screen.shared!!
        assertEquals(listOf(ShareLocation.REMOVED, ShareLocation.NONE, ShareLocation.KEPT), shared.map { it.location })
        val copy = shared[0].copy!!
        assertEquals(gps.size.toLong(), copy.length())
        assertEquals(StripPlan.Clean, FileSource(copy).use { LocationStrip.plan(it) })
        // Only the photo with a location was copied; the others go out as they are.
        assertNull(shared[1].copy)
        assertNull(shared[2].copy)
        assertEquals("Location kept on 1 item", ShareText.note(shared))
        assertEquals(0, screen.changed)
    }

    @Test
    fun withRemoveLocationOffNothingIsReadOrCopied() = runBlocking {
        val share = FakeShare(mapOf(1L to MetadataFixtures.jpeg()))
        var opened = 0
        share.onOpen = { opened++ }
        val screen = FakeScreen()
        engine(FakeLibrary(), screen, scope, share).run(BulkKind.SHARE, items(1), stripLocation = false)!!.join()
        assertEquals(0, opened)
        assertEquals(listOf(ShareLocation.UNTOUCHED), screen.shared!!.map { it.location })
        assertNull(ShareText.note(screen.shared!!))
    }

    @Test
    fun aCancelledShareDeletesItsCopiesAndOpensNothing() = runBlocking {
        val files = (1L..60L).associateWith { MetadataFixtures.jpeg() }
        val share = FakeShare(files)
        val screen = FakeScreen()
        share.onOpen = { id -> if (id == 55L) screen.progress.last { it != null }!!.cancel() }
        engine(FakeLibrary(), screen, scope, share).run(BulkKind.SHARE, items(60), stripLocation = true)!!.join()
        assertNull(screen.shared)
        assertTrue(File(dir, "share").walk().none { it.isFile })
        assertNull(screen.progress.last())
    }

    @Test
    fun withoutLocationPermissionEveryStripShareIsACopyOfTheRedactedBytes() {
        val clean = MetadataFixtures.png(exif = null, xmp = MetadataFixtures.XMP_PLAIN)
        val prep = SharePreparer(FakeShare(mapOf(1L to clean), canReadLocation = false), File(dir, "share"))
        val p = prep.prepare(testItem(1), strip = true)
        assertEquals(ShareLocation.REMOVED, p.location)
        assertTrue(p.copy!!.readBytes().contentEquals(clean))
    }

    @Test
    fun noRoomForACopyOrAPlatformThatStillSeesALocationMeansKept() {
        val noRoom = SharePreparer(FakeShare(mapOf(1L to MetadataFixtures.jpeg()), free = 10), File(dir, "share"))
        assertEquals(ShareLocation.KEPT, noRoom.prepare(testItem(1, sizeBytes = 5_000), strip = true).location)

        val doubter = object : SharePort by FakeShare(mapOf(1L to MetadataFixtures.jpeg())) {
            override fun platformSaysNoLocation(item: MediaItem, copy: File) = false
        }
        val p = SharePreparer(doubter, File(dir, "share")).prepare(testItem(1), strip = true)
        assertEquals(ShareLocation.KEPT, p.location)
        assertTrue(File(dir, "share").walk().none { it.isFile })
        // An unreadable item is kept, not dropped from the share.
        assertEquals(ShareLocation.KEPT, SharePreparer(FakeShare(emptyMap()), File(dir, "share")).prepare(testItem(9), strip = true).location)
    }

    @Test
    fun aSecondShareOfTheSameItemNeverTouchesTheFirstSharesCopy() {
        // The receiving app may still be reading the first copy when the item is shared again and that share is cancelled.
        val share = FakeShare(mapOf(1L to MetadataFixtures.jpeg()))
        val first = SharePreparer(share, File(dir, "share")).prepare(testItem(1), strip = true).copy!!
        val bytes = first.readBytes()
        val second = SharePreparer(share, File(dir, "share")).prepare(testItem(1), strip = true).copy!!
        assertNotEquals(first, second)
        assertEquals(first.name, second.name)
        second.delete()
        assertTrue(first.readBytes().contentEquals(bytes))
    }

    @Test
    fun oldShareCopiesAreCleanedAfterADay() {
        val share = File(dir, "share").apply { mkdirs() }
        val old = File(share, "old.jpg").apply { writeText("x"); setLastModified(1_000) }
        val fresh = File(share, "new.jpg").apply { writeText("x"); setLastModified(SharePreparer.DAY_MS + 500) }
        val oldRun = File(share, "run1").apply { mkdirs() }
        val oldInRun = File(oldRun, "a.jpg").apply { writeText("x"); setLastModified(1_000) }
        val freshRun = File(share, "run2").apply { mkdirs() }
        val freshInRun = File(freshRun, "a.jpg").apply { writeText("x"); setLastModified(SharePreparer.DAY_MS + 500) }
        SharePreparer(FakeShare(emptyMap()), share).cleanOld(nowMs = SharePreparer.DAY_MS + 2_000)
        assertFalse(old.exists())
        assertTrue(fresh.exists())
        assertFalse(oldInRun.exists())
        assertFalse(oldRun.exists())
        assertTrue(freshInRun.exists())
    }

    @Test
    fun shareNotesAreOneLineInTheDesignsWords() {
        fun p(id: Long, loc: ShareLocation, video: Boolean = false) = Prepared(testItem(id, isVideo = video), null, loc)
        assertEquals("Location removed from 2 photos", ShareText.note(listOf(p(1, ShareLocation.REMOVED), p(2, ShareLocation.REMOVED), p(3, ShareLocation.NONE))))
        assertEquals("Location removed from 1 photo", ShareText.note(listOf(p(1, ShareLocation.REMOVED))))
        assertEquals("Location removed from 2 items", ShareText.note(listOf(p(1, ShareLocation.REMOVED), p(2, ShareLocation.REMOVED, video = true))))
        assertEquals("Location kept on 2 items", ShareText.note(listOf(p(1, ShareLocation.KEPT), p(2, ShareLocation.KEPT), p(3, ShareLocation.REMOVED))))
        assertNull(ShareText.note(listOf(p(1, ShareLocation.NONE))))
    }
}
