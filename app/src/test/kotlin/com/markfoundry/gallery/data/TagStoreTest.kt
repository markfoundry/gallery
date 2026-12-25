package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.FilePrint
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.TagIdChange
import com.markfoundry.gallery.domain.TagLibrary
import com.markfoundry.gallery.domain.TagOp
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TagStoreTest {
    /** Keeps what is written as a library (the way the database would), and can be told to fail. */
    private class Fake(
        var stored: TagLibrary? = TagLibrary.EMPTY,
        var failApply: Boolean = false,
        var loadFailures: Int = 0,
        var failRewrite: Boolean = false,
        var marker: Boolean = false,
    ) : TagPersistence {
        val applied = ArrayList<List<TagOp>>()
        var rewrites = 0
        var loads = 0

        override fun load(): TagLibrary? {
            loads++
            if (loadFailures > 0) {
                loadFailures--
                return null
            }
            return stored
        }

        override fun apply(ops: List<TagOp>) {
            if (failApply) throw IllegalStateException("disk full")
            applied += ops
        }

        override fun rewrite(library: TagLibrary) {
            rewrites++
            if (failRewrite) throw IllegalStateException("disk full")
            stored = library
        }

        override fun keptCopy(): Boolean = marker

        override fun clearKeptCopy() {
            marker = false
        }
    }

    /** Runs nothing until [runAll]: writes queue up the way they do behind a busy writer thread. */
    private class Manual : Executor {
        private val queue = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) {
            queue.addLast(command)
        }

        fun runAll() {
            while (queue.isNotEmpty()) queue.removeFirst().run()
        }
    }

    private val direct = Executor { it.run() }
    private val a = item(1, name = "a.jpg", size = 11)
    private val b = item(2, name = "b.jpg", size = 12)

    @Test
    fun theSavedLibraryIsOnScreenFromTheStart() {
        val saved = TagLibrary.EMPTY.create("beach")!!.library
        val store = TagStore(Fake(saved), direct)
        assertSame(saved, store.flow.value)
    }

    @Test
    fun aFileThatCannotBeReadIsNeverWrittenTo() {
        val fake = Fake(stored = null)
        val store = TagStore(fake, direct, loadAttempts = 1)
        assertTrue(store.unreadable.value)
        assertTrue(store.library.isEmpty)
        // Nothing the app does in this state may reach the file: the screens say the tags cannot be read.
        assertNull(store.create("beach"))
        assertNull(store.update { it.addTags(listOf(a), listOf(1L)) })
        // A refusal, not "nothing to move": the caller must keep the original, whose tags would be stranded.
        val refused = store.remap(listOf(TagIdChange(1, 2, FilePrint("a.jpg", "DCIM/Camera/", 11), FilePrint("a.heic", "DCIM/Camera/", 5))))
        assertEquals(RemapResult.Refused, refused)
        assertFalse(refused.canTrashOriginal)
        assertFalse(store.reconcile(listOf(a), emptyList()))
        assertTrue(fake.applied.isEmpty())
        assertEquals(0, fake.rewrites)
        assertTrue(store.library.isEmpty)
    }

    @Test
    fun aSessionOnAFileThatCannotBeReadLeavesTheFileByteForByteAsItWas() {
        val dir = kotlin.io.path.createTempDirectory("tags-store").toFile()
        try {
            val file = java.io.File(dir, "tags.db")
            val disk = Sqlite3FilePersistence(file)
            // A file with a tag and a tagged, rated photo in it, as the user left it.
            var saved = TagLibrary.EMPTY
            val beach = saved.create("beach")!!.also { saved = it.library }
            saved = saved.addTags(listOf(a), listOf(beach.tag!!.id)).library.setStars(listOf(a), 4).library
            disk.rewrite(saved)
            val before = file.readBytes()
            disk.rewritten = 0
            // The next start cannot read it. The user goes on: makes a tag, taps a star on the tagged photo, merges, reconciles.
            disk.failLoads = true
            val store = TagStore(disk, direct, loadAttempts = 1)
            store.create("sea")
            store.update { it.setStars(listOf(a), 1) }
            store.update { it.addTags(listOf(b), listOf(1L)) }
            store.reconcile(listOf(b), emptyList())
            assertTrue(store.flush())
            assertEquals(0, disk.applied)
            assertEquals(0, disk.rewritten)
            assertTrue("the file must be untouched", before.contentEquals(file.readBytes()))
            // And it is all still there for the next start that can read it.
            disk.failLoads = false
            val later = TagStore(disk, direct, loadAttempts = 1)
            assertEquals(listOf("beach"), later.library.tagsOf(a).map { it.name })
            assertEquals(4, later.library.starsOf(a))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aDamagedFileIsKeptANewOneStartsAndTheUserIsToldUntilTheyDismissIt() {
        // The real path on a real file: the bytes are not a database, the open fails, the file is moved aside
        // (TagFiles.keepAside, the app's own code), the retry opens a new file, and the store says so.
        val dir = kotlin.io.path.createTempDirectory("tags-damaged").toFile()
        try {
            val file = java.io.File(dir, "tags.db")
            val damaged = ByteArray(300) { (it * 7 + 3).toByte() }
            file.writeBytes(damaged)
            val store = TagStore(Sqlite3FilePersistence(file), direct, retryPauseMs = 0)
            assertFalse(store.unreadable.value)
            assertTrue("the user must be told", store.library.keptCopy)
            assertTrue(store.library.isEmpty)
            assertTrue("the damaged file is kept byte for byte", damaged.contentEquals(java.io.File(dir, "tags.db.bak").readBytes()))
            // The notice is saved with the new file: a restart before it was seen still shows it, and the new file takes writes.
            val restarted = TagStore(Sqlite3FilePersistence(file), direct)
            assertTrue(restarted.library.keptCopy)
            restarted.create("beach")
            restarted.dismissKeptCopy()
            assertFalse(restarted.library.keptCopy)
            val later = TagStore(Sqlite3FilePersistence(file), direct)
            assertFalse("dismissed for good", later.library.keptCopy)
            assertEquals(listOf("beach"), later.library.tags.map { it.name })
            // A second damage is kept beside the first, not over it.
            file.writeBytes(ByteArray(40) { 5 })
            val third = TagStore(Sqlite3FilePersistence(file), direct, retryPauseMs = 0)
            assertTrue(third.library.keptCopy)
            assertTrue(damaged.contentEquals(java.io.File(dir, "tags.db.bak").readBytes()))
            assertEquals(40, java.io.File(dir, "tags.db.bak2").length())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aFileDamagedWhileTheAppRunsIsKeptTheWholeLibraryIsWrittenAgainAndTheUserIsTold() {
        val dir = kotlin.io.path.createTempDirectory("tags-midsession").toFile()
        try {
            val file = java.io.File(dir, "tags.db")
            val store = TagStore(Sqlite3FilePersistence(file), direct)
            val beach = store.create("beach")!!
            store.update { it.addTags(listOf(a, b), listOf(beach.id)) }
            store.update { it.setStars(listOf(a), 4) }
            // The file goes bad under the running app.
            val damaged = ByteArray(200) { (it * 3 + 1).toByte() }
            file.writeBytes(damaged)
            store.update { it.create("sea") }
            // The memory held everything, so the new file has everything (not only the last change), and the user is told.
            assertTrue(store.library.keptCopy)
            assertTrue(damaged.contentEquals(java.io.File(dir, "tags.db.bak").readBytes()))
            val reread = Sqlite3FilePersistence(file).load()!!
            assertEquals(listOf("beach", "sea"), reread.tags.map { it.name })
            assertEquals(listOf("beach"), reread.tagsOf(b).map { it.name })
            assertEquals(4, reread.starsOf(a))
            assertTrue("the notice survives a restart", reread.keptCopy)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun theMarkerStaysUntilTheWriteThatCarriesTheNoticeWorks() {
        val fake = Fake(marker = true, failApply = true, failRewrite = true)
        val store = TagStore(fake, direct, loadAttempts = 1)
        assertTrue("shown at once", store.library.keptCopy)
        assertTrue("but nothing is on disk, so a restart must still be told", fake.marker)
        // The disk comes back: the next change writes everything, the notice with it, and only then the marker goes.
        fake.failApply = false
        fake.failRewrite = false
        store.create("beach")
        assertTrue(fake.stored!!.keptCopy)
        assertFalse(fake.marker)
    }

    @Test
    fun aMarkerIsDroppedWhenTheNoticeWriteWorks() {
        val fake = Fake(marker = true)
        val store = TagStore(fake, direct, loadAttempts = 1)
        assertTrue(store.library.keptCopy)
        assertEquals(listOf<List<TagOp>>(listOf(TagOp.SetKeptCopy(true))), fake.applied)
        assertFalse(fake.marker)
    }

    @Test
    fun aMarkerNextToANoticeThatIsAlreadySavedJustGoes() {
        val fake = Fake(stored = TagLibrary.EMPTY.setKeptCopy(true)!!.library, marker = true)
        TagStore(fake, direct, loadAttempts = 1)
        assertTrue(fake.applied.isEmpty())
        assertFalse(fake.marker)
    }

    @Test
    fun whileSomethingIsNotOnDiskASmallWriteIsStillTriedWhenTheRewriteFails() {
        val fake = Fake(failApply = true, failRewrite = true)
        val store = TagStore(fake, direct, loadAttempts = 1)
        store.create("beach")
        assertTrue(fake.applied.isEmpty())
        // The big write still fails, the small one can work: it is tried, not skipped.
        fake.failApply = false
        store.create("sea")
        assertEquals(1, fake.applied.size)
        // The first write that can be a full rewrite heals it: the lost change is on disk too.
        fake.failRewrite = false
        store.create("trip")
        assertEquals(listOf("beach", "sea", "trip"), fake.stored!!.tags.map { it.name })
    }

    @Test
    fun manyQuickChangesWhileSomethingIsNotOnDiskAreOneRewrite() {
        val fake = Fake(failApply = true, failRewrite = true)
        val queue = Manual()
        val store = TagStore(fake, queue, loadAttempts = 1)
        store.create("first")
        queue.runAll()
        // The store is now behind the disk. The disk comes back, five taps arrive before the writer thread runs.
        fake.failApply = false
        fake.failRewrite = false
        val before = fake.rewrites
        listOf("a", "b", "c", "d", "e").forEach { store.create(it) }
        queue.runAll()
        assertEquals("one rewrite, not one per tap", before + 1, fake.rewrites)
        assertTrue("and no small writes behind it", fake.applied.isEmpty())
        assertEquals(listOf("a", "b", "c", "d", "e", "first"), fake.stored!!.tags.map { it.name })
    }

    @Test
    fun aFileKeptAsideJustBeforeTheAppDiedStillShowsTheNoticeAtTheNextStart() {
        val dir = kotlin.io.path.createTempDirectory("tags-killed").toFile()
        try {
            val file = java.io.File(dir, "tags.db")
            TagStore(Sqlite3FilePersistence(file), direct).create("beach")
            // The helper moved the damaged file aside (the marker is left), and the process died before it wrote anything new.
            assertNotNull(TagFiles.keepAside(file))
            val next = TagStore(Sqlite3FilePersistence(file), direct)
            assertTrue(next.library.tags.isEmpty())
            assertTrue("the user still hears about it", next.library.keptCopy)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aDamagedFileThatCannotBeKeptIsLeftAloneAndTheTagsAreUnreadableNotEmpty() {
        val dir = kotlin.io.path.createTempDirectory("tags-damaged-full").toFile()
        try {
            val file = java.io.File(dir, "tags.db")
            val damaged = ByteArray(100) { (it + 1).toByte() }
            file.writeBytes(damaged)
            for (suffix in TagsSql.BACKUP_SUFFIXES) java.io.File(dir, "tags.db$suffix").writeBytes(byteArrayOf(2))
            val disk = Sqlite3FilePersistence(file)
            val store = TagStore(disk, direct, retryPauseMs = 0)
            assertTrue(store.unreadable.value)
            assertFalse(store.library.keptCopy)
            assertNull(store.create("beach"))
            assertEquals(0, disk.applied)
            assertTrue(damaged.contentEquals(file.readBytes()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aLoadThatFailsOnceIsTriedAgainBeforeTheStoreGivesUp() {
        val saved = TagLibrary.EMPTY.create("beach")!!.library
        val fake = Fake(saved, loadFailures = 2)
        val store = TagStore(fake, direct, loadAttempts = 3, retryPauseMs = 0)
        assertFalse(store.unreadable.value)
        assertSame(saved, store.library)
        assertEquals(3, fake.loads)
        val failing = Fake(saved, loadFailures = 5)
        assertTrue(TagStore(failing, direct, loadAttempts = 3, retryPauseMs = 0).unreadable.value)
        assertEquals(3, failing.loads)
    }

    @Test
    fun tryingAgainBringsTheSavedTagsBackAndOnlyThenAllowsChanges() {
        val saved = TagLibrary.EMPTY.create("beach")!!.library
        val fake = Fake(saved, loadFailures = 1)
        val store = TagStore(fake, direct, loadAttempts = 1)
        assertTrue(store.unreadable.value)
        assertNull(store.create("sea"))
        assertTrue(store.retryLoad())
        assertFalse(store.unreadable.value)
        assertSame(saved, store.library)
        assertEquals("sea", store.create("sea")!!.name)
        assertEquals(listOf("beach", "sea"), store.library.tags.map { it.name })
    }

    @Test
    fun aChangeShowsAtOnceAndIsWrittenInOrder() {
        val fake = Fake()
        val store = TagStore(fake, direct)
        val beach = store.create("beach")!!
        store.update { it.addTags(listOf(a, b), listOf(beach.id)) }
        store.update { it.setStars(listOf(a), 3) }
        assertEquals(listOf("beach"), store.flow.value.tagsOf(b).map { it.name })
        assertEquals(3, store.flow.value.starsOf(a))
        assertEquals(3, fake.applied.size)
        assertTrue(fake.applied[0].first() is TagOp.PutTag)
        assertEquals(2, fake.applied[1].count { it is TagOp.PutFile })
    }

    @Test
    fun aChangeThatChangesNothingWritesNothing() {
        val fake = Fake()
        val store = TagStore(fake, direct)
        val beach = store.create("beach")!!
        store.update { it.addTags(listOf(a), listOf(beach.id)) }
        val before = fake.applied.size
        val same = store.update { it.addTags(listOf(a), listOf(beach.id)) }
        assertTrue(same!!.ops.isEmpty())
        assertEquals(before, fake.applied.size)
        assertNull(store.update { null })
    }

    @Test
    fun aFailedWriteHealsTheFileWithTheWholeLibrary() {
        val fake = Fake()
        val store = TagStore(fake, direct)
        fake.failApply = true
        val beach = store.create("beach")!!
        assertEquals(1, fake.rewrites)
        assertEquals(listOf(beach), fake.stored!!.tags)
        // The app kept working with what it had.
        assertEquals(listOf("beach"), store.flow.value.tags.map { it.name })
    }

    @Test
    fun theStoreIsHealthyOnlyWhileTheTagsAreReadableAndEverythingIsOnDisk() {
        assertFalse(TagStore(Fake(stored = null), direct, loadAttempts = 1, retryPauseMs = 0).healthy)
        val fake = Fake(failApply = true, failRewrite = true)
        val store = TagStore(fake, direct, loadAttempts = 1)
        assertTrue(store.healthy)
        store.create("beach")
        assertFalse("a change that is only on screen", store.healthy)
        fake.failApply = false
        fake.failRewrite = false
        store.create("sea")
        assertTrue("a rewrite that worked heals it", store.healthy)
    }

    @Test
    fun remapIsOnDiskWhenItReturns() {
        val fake = Fake()
        val worker = Executors.newSingleThreadExecutor()
        try {
            val store = TagStore(fake, worker)
            val beach = store.create("beach")!!
            store.update { it.addTags(listOf(a), listOf(beach.id)) }
            val heic = item(40, name = "a.heic", size = 5)
            val change = TagIdChange(a.id, heic.id, FilePrint(a.name, a.relativePath, a.sizeBytes), FilePrint(heic.name, heic.relativePath, heic.sizeBytes))
            val moved = store.remap(listOf(change))
            assertEquals(RemapResult.Moved(1), moved)
            assertTrue(moved.canTrashOriginal)
            // Written already: no waiting for the background thread.
            val last = fake.applied.last().single() as TagOp.PutFile
            assertEquals(heic.id, last.file.key.id)
            // Nothing left to move the second time: still fine to go on with the original.
            assertEquals(RemapResult.Moved(0), store.remap(listOf(change)))
        } finally {
            worker.shutdown()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun aRemapThatCouldNotBeWrittenSaysSoAndTheOriginalIsKept() {
        val fake = Fake()
        val store = TagStore(fake, direct)
        val beach = store.create("beach")!!
        store.update { it.addTags(listOf(a), listOf(beach.id)) }
        fake.failApply = true
        fake.failRewrite = true
        val heic = item(40, name = "a.heic", size = 5)
        val result = store.remap(listOf(TagIdChange(a.id, heic.id, FilePrint(a.name, a.relativePath, a.sizeBytes), FilePrint(heic.name, heic.relativePath, heic.sizeBytes))))
        // The tags moved on screen, but they are not on disk: the caller must not trash the original on this.
        assertEquals(RemapResult.NotSaved(1), result)
        assertFalse(result.canTrashOriginal)
        assertEquals(listOf("beach"), store.library.tagsOf(heic).map { it.name })
        // A write that fails and is healed by the full rewrite is saved.
        fake.failRewrite = false
        val again = item(41, name = "a2.heic", size = 6)
        val healed = store.remap(listOf(TagIdChange(heic.id, again.id, FilePrint(heic.name, heic.relativePath, heic.sizeBytes), FilePrint(again.name, again.relativePath, again.sizeBytes))))
        assertEquals(RemapResult.Moved(1), healed)
    }

    @Test
    fun aChangeThatCouldNotBeWrittenIsWrittenWithTheNextWriteThatWorksAndUntilThenRemapIsNotSaved() {
        val fake = Fake()
        val store = TagStore(fake, direct)
        val beach = store.create("beach")!!
        store.update { it.addTags(listOf(a), listOf(beach.id)) }
        // The disk is full for this change: the write and the full rewrite both fail.
        fake.failApply = true
        fake.failRewrite = true
        store.update { it.setStars(listOf(a), 5) }
        // It comes back, and a small, unrelated write succeeds: the lost change must go out with it, not be forgotten.
        fake.failApply = false
        fake.failRewrite = false
        val rewritesBefore = fake.rewrites
        store.update { it.create("sea") }
        assertTrue("a full rewrite carries the change that was lost", fake.rewrites > rewritesBefore)
        assertEquals(5, fake.stored!!.starsOf(a))
        assertEquals(listOf("beach", "sea"), fake.stored!!.tags.map { it.name })
        // Clean again: the next write is an ordinary small one.
        val appliedBefore = fake.applied.size
        store.update { it.create("zoo") }
        assertEquals(appliedBefore + 1, fake.applied.size)
    }

    @Test
    fun remapIsNeverMovedWhileAnEarlierChangeIsStillOnlyInMemory() {
        val fake = Fake()
        val store = TagStore(fake, direct)
        val beach = store.create("beach")!!
        store.update { it.addTags(listOf(a), listOf(beach.id)) }
        fake.failApply = true
        fake.failRewrite = true
        store.update { it.setStars(listOf(a), 2) }
        // The disk comes back for a moment, but only for plain writes: the remap's own write succeeds as a rewrite or not at all.
        fake.failApply = false
        val heic = item(40, name = "a.heic", size = 5)
        val change = TagIdChange(a.id, heic.id, FilePrint(a.name, a.relativePath, a.sizeBytes), FilePrint(heic.name, heic.relativePath, heic.sizeBytes))
        assertEquals(RemapResult.NotSaved(1), store.remap(listOf(change)))
        // Once the rewrite can succeed, the tags (with the stars lost earlier) are all on disk and the result says so.
        fake.failRewrite = false
        val again = item(41, name = "a2.heic", size = 6)
        val second = store.remap(listOf(TagIdChange(heic.id, again.id, FilePrint(heic.name, heic.relativePath, heic.sizeBytes), FilePrint(again.name, again.relativePath, again.sizeBytes))))
        assertEquals(RemapResult.Moved(1), second)
        assertEquals(2, fake.stored!!.starsOf(again))
    }

    @Test
    fun undoingADeleteWritesTheReverseOperationsToDisk() {
        val fake = Fake()
        val store = TagStore(fake, direct)
        val beach = store.create("beach")!!
        store.update { it.addTags(listOf(a, b), listOf(beach.id)) }
        val deleted = store.update { it.delete(beach.id) }!!
        assertTrue(store.library.tags.isEmpty())
        val writesBefore = fake.applied.size
        val undone = store.undo(deleted.undo!!)
        assertEquals(listOf("beach"), store.library.tagsOf(a).map { it.name })
        assertEquals(beach.id, store.library.tags.single().id)
        // Written as operations on the file (tag, entries), not as a rewrite of everything.
        assertEquals(writesBefore + 1, fake.applied.size)
        assertEquals(0, fake.rewrites)
        assertTrue(undone!!.ops.any { it is TagOp.PutTag })
        // Nothing left to undo the second time.
        assertNull(store.undo(deleted.undo!!))
    }

    @Test
    fun anEditOffTheCallersThreadIsTheSameChangeAndSurvivesTheCallerGoing() {
        val fake = Fake()
        val store = TagStore(fake, direct)
        val beach = store.create("beach")!!
        val change = kotlinx.coroutines.runBlocking { store.edit { it.addTags(listOf(a), listOf(beach.id)) } }
        assertEquals(listOf("beach"), store.library.tagsOf(a).map { it.name })
        assertNotNull(change!!.undo)
        // Its lookups are ready before anyone reads them (built on the thread that edited).
        assertEquals(listOf("beach"), store.flow.value.tagsOf(a).map { it.name })
    }

    @Test
    fun reconcileUsesTheClockAndWritesOnlyAChange() {
        val fake = Fake()
        var now = 1_000L
        val store = TagStore(fake, direct, clock = { now })
        val beach = store.create("beach")!!
        val c = item(3, name = "c.jpg", size = 13)
        store.update { it.addTags(listOf(a, b, c), listOf(beach.id)) }
        val before = fake.applied.size
        assertFalse(store.reconcile(listOf(a, b, c), emptyList()))
        assertEquals(before, fake.applied.size)
        assertTrue(store.reconcile(listOf(b, c), emptyList()))
        assertEquals(1_000L, store.flow.value.entryOf(a)!!.missingSinceMs)
        now += TagLibrary.PRUNE_GRACE_MS
        // The volumes could not be read: nothing is forgotten, however long it has been.
        assertFalse(store.reconcile(listOf(b, c), emptyList()))
        assertNotNull(store.flow.value.entryOf(a))
        assertTrue(store.reconcile(listOf(b, c), emptyList(), mounted = setOf("external_primary")))
        assertNull(store.flow.value.entryOf(a))
    }

    @Test
    fun reconcileHandsTheMountedVolumesOn() {
        val fake = Fake()
        val store = TagStore(fake, direct)
        val beach = store.create("beach")!!
        store.update { it.addTags(listOf(a), listOf(beach.id)) }
        assertTrue(store.reconcile(listOf(a, b), emptyList(), mounted = setOf("external_primary", "sd")))
        assertEquals(setOf("external_primary", "sd"), store.library.volumes)
        assertTrue(fake.applied.last().any { it is TagOp.SetVolumes })
    }
}
