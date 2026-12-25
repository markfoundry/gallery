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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TagStoreTest {
    /** Keeps what is written as a library (the way the database would), and can be told to fail. */
    private class Fake(var stored: TagLibrary? = TagLibrary.EMPTY, var failApply: Boolean = false) : TagPersistence {
        val applied = ArrayList<List<TagOp>>()
        var rewrites = 0

        override fun load(): TagLibrary? = stored

        override fun apply(ops: List<TagOp>) {
            if (failApply) throw IllegalStateException("disk full")
            applied += ops
        }

        override fun rewrite(library: TagLibrary) {
            rewrites++
            stored = library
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
    fun aFileThatCannotBeReadMeansNoTagsAndTheAppGoesOn() {
        val store = TagStore(Fake(stored = null), direct)
        assertTrue(store.flow.value.isEmpty)
        val tag = store.create("beach")
        assertEquals("beach", tag!!.name)
        assertEquals(listOf("beach"), store.flow.value.tags.map { it.name })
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
        assertTrue(fake.applied[0].single() is TagOp.PutTag)
        assertEquals(2, fake.applied[1].size)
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
            assertEquals(1, moved)
            // Written already: no waiting for the background thread.
            val last = fake.applied.last().single() as TagOp.PutFile
            assertEquals(heic.id, last.file.key.id)
            assertEquals(a.id, last.replacing)
            assertEquals(0, store.remap(listOf(change)))
        } finally {
            worker.shutdown()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun restoringAnEarlierLibraryPutsItBackOnScreenAndOnDisk() {
        val fake = Fake()
        val store = TagStore(fake, direct)
        val beach = store.create("beach")!!
        store.update { it.addTags(listOf(a, b), listOf(beach.id)) }
        val before = store.library
        store.update { it.delete(beach.id) }
        assertTrue(store.library.tags.isEmpty())
        store.restore(before)
        assertSame(before, store.library)
        assertEquals(before, fake.stored)
        assertEquals(listOf("beach"), store.library.tagsOf(a).map { it.name })
    }

    @Test
    fun reconcileUsesTheClockAndWritesOnlyAChange() {
        val fake = Fake()
        var now = 1_000L
        val store = TagStore(fake, direct) { now }
        val beach = store.create("beach")!!
        store.update { it.addTags(listOf(a), listOf(beach.id)) }
        val before = fake.applied.size
        assertFalse(store.reconcile(listOf(a, b), emptyList()))
        assertEquals(before, fake.applied.size)
        assertTrue(store.reconcile(listOf(b), emptyList()))
        assertEquals(1_000L, store.flow.value.entryOf(a)!!.missingSinceMs)
        now += TagLibrary.PRUNE_GRACE_MS
        assertTrue(store.reconcile(listOf(b), emptyList()))
        assertNull(store.flow.value.entryOf(a))
    }
}
