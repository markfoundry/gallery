package com.markfoundry.gallery.domain

import com.markfoundry.gallery.domain.OrganizeFixtures.item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TagsTest {
    private val a = item(1, name = "a.jpg", size = 101)
    private val b = item(2, name = "b.jpg", size = 102)
    private val c = item(3, name = "c.jpg", size = 103)

    /** [name] made in [lib]; returns the library and the tag. */
    private fun made(lib: TagLibrary, name: String): Pair<TagLibrary, Tag> {
        val ch = lib.create(name)!!
        return ch.library to ch.tag!!
    }

    // --- Names ---

    @Test
    fun namesAreCleanedBeforeTheyAreKept() {
        assertEquals("road trip", TagNames.clean("  #road   trip \n"))
        assertEquals("beach", TagNames.clean("##beach"))
        assertEquals("", TagNames.clean(" # "))
        assertEquals(TagNames.MAX, TagNames.clean("x".repeat(TagNames.MAX + 20)).length)
        assertEquals("ab", TagNames.clean("a\u0000\u0007b"))
    }

    @Test
    fun aTagNameIsUniqueWithoutRegardToCase() {
        val (lib, beach) = made(TagLibrary.EMPTY, "Beach")
        assertEquals("You already have a tag called “beach”", lib.nameProblem("beach"))
        assertEquals("Give the tag a name", lib.nameProblem("  "))
        assertNull(lib.nameProblem("Sea"))
        // Creating it again hands back the one that exists and changes nothing.
        val again = lib.create("BEACH")!!
        assertEquals(beach, again.tag)
        assertSame(lib, again.library)
        assertTrue(again.ops.isEmpty())
        assertEquals(beach, lib.named("bEaCh"))
        // Letters that are not ASCII fold too (SQLite's NOCASE would not).
        val (lib2, cafe) = made(lib, "Café")
        assertEquals(cafe, lib2.named("CAFÉ"))
    }

    @Test
    fun tagsAreListedByNameAndGetIncreasingIds() {
        var lib = TagLibrary.EMPTY
        val ids = listOf("zoo", "Apple", "mango").map { n -> made(lib, n).also { lib = it.first }.second.id }
        assertEquals(listOf("Apple", "mango", "zoo"), lib.tags.map { it.name })
        assertEquals(ids.sorted(), ids)
        assertEquals(3, ids.toSet().size)
    }

    @Test
    fun renameKeepsTheTagAndRefusesAnotherTagsName() {
        var lib = TagLibrary.EMPTY
        val (l1, beach) = made(lib, "beach")
        val (l2, sea) = made(l1, "sea")
        lib = l2
        assertNull(lib.rename(sea.id, "BEACH"))
        // Only the case changes: allowed, it is the same tag.
        val cased = lib.rename(beach.id, "Beach")!!
        assertEquals("Beach", cased.library.tag(beach.id)!!.name)
        assertEquals(listOf(TagOp.PutTag(Tag(beach.id, "Beach", 0))), cased.ops)
        assertEquals("Shore", lib.rename(beach.id, " #Shore ")!!.library.tag(beach.id)!!.name)
        assertNull(lib.rename(beach.id, "   "))
    }

    @Test
    fun recolourClampsToThePalette() {
        val (lib, t) = made(TagLibrary.EMPTY, "x")
        assertEquals(3, lib.recolour(t.id, 3).library.tag(t.id)!!.colour)
        assertEquals(0, lib.recolour(t.id, -4).library.tag(t.id)!!.colour)
        assertEquals(ColourLabels.COUNT, lib.recolour(t.id, 99).library.tag(t.id)!!.colour)
    }

    // --- Tagging ---

    @Test
    fun tagsAreAddedAndRemovedPerPhoto() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val (l2, family) = made(l1, "family")
        val tagged = l2.addTags(listOf(a, b), listOf(beach.id)).library.addTags(listOf(a), listOf(family.id)).library
        assertEquals(listOf("beach", "family"), tagged.tagsOf(a).map { it.name })
        assertEquals(listOf("beach"), tagged.tagsOf(b).map { it.name })
        assertTrue(tagged.tagsOf(c).isEmpty())
        val less = tagged.removeTags(listOf(a), listOf(beach.id)).library
        assertEquals(listOf("family"), less.tagsOf(a).map { it.name })
        assertEquals(listOf("beach"), less.tagsOf(b).map { it.name })
    }

    @Test
    fun anUnknownTagIdIsIgnored() {
        val (lib, beach) = made(TagLibrary.EMPTY, "beach")
        val ch = lib.addTags(listOf(a), listOf(beach.id, 999L))
        assertEquals(listOf("beach"), ch.library.tagsOf(a).map { it.name })
        val none = lib.addTags(listOf(a), listOf(999L))
        assertSame(lib, none.library)
        assertTrue(none.ops.isEmpty())
    }

    @Test
    fun addingWhatIsThereAlreadyChangesNothing() {
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val once = l.addTags(listOf(a), listOf(beach.id)).library
        val twice = once.addTags(listOf(a), listOf(beach.id))
        assertSame(once, twice.library)
        assertTrue(twice.ops.isEmpty())
        val rem = once.removeTags(listOf(b), listOf(beach.id))
        assertSame(once, rem.library)
    }

    @Test
    fun removingTheLastThingForgetsThePhoto() {
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val once = l.addTags(listOf(a), listOf(beach.id)).library
        val gone = once.removeTags(listOf(a), listOf(beach.id))
        assertEquals(listOf<TagOp>(TagOp.DeleteFiles(listOf(a.id))), gone.ops)
        assertTrue(gone.library.entriesFor(listOf(a)).all { it == null })
        // A rating keeps the photo.
        val rated = once.setStars(listOf(a), 4).library.removeTags(listOf(a), listOf(beach.id))
        assertEquals(4, rated.library.starsOf(a))
        assertTrue(rated.ops.single() is TagOp.PutFile)
    }

    @Test
    fun manyPhotosShowMixedTagsAndOneTapSettlesThem() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val (l2, family) = made(l1, "family")
        val (l3, food) = made(l2, "food")
        val lib = l3.addTags(listOf(a, b, c), listOf(beach.id)).library.addTags(listOf(a), listOf(family.id)).library
        val states = lib.states(listOf(a, b, c))
        assertEquals(Holds.ALL, states[beach.id])
        assertEquals(Holds.SOME, states[family.id])
        assertNull(states[food.id])
        assertEquals(Holds.NONE, TagSheetLogic.holds(states, food.id))
        // Mixed or none: tapping adds to every photo; all: tapping removes from every photo.
        assertTrue(TagSheetLogic.adds(Holds.NONE))
        assertTrue(TagSheetLogic.adds(Holds.SOME))
        assertFalse(TagSheetLogic.adds(Holds.ALL))
        val settled = lib.addTags(listOf(a, b, c), listOf(family.id)).library
        assertEquals(Holds.ALL, settled.states(listOf(a, b, c))[family.id])
        val cleared = settled.removeTags(listOf(a, b, c), listOf(beach.id)).library
        assertNull(cleared.states(listOf(a, b, c))[beach.id])
        assertEquals(Holds.ALL, cleared.states(listOf(a, b, c))[family.id])
    }

    @Test
    fun ratingsAndLabelsAreSetForManyAndReadBackAsCommonOrMixed() {
        var lib = TagLibrary.EMPTY.setStars(listOf(a, b), 4).library
        assertEquals(4, lib.starsOf(a))
        assertEquals(4, lib.commonStars(listOf(a, b)))
        assertNull(lib.commonStars(listOf(a, b, c)))
        assertEquals(0, lib.commonStars(listOf(c)))
        lib = lib.setStars(listOf(b), 9).library
        assertEquals(5, lib.starsOf(b))
        lib = lib.setStars(listOf(b), -3).library
        assertEquals(0, lib.starsOf(b))
        lib = lib.setLabel(listOf(a, c), 2).library
        assertEquals(2, lib.labelOf(c))
        assertEquals(2, lib.commonLabel(listOf(a, c)))
        assertNull(lib.commonLabel(listOf(a, b)))
        // A photo with no rating and no label left is forgotten.
        val cleared = lib.setLabel(listOf(c), 0).library
        assertTrue(cleared.entriesFor(listOf(c)).all { it == null })
    }

    // --- Deleting and merging ---

    @Test
    fun deletingATagNeverTouchesPhotosOnlyTheirTags() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val (l2, family) = made(l1, "family")
        val lib = l2.addTags(listOf(a, b), listOf(beach.id)).library.addTags(listOf(a), listOf(family.id)).library.setStars(listOf(b), 3).library
        val ch = lib.delete(beach.id)
        assertNull(ch.library.tag(beach.id))
        assertEquals(listOf("family"), ch.library.tagsOf(a).map { it.name })
        // b keeps its rating, so it stays: only photos left with nothing are forgotten.
        assertEquals(3, ch.library.starsOf(b))
        assertTrue(ch.ops.first() == TagOp.DeleteTag(beach.id))
        assertTrue(ch.ops.none { it is TagOp.DeleteFiles })
        val emptied = ch.library.delete(family.id)
        assertTrue(emptied.ops.any { it == TagOp.DeleteFiles(listOf(a.id)) })
        assertTrue(emptied.library.tags.isEmpty())
    }

    @Test
    fun mergingMovesEveryPhotoToTheOtherTagOnce() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val (l2, sea) = made(l1, "sea")
        val lib = l2.addTags(listOf(a, b), listOf(beach.id)).library.addTags(listOf(b, c), listOf(sea.id)).library
        val ch = lib.merge(beach.id, sea.id)!!
        assertNull(ch.library.tag(beach.id))
        assertEquals("sea", ch.library.tag(sea.id)!!.name)
        for (p in listOf(a, b, c)) assertEquals(listOf("sea"), ch.library.tagsOf(p).map { it.name })
        assertEquals(3, ch.library.counts(listOf(a, b, c))[sea.id])
        assertTrue(ch.ops.contains(TagOp.DeleteTag(beach.id)))
        assertNull(lib.merge(beach.id, beach.id))
        assertNull(lib.merge(beach.id, 999L))
    }

    // --- Finding photos ---

    @Test
    fun photosWithATagAndTheCountsComeFromTheLiveLibrary() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val (l2, family) = made(l1, "family")
        val lib = l2.addTags(listOf(a, b), listOf(beach.id)).library.addTags(listOf(b), listOf(family.id)).library
        assertEquals(listOf(2L, 1L), lib.itemsWith(beach.id, listOf(c, b, a)).map { it.id })
        // A tagged photo that is not in the list (in the Trash, say) is not counted.
        assertEquals(mapOf(beach.id to 1, family.id to 1), lib.counts(listOf(b, c)))
        assertEquals(emptyList<Long>(), lib.itemsWith(999L, listOf(a)).map { it.id })
    }

    @Test
    fun theTagListHasEveryTagWithItsCountAndNewestPhoto() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val (l2, family) = made(l1, "family")
        val (l3, unused) = made(l2, "unused")
        val lib = l3.addTags(listOf(a, b), listOf(beach.id)).library.addTags(listOf(b), listOf(family.id)).library
        // The library is newest first: c, b, a.
        val s = lib.summaries(listOf(c, b, a))
        assertEquals(listOf("beach", "family", "unused"), s.map { it.tag.name })
        assertEquals(listOf(2, 1, 0), s.map { it.count })
        assertEquals(listOf<Long?>(2L, 2L, null), s.map { it.cover?.id })
        assertEquals(unused.id, s.last().tag.id)
        // With nothing in the library every tag is empty.
        assertEquals(listOf(0, 0, 0), lib.summaries(emptyList()).map { it.count })
    }

    @Test
    fun aPhotoIsFoundByItsFilePrintWhenItsIdChanged() {
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = l.addTags(listOf(a), listOf(beach.id)).library
        // MediaStore was rebuilt: same folder, name and size under a new id.
        val renumbered = a.copy(id = 77)
        assertEquals(listOf("beach"), lib.tagsOf(renumbered).map { it.name })
        // Another file now has the old id (different name and size): it does not take the tags.
        val stranger = item(1, name = "other.jpg", size = 5)
        assertTrue(lib.tagsOf(stranger).isEmpty())
        // Tagging the renumbered photo again re-keys the entry to the new id and writes it as a replacement.
        val ch = lib.addTags(listOf(renumbered), listOf(beach.id))
        val put = ch.ops.single() as TagOp.PutFile
        assertEquals(77L, put.file.key.id)
        assertEquals(1L, put.replacing)
    }

    @Test
    fun anEditInPlaceKeepsTheTagsByIdWhenNameAndFolderMatch() {
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = l.addTags(listOf(a), listOf(beach.id)).library
        assertEquals(listOf("beach"), lib.tagsOf(a.copy(sizeBytes = 999)).map { it.name })
        assertTrue(lib.tagsOf(a.copy(sizeBytes = 999, name = "z.jpg")).isEmpty())
    }

    // --- Moving a photo to another file ---

    private fun print(item: com.markfoundry.gallery.data.MediaItem) = FilePrint(item.name, item.relativePath, item.sizeBytes)

    @Test
    fun remapMovesTagsStarsAndLabelToTheNewFile() {
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = l.addTags(listOf(a), listOf(beach.id)).library.setStars(listOf(a), 5).library.setLabel(listOf(a), 3).library
        val heic = item(40, name = "a.heic", size = 55)
        val change = TagIdChange(a.id, heic.id, print(a), print(heic))
        val ch = lib.remap(listOf(change))
        assertEquals(listOf("beach"), ch.library.tagsOf(heic).map { it.name })
        assertEquals(5, ch.library.starsOf(heic))
        assertEquals(3, ch.library.labelOf(heic))
        assertTrue(ch.library.tagsOf(a).isEmpty())
        val put = ch.ops.single() as TagOp.PutFile
        assertEquals(heic.id, put.file.key.id)
        assertEquals(a.id, put.replacing)
        // Again (a restart may apply a change twice): nothing happens.
        val twice = ch.library.remap(listOf(change))
        assertSame(ch.library, twice.library)
        assertTrue(twice.ops.isEmpty())
        // Undo all: the JPG gets everything back.
        val back = ch.library.remap(listOf(change.reversed()))
        assertEquals(listOf("beach"), back.library.tagsOf(a).map { it.name })
        assertEquals(5, back.library.starsOf(a))
    }

    @Test
    fun remapOnlyMovesTheEntryOfThatFile() {
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = l.addTags(listOf(a), listOf(beach.id)).library
        // The id is a's, but the change says it was another file (an id MediaStore gave to something else).
        val wrong = TagIdChange(a.id, 40, FilePrint("other.jpg", "DCIM/Camera/", 9), FilePrint("other.heic", "DCIM/Camera/", 4))
        val ch = lib.remap(listOf(wrong))
        assertSame(lib, ch.library)
    }

    @Test
    fun remapMergesWhenTheNewFileAlreadyHasTagsOfItsOwn() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val (l2, family) = made(l1, "family")
        val heic = item(40, name = "a.heic", size = 55)
        val lib = l2.addTags(listOf(a), listOf(beach.id)).library.addTags(listOf(heic), listOf(family.id)).library.setStars(listOf(a), 2).library
        val ch = lib.remap(listOf(TagIdChange(a.id, heic.id, print(a), print(heic))))
        assertEquals(listOf("beach", "family"), ch.library.tagsOf(heic).map { it.name })
        assertEquals(2, ch.library.starsOf(heic))
        assertTrue(ch.library.tagsOf(a).isEmpty())
    }

    // --- Staying in step with the library ---

    private val day = 24L * 60 * 60 * 1000

    @Test
    fun reconcileMarksWhatVanishedAndDropsItAfterTheGrace() {
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = l.addTags(listOf(a, b), listOf(beach.id)).library
        val first = lib.reconcile(listOf(a, c), emptyList(), nowMs = 1_000)!!
        assertEquals(1_000L, first.library.entryOf(b)!!.missingSinceMs)
        assertEquals(0L, first.library.entryOf(a)!!.missingSinceMs)
        // Back before the grace is over: the mark clears.
        val back = first.library.reconcile(listOf(a, b), emptyList(), nowMs = 2_000)!!
        assertEquals(0L, back.library.entryOf(b)!!.missingSinceMs)
        // Still gone after the grace: dropped, and only then.
        assertNull(first.library.reconcile(listOf(a, c), emptyList(), nowMs = 1_000 + TagLibrary.PRUNE_GRACE_MS - 1))
        val dropped = first.library.reconcile(listOf(a, c), emptyList(), nowMs = 1_000 + TagLibrary.PRUNE_GRACE_MS)!!
        assertTrue(dropped.library.entriesFor(listOf(b)).all { it == null })
        assertEquals(listOf<TagOp>(TagOp.DeleteFiles(listOf(b.id))), dropped.ops)
        assertTrue(day * 30 == TagLibrary.PRUNE_GRACE_MS)
    }

    @Test
    fun aPhotoInTheTrashIsStillThere() {
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = l.addTags(listOf(a, b), listOf(beach.id)).library
        val ch = lib.reconcile(listOf(a, c), listOf(b), nowMs = 5 * day)
        // Nothing to write: a is seen, b is in the Trash.
        assertNull(ch)
    }

    @Test
    fun reconcileFollowsAPhotoToItsNewIdAndAnEmptyReadDropsNothing() {
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = l.addTags(listOf(a), listOf(beach.id)).library
        val renumbered = a.copy(id = 77)
        val ch = lib.reconcile(listOf(renumbered, c), emptyList(), nowMs = 1_000)!!
        val put = ch.ops.single() as TagOp.PutFile
        assertEquals(77L, put.file.key.id)
        assertEquals(1L, put.replacing)
        assertEquals(listOf("beach"), ch.library.tagsOf(renumbered).map { it.name })
        assertNull(lib.reconcile(emptyList(), emptyList(), nowMs = 100 * day))
        assertNull(TagLibrary.EMPTY.reconcile(listOf(a), emptyList(), nowMs = 1))
    }

    @Test
    fun aPassThatWouldDropManyDropsNone() {
        var lib = TagLibrary.EMPTY
        val (l, t) = made(lib, "x")
        lib = l
        val many = (1L..120L).map { item(it, name = "p$it.jpg", size = 1000 + it) }
        lib = lib.addTags(many, listOf(t.id)).library
        val gone = lib.reconcile(listOf(item(500, name = "z.jpg", size = 1)), emptyList(), nowMs = 1_000)!!.library
        // Every photo is now marked missing; a later pass past the grace would drop 120 of 120: held.
        val later = gone.reconcile(listOf(item(500, name = "z.jpg", size = 1)), emptyList(), nowMs = 1_000 + TagLibrary.PRUNE_GRACE_MS)
        assertTrue(later == null || later.ops.none { it is TagOp.DeleteFiles })
        assertEquals(120, gone.counts(many)[t.id])
    }

    // --- Big libraries ---

    @Test
    fun fiftyThousandPhotosFindATagsPhotosQuickly() {
        val library = (1L..50_000L).map { item(it, name = "IMG_$it.jpg", size = 10_000 + it) }
        var lib = TagLibrary.EMPTY
        val (l, beach) = made(lib, "beach")
        val (l2, other) = made(l, "other")
        lib = l2
        lib = lib.addTags(library.filter { it.id % 25 == 0L }, listOf(beach.id)).library
        lib = lib.addTags(library.filter { it.id % 40 == 0L }, listOf(other.id)).library
        // Warm up, then time.
        lib.itemsWith(beach.id, library)
        val t0 = System.nanoTime()
        val hits = lib.itemsWith(beach.id, library)
        val counts = lib.counts(library)
        val states = lib.states(library.take(1000))
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("TagsTest 50k: itemsWith + counts + states took $ms ms")
        assertEquals(2_000, hits.size)
        assertEquals(1_250, counts[other.id])
        assertNotNull(states)
        assertTrue("took $ms ms", ms < 1_500)
    }
}
