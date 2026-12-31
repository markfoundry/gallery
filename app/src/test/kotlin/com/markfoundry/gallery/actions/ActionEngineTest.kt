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

        val favorites: MutableSet<Long> = Collections.synchronizedSet(HashSet())

        override fun setFavorite(item: MediaItem, favorite: Boolean): Boolean {
            if (item.id in refuse) return false
            if (favorite) favorites += item.id else favorites -= item.id
            return true
        }

        override fun nowFavorite(items: List<MediaItem>): Set<Long> = items.mapNotNullTo(HashSet()) { it.id.takeIf { id -> id in favorites } }

        /** Runs after each delete for good, with its id (another app restores a photo here). */
        var onDelete: (Long) -> Unit = {}

        override fun delete(item: MediaItem): Boolean {
            if (item.id in refuse) return false
            deleted += item.id
            onDelete(item.id)
            return true
        }

        /** As MediaStore's delete with `is_trashed = 1`: a row no longer in the Trash is not deleted. */
        override fun deleteIfTrashed(item: MediaItem): Boolean = item.id in trashed && delete(item)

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

        /** A request sent in turns: its answer, which may change the library first (an Allow). */
        var answer: (BulkKind, List<MediaItem>) -> Boolean = { _, _ -> true }
        val asked = ArrayList<Pair<BulkKind, List<Long>>>()

        override suspend fun ask(kind: BulkKind, items: List<MediaItem>): Boolean {
            asked += kind to items.map { it.id }
            return answer(kind, items)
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

        var unreadableAfter: Pair<List<Long>, Int>? = null

        override fun trashUnreadable(done: List<MediaItem>, total: Int) {
            unreadableAfter = done.map { it.id } to total
        }
    }

    private fun items(n: Int) = (1..n).map { testItem(it.toLong()) }

    private fun engine(library: LibraryPort, screen: ActionUi, scope: CoroutineScope, share: SharePort? = null, maxUris: Int = ActionEngine.MAX_URIS) = ActionEngine(
        port = library,
        ui = screen,
        scope = scope,
        io = Dispatchers.IO,
        main = Dispatchers.Unconfined,
        preparer = { share?.let { SharePreparer(it, File(dir, "share")) } },
        maxUris = maxUris,
        landPollMs = 1,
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
    fun aTrashsMarkRunsOffTheCallingThreadBeforeAnyWriteOrDialog() = runBlocking {
        val caller = Thread.currentThread().name
        val library = FakeLibrary(refuse = setOf(2L))
        val screen = FakeScreen()
        var seen: Pair<Int, Int>? = null
        var on: String? = null
        engine(library, screen, scope).run(BulkKind.TRASH, items(3), marking = { seen = library.trashed.size to screen.requests.size; on = Thread.currentThread().name })!!.join()
        assertEquals(0 to 0, seen)
        assertFalse(on == caller)
        assertEquals(listOf(1L, 3L), library.trashed.sorted())
        assertEquals(listOf(BulkKind.TRASH to listOf(2L)), screen.requests)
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
        var filtered = false
        engine(library, screen, scope).run(BulkKind.DELETE, items(3), onlyStillTrashed = true, onStopped = { told = true }, onFiltered = { filtered = true })!!.join()
        assertTrue(library.deleted.isEmpty())
        assertTrue(screen.requests.isEmpty())
        assertEquals(1, screen.trashUnreadable) // its own message, not "Deleted 0 of 3 items"
        assertNull(screen.stopped)
        assertTrue(told) // the end is the engine's: the screen says no count of its own
        assertFalse(filtered) // no list of what goes: none goes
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

    /** A Trash of [n] items without media management, for a Restore or a delete that must go through Android's dialogs. */
    private fun trashOf(n: Int) = FakeLibrary(canManage = false).also { lib -> (1..n).forEach { lib.trashed += it.toLong() } }

    /** An Allow: Android takes them out of the Trash, restored or deleted. */
    private fun allows(library: FakeLibrary): (BulkKind, List<MediaItem>) -> Boolean = { kind, items ->
        items.forEach {
            if (kind == BulkKind.DELETE) library.delete(it)
            library.trashed -= it.id
        }
        true
    }

    @Test
    fun aRestoreOfMoreThanOneRequestTakesAsksInTurnsAndTheEngineSaysChangedOnceAtTheEnd() = runBlocking {
        val library = trashOf(4500)
        val screen = FakeScreen().apply { answer = allows(library) }
        engine(library, screen, scope).run(BulkKind.RESTORE, items(4500))!!.join()
        assertEquals(listOf(2000, 2000, 500), screen.asked.map { it.second.size })
        assertTrue(screen.requests.isEmpty())
        assertTrue(library.trashed.isEmpty())
        assertEquals(1, screen.changed)
        assertNull(screen.stopped)
        // Up to the cap it is one request, as before.
        val few = FakeScreen()
        engine(trashOf(2000), few, scope).run(BulkKind.RESTORE, items(2000))!!.join()
        assertEquals(1, few.requests.size)
        assertTrue(few.asked.isEmpty())
    }

    @Test
    fun aTrashOrFavouritesChangeTooBigForOneRequestAsksInTurnsToo() = runBlocking {
        // One request for all five would be refused by Android and nothing would change.
        val library = FakeLibrary(canManage = false)
        val screen = FakeScreen().apply {
            answer = { kind, items ->
                items.forEach {
                    when (kind) {
                        BulkKind.TRASH -> library.trashed += it.id
                        BulkKind.FAVORITE -> library.favorites += it.id
                        else -> library.favorites -= it.id
                    }
                }
                true
            }
        }
        engine(library, screen, scope, maxUris = 2).run(BulkKind.TRASH, items(5))!!.join()
        assertEquals(listOf(2, 2, 1), screen.asked.map { it.second.size })
        assertTrue(screen.requests.isEmpty())
        assertEquals(setOf(1L, 2L, 3L, 4L, 5L), library.trashed.toSet())
        assertEquals(1, screen.changed)
        assertNull(screen.stopped)

        screen.asked.clear()
        engine(library, screen, scope, maxUris = 2).run(BulkKind.FAVORITE, items(5))!!.join()
        assertEquals(listOf(BulkKind.FAVORITE to 2, BulkKind.FAVORITE to 2, BulkKind.FAVORITE to 1), screen.asked.map { it.first to it.second.size })
        assertEquals(setOf(1L, 2L, 3L, 4L, 5L), library.favorites.toSet())
        assertNull(screen.stopped)

        // A declined turn ends it and says how far it got, by what the library shows.
        screen.asked.clear()
        val allow = screen.answer
        screen.answer = { kind, items -> if (screen.asked.size == 2) true else allow(kind, items) }
        engine(library, screen, scope, maxUris = 2).run(BulkKind.UNFAVORITE, items(5))!!.join()
        assertEquals(2, screen.asked.size)
        assertEquals(Triple(BulkKind.UNFAVORITE, listOf(1L, 2L), 5), screen.stopped)
        assertEquals(setOf(3L, 4L, 5L), library.favorites.toSet())
    }

    @Test
    fun aTurnDeclinedOrNotShownEndsItAndSaysHowFarItGot() = runBlocking {
        val library = trashOf(5)
        var turn = 0
        val allow = allows(library)
        val screen = FakeScreen().apply { answer = { kind, items -> if (++turn == 2) true else allow(kind, items) } } // the second is declined
        engine(library, screen, scope, maxUris = 2).run(BulkKind.RESTORE, items(5))!!.join()
        assertEquals(listOf(listOf(1L, 2L), listOf(3L, 4L)), screen.asked.map { it.second })
        assertEquals(Triple(BulkKind.RESTORE, listOf(1L, 2L), 5), screen.stopped)
        assertEquals(setOf(3L, 4L, 5L), library.trashed.toSet())
        assertEquals(1, screen.changed)
        // A request that could not be shown ends it the same way, with nothing done.
        val unshown = FakeScreen().apply { answer = { _, _ -> false } }
        engine(trashOf(5), unshown, scope, maxUris = 2).run(BulkKind.RESTORE, items(5))!!.join()
        assertEquals(1, unshown.asked.size)
        assertEquals(Triple(BulkKind.RESTORE, emptyList<Long>(), 5), unshown.stopped)
    }

    @Test
    fun emptyingABigTrashDeletesInTurnsOfWhatIsStillInIt() = runBlocking {
        val library = trashOf(2500)
        val screen = FakeScreen().apply { answer = allows(library) }
        var going = 0
        engine(library, screen, scope).run(BulkKind.DELETE, items(2600), onlyStillTrashed = true) { going = it.size }!!.join()
        assertEquals(2500, going) // the 100 not in the Trash are live photos: never asked for
        assertEquals(listOf(2000, 500), screen.asked.map { it.second.size })
        assertEquals((1L..2500L).toList(), library.deleted.toList())
        assertNull(screen.stopped)
        // A Trash with more than the cap is never sent as one request (Android 16 refuses it whole).
        assertTrue(screen.requests.isEmpty())
    }

    @Test
    fun aDeleteInTurnsLooksAtTheTrashBeforeEachTurnAndNeverDeletesAPhotoRestoredMeanwhile() = runBlocking {
        val library = trashOf(5)
        val allow = allows(library)
        val screen = FakeScreen().apply {
            answer = { kind, items ->
                allow(kind, items)
                if (asked.size == 1) library.trashed -= 3L // another app restored it while the first dialog was up
                true
            }
        }
        engine(library, screen, scope, maxUris = 2).run(BulkKind.DELETE, items(5), onlyStillTrashed = true)!!.join()
        assertEquals(listOf(listOf(1L, 2L), listOf(4L), listOf(5L)), screen.asked.map { it.second })
        assertEquals(listOf(1L, 2L, 4L, 5L), library.deleted.toList())
        assertEquals(Triple(BulkKind.DELETE, listOf(1L, 2L, 4L, 5L), 5), screen.stopped) // says 4 of 5 were deleted
        // The Trash cannot be read before a turn (reads: the first look, then before and after turn 1): it stops there.
        val unreadable = trashOf(5)
        var reads = 0
        val failing = object : LibraryPort by unreadable {
            override fun stillTrashed(items: List<MediaItem>): Set<Long> = if (++reads > 3) throw java.io.IOException("no cursor") else unreadable.stillTrashed(items)
        }
        val second = FakeScreen().apply { answer = allows(unreadable) }
        var told = false
        engine(failing, second, scope, maxUris = 2).run(BulkKind.DELETE, items(5), onlyStillTrashed = true, onStopped = { told = true })!!.join()
        assertEquals(1, second.asked.size)
        assertEquals(listOf(1L, 2L) to 5, second.unreadableAfter) // "Could not read the Trash, so it stopped: deleted 2 of 5 items."
        assertNull(second.stopped)
        assertTrue(told)
    }

    private fun bigTrash(refuse: Set<Long> = emptySet()) = FakeLibrary(refuse = refuse).apply { (1L..120L).forEach { trashed += it } }

    @Test
    fun aPhotoTheDirectWritesCouldNotDeleteAndAnotherAppRestoredIsNeverSentToTheDialog() = runBlocking {
        // Photo 7 is another app's: the direct delete is refused and it waits for the system dialog. While chunks 2 and 3 run, that
        // app restores it: it is a live photo now.
        val library = bigTrash(refuse = setOf(7L))
        library.onDelete = { id -> if (id == 60L) library.trashed -= 7L }
        val screen = FakeScreen()
        var told = false
        engine(library, screen, scope).run(BulkKind.DELETE, items(120), onlyStillTrashed = true, onStopped = { told = true })!!.join()
        assertTrue(screen.requests.isEmpty())
        assertTrue(screen.asked.isEmpty())
        assertEquals((1L..120L).filter { it != 7L }, library.deleted.toList())
        assertEquals(Triple(BulkKind.DELETE, (1L..120L).filter { it != 7L }, 120), screen.stopped) // "Deleted 119 of 120 items"
        assertTrue(told)
    }

    @Test
    fun aPhotoRestoredBetweenTwoDeletesOfOneChunkIsLeftOutByTheDeleteItself() = runBlocking {
        val library = bigTrash()
        library.onDelete = { id -> if (id == 10L) library.trashed -= 12L } // after the chunk's read, before its own delete
        val screen = FakeScreen()
        engine(library, screen, scope).run(BulkKind.DELETE, items(120), onlyStillTrashed = true)!!.join()
        assertFalse(12L in library.deleted)
        assertTrue(screen.requests.isEmpty()) // not refused: nothing for the dialog
        assertEquals(Triple(BulkKind.DELETE, (1L..120L).filter { it != 12L }, 120), screen.stopped)
    }

    @Test
    fun someLeftOutAndSomeForTheDialogAreAskedInATurnAndTheEndSaysHowManyWereDeleted() = runBlocking {
        val library = bigTrash(refuse = setOf(7L, 8L))
        library.onDelete = { id -> if (id == 60L) library.trashed -= 7L }
        val screen = FakeScreen().apply { answer = allows(library) }
        var told = false
        engine(library, screen, scope).run(BulkKind.DELETE, items(120), onlyStillTrashed = true, onStopped = { told = true })!!.join()
        assertEquals(listOf(BulkKind.DELETE to listOf(8L)), screen.asked) // only 8: 7 is live again
        assertTrue(screen.requests.isEmpty())
        val (kind, done, total) = screen.stopped!! // "Deleted 119 of 120 items", said after the turn's answer
        assertEquals(BulkKind.DELETE, kind)
        assertEquals((1L..120L).filter { it != 7L }, done.sorted())
        assertEquals(120, total)
        assertTrue(told)
    }

    @Test
    fun manyForTheDialogAfterOneWasLeftOutStillEndWithHowManyWereDeleted() = runBlocking {
        // 3 to 7 are another app's (more than one turn of 2); 2 is restored while 1 is deleted.
        val library = FakeLibrary(refuse = (3L..7L).toSet()).apply { (1L..7L).forEach { trashed += it } }
        library.onDelete = { id -> if (id == 1L) library.trashed -= 2L }
        val screen = FakeScreen().apply { answer = allows(library) }
        engine(library, screen, scope, maxUris = 2).run(BulkKind.DELETE, items(7), onlyStillTrashed = true)!!.join()
        assertEquals(listOf(listOf(3L, 4L), listOf(5L, 6L), listOf(7L)), screen.asked.map { it.second })
        assertFalse(2L in library.deleted)
        assertEquals(Triple(BulkKind.DELETE, listOf(1L, 3L, 4L, 5L, 6L, 7L), 7), screen.stopped) // "Deleted 6 of 7", every turn allowed
    }

    @Test
    fun aTrashThatCannotBeReadBeforeTheDialogStopsThereAndSaysWhy() = runBlocking {
        val library = bigTrash(refuse = setOf(7L))
        var reads = 0
        // The first look and one read per chunk of 50; the read before the dialog fails.
        val failing = object : LibraryPort by library {
            override fun stillTrashed(items: List<MediaItem>): Set<Long> = if (++reads > 4) throw java.io.IOException("no cursor") else library.stillTrashed(items)
        }
        val screen = FakeScreen()
        engine(failing, screen, scope).run(BulkKind.DELETE, items(120), onlyStillTrashed = true)!!.join()
        assertEquals(5, reads)
        assertTrue(screen.requests.isEmpty())
        assertEquals((1L..120L).filter { it != 7L } to 120, screen.unreadableAfter)
    }

    @Test
    fun aDirectDeleteLooksAtTheTrashBeforeEachChunkAndNeverDeletesAPhotoRestoredMeanwhile() = runBlocking {
        val library = bigTrash()
        library.onDelete = { id -> if (id == 10L) library.trashed -= 75L } // another app restores 75 during the first chunk
        val screen = FakeScreen()
        var told = false
        engine(library, screen, scope).run(BulkKind.DELETE, items(120), onlyStillTrashed = true, onStopped = { told = true })!!.join()
        assertFalse(75L in library.deleted)
        assertEquals((1L..120L).filter { it != 75L }, library.deleted.toList())
        assertEquals(Triple(BulkKind.DELETE, (1L..120L).filter { it != 75L }, 120), screen.stopped) // "Deleted 119 of 120 items"
        assertTrue(told) // the Trash screen says no count of its own
        // With none left out, the end is the screen's own count.
        val whole = FakeScreen()
        var toldWhole = false
        engine(bigTrash(), whole, scope).run(BulkKind.DELETE, items(120), onlyStillTrashed = true, onStopped = { toldWhole = true })!!.join()
        assertNull(whole.stopped)
        assertFalse(toldWhole)
    }

    @Test
    fun aDirectDeleteWhoseTrashCannotBeReadPartWayStopsThereAndSaysWhy() = runBlocking {
        val library = bigTrash()
        var reads = 0
        // The first look, the first chunk's, then the second chunk's fails.
        val failing = object : LibraryPort by library {
            override fun stillTrashed(items: List<MediaItem>): Set<Long> = if (++reads > 2) throw java.io.IOException("no cursor") else library.stillTrashed(items)
        }
        val screen = FakeScreen()
        var told = false
        engine(failing, screen, scope).run(BulkKind.DELETE, items(120), onlyStillTrashed = true, onStopped = { told = true })!!.join()
        assertEquals((1L..50L).toList(), library.deleted.toList())
        assertEquals((1L..50L).toList() to 120, screen.unreadableAfter)
        assertNull(screen.stopped)
        assertEquals(0, screen.trashUnreadable)
        assertTrue(told)
        assertEquals(1, screen.changed)
        assertEquals("Could not read the Trash, so it stopped: deleted 50 of 120 items.", ActionText.trashUnreadableAfter(50, 120))
    }
}
