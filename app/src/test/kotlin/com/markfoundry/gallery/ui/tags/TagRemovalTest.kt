package com.markfoundry.gallery.ui.tags

import com.markfoundry.gallery.data.TagPersistence
import com.markfoundry.gallery.data.TagStore
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.TagLibrary
import com.markfoundry.gallery.domain.TagOp
import java.util.concurrent.Executor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagRemovalTest {
    private class Memory : TagPersistence {
        override fun load(): TagLibrary = TagLibrary.EMPTY
        override fun apply(ops: List<TagOp>) = Unit
        override fun rewrite(library: TagLibrary) = Unit
    }

    private val a = item(1, name = "a.jpg", size = 11)
    private val b = item(2, name = "b.jpg", size = 12)
    private val store = TagStore(Memory(), Executor { it.run() }, loadAttempts = 1)

    private fun tagged(vararg on: com.markfoundry.gallery.data.MediaItem): Long {
        val tag = store.create("goa")!!
        store.update { it.addTags(on.toList(), listOf(tag.id)) }
        return tag.id
    }

    @Test
    fun removeThenUndoPutsTheTagBackOnThatPhotoOnly() = runBlocking {
        val id = tagged(a, b)
        val undo = store.removeWithUndo(a, id)
        assertNotNull(undo)
        assertTrue(store.library.tagsOf(a).isEmpty())
        assertEquals(listOf("goa"), store.library.tagsOf(b).map { it.name })
        undo!!()
        assertEquals(listOf("goa"), store.library.tagsOf(a).map { it.name })
        assertEquals(listOf("goa"), store.library.tagsOf(b).map { it.name })
    }

    @Test
    fun undoKeepsWhatWasDoneMeanwhile() = runBlocking {
        val id = tagged(a)
        val undo = store.removeWithUndo(a, id)!!
        store.update { it.setStars(listOf(a), 4) }
        undo()
        assertEquals(listOf("goa"), store.library.tagsOf(a).map { it.name })
        assertEquals(4, store.library.starsOf(a))
    }

    @Test
    fun aTagThatWasNotOnThePhotoHasNothingToUndo() = runBlocking {
        val id = tagged(b)
        assertNull(store.removeWithUndo(a, id))
        assertEquals(listOf("goa"), store.library.tagsOf(b).map { it.name })
    }
}
