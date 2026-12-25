package com.markfoundry.gallery.domain

import com.markfoundry.gallery.domain.OrganizeFixtures.item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
        assertEquals(listOf<TagOp>(TagOp.DeleteFiles(listOf(once.entryOf(a)!!.fileId))), gone.ops)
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
        assertTrue(emptied.ops.any { it == TagOp.DeleteFiles(listOf(lib.entryOf(a)!!.fileId)) })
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
        // Tagging the renumbered photo again keeps its entry (same fileId) and re-keys it to the new id.
        val ch = lib.setStars(listOf(renumbered), 2)
        val put = ch.ops.filterIsInstance<TagOp.PutFile>().single()
        assertEquals(77L, put.file.key.id)
        assertEquals(lib.entryOf(a)!!.fileId, put.file.fileId)
        assertEquals(listOf("beach"), ch.library.tagsOf(renumbered).map { it.name })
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
        // The entry keeps its own fileId and takes the new id and print: one row updated in place.
        val put = ch.ops.single() as TagOp.PutFile
        assertEquals(heic.id, put.file.key.id)
        assertEquals(lib.entryOf(a)!!.fileId, put.file.fileId)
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
        // (A read that cannot say which volumes are mounted never drops: see the volume tests.)
        assertNull(first.library.reconcile(listOf(a, c), emptyList(), nowMs = 1_000 + TagLibrary.PRUNE_GRACE_MS))
        val dropped = first.library.reconcile(listOf(a, c), emptyList(), nowMs = 1_000 + TagLibrary.PRUNE_GRACE_MS, mounted = setOf("external_primary"))!!
        assertTrue(dropped.library.entriesFor(listOf(b)).all { it == null })
        assertEquals(listOf<TagOp>(TagOp.DeleteFiles(listOf(lib.entryOf(b)!!.fileId)), TagOp.SetVolumes(setOf("external_primary"))), dropped.ops)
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
        val ch = lib.reconcile(listOf(renumbered, c), emptyList(), nowMs = 1_000, mounted = setOf("external_primary"))!!
        val put = ch.ops.filterIsInstance<TagOp.PutFile>().single()
        assertEquals(77L, put.file.key.id)
        assertEquals(lib.entryOf(a)!!.fileId, put.file.fileId)
        assertEquals(listOf("beach"), ch.library.tagsOf(renumbered).map { it.name })
        assertNull(lib.reconcile(emptyList(), emptyList(), nowMs = 100 * day))
        assertNull(TagLibrary.EMPTY.reconcile(listOf(a), emptyList(), nowMs = 1))
    }

    @Test
    fun whileAVolumeIsOutOrUnknownAPhotoWithTheSamePrintOnAnotherVolumeDoesNotTakeAnEntryOver() {
        // The same folder, name and size on the card and on the phone: a print has no volume.
        val onCard = item(100, name = "x.jpg", size = 500)
        val onPhone = item(7, name = "x.jpg", size = 500)
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val tagged = tagged(l, beach, onCard)
        val both = setOf("external_primary", "card")
        val known = tagged.reconcile(listOf(onCard, onPhone), emptyList(), nowMs = 1_000, mounted = both)!!.library
        assertEquals(both, known.volumes)
        // The card is pulled: the phone's copy is another file, so the entry stays the card's, missing, and nothing drops it.
        val out = known.reconcile(listOf(onPhone), emptyList(), nowMs = 2_000, mounted = setOf("external_primary"))!!.library
        assertEquals(100L, out.entries.single().key.id)
        assertEquals(2_000L, out.entries.single().missingSinceMs)
        // The volumes not being known is the same.
        val unknown = known.reconcile(listOf(onPhone), emptyList(), nowMs = 2_000, mounted = null)!!.library
        assertEquals(100L, unknown.entries.single().key.id)
        // Nothing drops it however late, while the card is out.
        assertNull(out.reconcile(listOf(onPhone), emptyList(), nowMs = 2_000 + TagLibrary.PRUNE_GRACE_MS + 1, mounted = setOf("external_primary")))
        // The card is back: its own photo is found by its id again.
        val back = out.reconcile(listOf(onCard, onPhone), emptyList(), nowMs = 3_000, mounted = both)!!.library
        assertEquals(0L, back.entries.single().missingSinceMs)
        assertEquals(100L, back.entries.single().key.id)
        assertEquals(listOf("beach"), back.tagsOf(onCard).map { it.name })
    }

    // --- Ids that are never used twice ---

    @Test
    fun aTagIdIsNeverGivenTwiceNotEvenAfterTheNewestTagIsDeleted() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val (l2, sea) = made(l1, "sea")
        val gone = l2.delete(sea.id)
        val (l3, fresh) = made(gone.library, "fresh")
        assertTrue("a deleted tag's id must not come back", fresh.id > sea.id)
        assertEquals(setOf(beach.id, fresh.id), l3.tags.map { it.id }.toSet())
        // The counter is written with the tag, and what was written is enough to carry on after a restart.
        assertTrue(l3.nextTagId > fresh.id)
        assertTrue(l3.create("again")!!.ops.any { it is TagOp.SetCounters })
        val reloaded = TagLibrary.of(l3.tags, l3.entries, nextTagId = l3.nextTagId, nextFileId = l3.nextFileId)
        assertTrue(reloaded.create("next")!!.tag!!.id > fresh.id)
    }

    @Test
    fun aSavedCounterBelowTheIdsInUseIsRaisedPastThem() {
        val lib = TagLibrary.of(listOf(Tag(7, "x")), listOf(TaggedFile(40, TagKey(1, "DCIM/Camera/", "a.jpg", 5), setOf(7))), nextTagId = 1, nextFileId = 1)
        assertEquals(8L, lib.create("y")!!.tag!!.id)
        assertEquals(41L, lib.nextFileId)
    }

    // --- Names ---

    @Test
    fun aNameWithAnAccentIsTheSameNameHoweverItIsTyped() {
        val composed = "caf\u00e9"
        val decomposed = "cafe\u0301"
        val (lib, cafe) = made(TagLibrary.EMPTY, decomposed)
        // Kept in its composed form, and found by either.
        assertEquals(composed, cafe.name)
        assertEquals(cafe, lib.named(composed))
        assertEquals(cafe, lib.named(decomposed.uppercase()))
        val again = lib.create(composed)!!
        assertSame(lib, again.library)
        assertEquals("You already have a tag called “$composed”", lib.nameProblem(decomposed))
        assertEquals(composed, TagNames.clean(decomposed))
        assertEquals(TagNames.key(composed), TagNames.key(decomposed))
    }

    // --- The "a copy was kept" notice ---

    @Test
    fun theKeptCopyNoticeIsSetOnceAndDismissedOnce() {
        val shown = TagLibrary.EMPTY.setKeptCopy(true)!!
        assertTrue(shown.library.keptCopy)
        assertEquals(listOf<TagOp>(TagOp.SetKeptCopy(true)), shown.ops)
        assertNull(shown.library.setKeptCopy(true))
        val gone = shown.library.setKeptCopy(false)!!
        assertFalse(gone.library.keptCopy)
        assertNull(gone.library.setKeptCopy(false))
        // It survives every other change.
        val (l, beach) = made(shown.library, "beach")
        assertTrue(tagged(l, beach, a).keptCopy)
    }

    // --- Two photos, one id ---

    private fun tagged(lib: TagLibrary, tag: Tag, vararg items: com.markfoundry.gallery.data.MediaItem) = lib.addTags(items.toList(), listOf(tag.id)).library

    @Test
    fun twoPhotosThatSwapIdsEachKeepTheirOwnTagsAndAnEditCannotOverwriteTheOther() {
        // The same size on purpose: the id rule alone would take one for the other.
        val x = item(5, name = "x.jpg", size = 500)
        val y = item(6, name = "y.jpg", size = 500)
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val (l2, sea) = made(l1, "sea")
        val lib = tagged(tagged(l2, beach, x), sea, y)
        // A rebuild of MediaStore swaps their ids.
        val x2 = x.copy(id = 6)
        val y2 = y.copy(id = 5)
        assertEquals(listOf("beach"), lib.tagsOf(x2).map { it.name })
        assertEquals(listOf("sea"), lib.tagsOf(y2).map { it.name })
        // Editing x (now id 6, the id y's entry was saved under) leaves y's entry alone.
        val edited = lib.setStars(listOf(x2), 4)
        assertEquals(1, edited.ops.filterIsInstance<TagOp.PutFile>().size)
        assertEquals(4, edited.library.starsOf(x2))
        assertEquals(listOf("beach"), edited.library.tagsOf(x2).map { it.name })
        assertEquals(listOf("sea"), edited.library.tagsOf(y2).map { it.name })
        assertEquals(0, edited.library.starsOf(y2))
        assertEquals(2, edited.library.entries.size)
        // Clean-up follows both photos to their new ids; neither is ever missing, so neither is dropped.
        val mounted = setOf("external_primary")
        val rec = lib.reconcile(listOf(x2, y2), emptyList(), nowMs = 1_000, mounted = mounted)!!
        assertEquals(setOf(6L, 5L), rec.library.entries.map { it.key.id }.toSet())
        assertTrue(rec.library.entries.all { it.missingSinceMs == 0L })
        assertNull(rec.library.reconcile(listOf(x2, y2), emptyList(), nowMs = 1_000 + TagLibrary.PRUNE_GRACE_MS + 1, mounted = mounted))
        assertEquals(listOf("beach"), rec.library.tagsOf(x2).map { it.name })
    }

    @Test
    fun editingANewPhotoThatGotAnotherTaggedPhotosOldIdLeavesThatPhotosEntryAlone() {
        val old = item(1, name = "old.jpg", size = 11)
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = tagged(l, beach, old)
        // After a rebuild MediaStore gave id 1 to a different photo, and old.jpg has id 2.
        val newcomer = item(1, name = "new.png", size = 99)
        val moved = old.copy(id = 2)
        val edited = lib.setStars(listOf(newcomer), 3)
        assertEquals(3, edited.library.starsOf(newcomer))
        assertEquals(listOf("beach"), edited.library.tagsOf(moved).map { it.name })
        assertEquals(2, edited.library.entries.size)
        // One row written, and it is the newcomer's own: nothing of old.jpg's is replaced or deleted.
        val ops = edited.ops
        assertEquals(1, ops.filterIsInstance<TagOp.PutFile>().size)
        assertTrue(ops.none { it is TagOp.DeleteFiles })
        assertNotEquals(lib.entryOf(moved)!!.fileId, ops.filterIsInstance<TagOp.PutFile>().single().file.fileId)
    }

    @Test
    fun inOneBulkEditTwoPhotosNeverResolveToTheSameEntry() {
        // y's entry was saved under id 7. After a rebuild y has id 12 and a different new photo has id 7 and the same size.
        val y = item(7, name = "y.jpg", size = 500, path = "DCIM/Camera/")
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = tagged(l, beach, y)
        val y2 = y.copy(id = 12)
        val newcomer = item(7, name = "n.jpg", size = 500, path = "DCIM/Camera/")
        // The newcomer comes first, as it would in a newest-first selection; y still gets its own entry and tags.
        val edited = lib.setStars(listOf(newcomer, y2), 4)
        val puts = edited.ops.filterIsInstance<TagOp.PutFile>().map { it.file }
        assertEquals(2, puts.size)
        assertEquals(2, puts.map { it.fileId }.toSet().size)
        assertEquals(2, edited.library.entries.size)
        assertEquals(listOf("beach"), edited.library.tagsOf(y2).map { it.name })
        assertEquals(4, edited.library.starsOf(y2))
        assertTrue(edited.library.tagsOf(newcomer).isEmpty())
        assertEquals(4, edited.library.starsOf(newcomer))
        assertEquals(lib.entryOf(y2)!!.fileId, edited.library.entryOf(y2)!!.fileId)
        // And its Undo puts both back: y keeps its tag and loses the stars, the newcomer has nothing again.
        val back = edited.library.undo(edited.undo!!)!!.library
        assertEquals(1, back.entries.size)
        assertEquals(0, back.starsOf(y2))
        assertEquals(listOf("beach"), back.tagsOf(y2).map { it.name })
    }

    // --- Taking changes back ---

    @Test
    fun undoingADeleteBringsTheTagBackWithItsOwnIdAndItsPhotosAndLeavesTheTagMadeSince() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = tagged(l1, beach, a, b)
        val del = lib.delete(beach.id)
        // A tag made while the Undo was waiting: before, it took the deleted tag's id (the highest was reused).
        val (l3, fresh) = made(del.library, "fresh")
        assertNotEquals(beach.id, fresh.id)
        val undone = l3.undo(del.undo!!)!!.library
        assertEquals(beach, undone.tag(beach.id))
        assertEquals("fresh", undone.tag(fresh.id)!!.name)
        assertEquals(listOf("beach"), undone.tagsOf(a).map { it.name })
        assertEquals(listOf("beach"), undone.tagsOf(b).map { it.name })
        // Photos the delete forgot (nothing else was set on them) are made again.
        assertEquals(2, undone.entries.size)
    }

    @Test
    fun undoKeepsWhatChangedMeanwhile() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val (l2, sea) = made(l1, "sea")
        val lib = tagged(tagged(l2, beach, a), sea, a)
        val del = lib.delete(beach.id)
        // Meanwhile: a rename, a recolour, a rating, and the photo's file became a HEIC with another id.
        var now = del.library.rename(sea.id, "Shore")!!.library
        now = now.recolour(sea.id, 3).library
        now = now.setStars(listOf(a), 2).library
        val heic = item(40, name = "a.heic", size = 55)
        now = now.remap(listOf(TagIdChange(a.id, heic.id, FilePrint(a.name, a.relativePath, a.sizeBytes), FilePrint(heic.name, heic.relativePath, heic.sizeBytes)))).library
        val undone = now.undo(del.undo!!)!!.library
        assertEquals(Tag(sea.id, "Shore", 3), undone.tag(sea.id))
        // The tags go back on the photo where it is now, not on the old file.
        assertEquals(listOf("beach", "Shore"), undone.tagsOf(heic).map { it.name })
        assertEquals(2, undone.starsOf(heic))
        assertTrue(undone.tagsOf(a).isEmpty())
        assertEquals(1, undone.entries.size)
    }

    @Test
    fun undoingAMergeMovesBackOnlyThePhotosThatWereMoved() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val (l2, sea) = made(l1, "sea")
        // a: beach only, b: both, c: sea only.
        val lib = tagged(tagged(l2, beach, a, b), sea, b, c)
        val merged = lib.merge(beach.id, sea.id)!!
        for (p in listOf(a, b, c)) assertEquals(listOf("sea"), merged.library.tagsOf(p).map { it.name })
        val back = merged.library.undo(merged.undo!!)!!.library
        assertEquals(listOf("beach"), back.tagsOf(a).map { it.name })
        assertEquals(listOf("beach", "sea"), back.tagsOf(b).map { it.name })
        assertEquals(listOf("sea"), back.tagsOf(c).map { it.name })
        assertEquals(beach, back.tag(beach.id))
    }

    @Test
    fun undoingABulkRatingPutsBackEachPhotosOwnRating() {
        val lib = TagLibrary.EMPTY.setStars(listOf(a), 2).library.setStars(listOf(b), 4).library
        val all = lib.setStars(listOf(a, b, c), 5)
        assertEquals(listOf(5, 5, 5), listOf(a, b, c).map { all.library.starsOf(it) })
        val back = all.library.undo(all.undo!!)!!.library
        assertEquals(listOf(2, 4, 0), listOf(a, b, c).map { back.starsOf(it) })
        // The photo the edit made an entry for is forgotten again.
        assertEquals(2, back.entries.size)
        assertNull("undone twice does nothing more", back.undo(all.undo!!))
    }

    @Test
    fun undoingABulkEditLeavesAChangeMadeAfterIt() {
        val lib = TagLibrary.EMPTY
        val all = lib.setStars(listOf(a, b), 5)
        val later = all.library.setStars(listOf(a), 1).library
        val back = later.undo(all.undo!!)!!.library
        // a was rated again after the bulk edit: that stays. b still had the bulk rating: it is undone.
        assertEquals(1, back.starsOf(a))
        assertEquals(0, back.starsOf(b))
    }

    @Test
    fun undoingATagAddRemovesItOnlyFromWhatGotIt() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = tagged(l1, beach, a)
        val added = lib.addTags(listOf(a, b), listOf(beach.id))
        val back = added.library.undo(added.undo!!)
        // a already had it, so the add did nothing to a: only b's entry goes.
        assertEquals(listOf("beach"), back!!.library.tagsOf(a).map { it.name })
        assertTrue(back.library.tagsOf(b).isEmpty())
        val removed = lib.removeTags(listOf(a), listOf(beach.id))
        val restored = removed.library.undo(removed.undo!!)!!.library
        assertEquals(listOf("beach"), restored.tagsOf(a).map { it.name })
    }

    @Test
    fun undoWhenATagWithTheSameNameWasMadeMeanwhileUsesThatTag() {
        val (l1, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = tagged(l1, beach, a)
        val del = lib.delete(beach.id)
        val (l3, again) = made(del.library, "Beach")
        val undone = l3.undo(del.undo!!)!!.library
        assertEquals(listOf(again), undone.tags)
        assertEquals(listOf("Beach"), undone.tagsOf(a).map { it.name })
    }

    // --- What a clean-up may drop ---

    private val grace = TagLibrary.PRUNE_GRACE_MS

    @Test
    fun undoneAfterThePhotoGotADifferentEntryDoesNotMakeASecondEntryForIt() {
        val (l1, dog) = made(TagLibrary.EMPTY, "dog")
        val (l2, pet) = made(l1, "pet")
        val (l3, cat) = made(l2, "cat")
        val lib = tagged(l3, dog, a)
        val merged = lib.merge(dog.id, pet.id)!!
        // While the Undo is on offer: Pet comes off the photo (its entry is forgotten), then Cat goes on (a new entry).
        val removed = merged.library.removeTags(listOf(a), listOf(pet.id)).library
        assertEquals(0, removed.entries.size)
        val renewed = removed.addTags(listOf(a), listOf(cat.id)).library
        val back = renewed.undo(merged.undo!!)!!.library
        // One entry for the photo, with what it has now and what the undo gives back.
        assertEquals(1, back.entries.size)
        assertEquals(listOf("cat", "dog"), back.tagsOf(a).map { it.name })
        assertEquals(renewed.entryOf(a)!!.fileId, back.entryOf(a)!!.fileId)
    }

    /** [n] photos with one tag, as a library and as the photos. */
    private fun manyTagged(n: Int): Pair<TagLibrary, List<com.markfoundry.gallery.data.MediaItem>> {
        val (l, t) = made(TagLibrary.EMPTY, "x")
        val photos = (1L..n.toLong()).map { item(it, name = "p$it.jpg", size = 1000 + it) }
        return l.addTags(photos, listOf(t.id)).library to photos
    }

    /** The library after the first [gone] photos went missing and a read a month later still does not have them. */
    private fun monthLater(lib: TagLibrary, photos: List<com.markfoundry.gallery.data.MediaItem>, gone: Int, mounted: Set<String>? = setOf("external_primary")): TagChange? {
        val seen = photos.drop(gone) + item(9_999, name = "other.jpg", size = 1)
        val marked = lib.reconcile(seen, emptyList(), nowMs = 1_000, mounted = mounted)?.library ?: lib
        return marked.reconcile(seen, emptyList(), nowMs = 1_000 + grace, mounted = mounted)
    }

    private fun dropped(c: TagChange?) = c?.ops?.filterIsInstance<TagOp.DeleteFiles>()?.sumOf { it.fileIds.size } ?: 0

    @Test
    fun fiftyOrFewerGoneAndUnderHalfAreDropped() {
        val (lib, photos) = manyTagged(1_000)
        assertEquals(50, dropped(monthLater(lib, photos, 50)))
        assertEquals(1, dropped(monthLater(lib, photos, 1)))
    }

    @Test
    fun moreThanFiftyGoneAreDroppedFiftyAtATimeSoTheBacklogDrains() {
        // 200 of 1,000 gone for a month and over (far under half): 50 per pass, the rest on the next passes, never all at once.
        val (lib, photos) = manyTagged(1_000)
        assertEquals(50, dropped(monthLater(lib, photos, 51)))
        val seen = photos.drop(200) + item(9_999, name = "other.jpg", size = 1)
        var cur = lib.reconcile(seen, emptyList(), nowMs = 1_000)!!.library
        val perPass = ArrayList<Int>()
        while (true) {
            val pass = cur.reconcile(seen, emptyList(), nowMs = 1_000 + grace, mounted = setOf("external_primary")) ?: break
            perPass += dropped(pass)
            cur = pass.library
        }
        assertEquals(listOf(50, 50, 50, 50), perPass)
        assertEquals(800, cur.entries.size)
    }

    @Test
    fun theOldestMissingAreDroppedFirstWhenThereAreMoreThanAPassTakes() {
        val (lib, photos) = manyTagged(1_000)
        val keep = photos.drop(60) + item(9_999, name = "other.jpg", size = 1)
        // The first 30 went missing at t = 1,000, the next 30 at t = 2,000.
        val first = lib.reconcile(photos.drop(30) + item(9_999, name = "other.jpg", size = 1), emptyList(), nowMs = 1_000)!!.library
        val both = first.reconcile(keep, emptyList(), nowMs = 2_000)!!.library
        val pass = both.reconcile(keep, emptyList(), nowMs = 2_000 + grace, mounted = setOf("external_primary"))!!
        assertEquals(50, dropped(pass))
        val left = pass.library.entries.map { it.key.id }.toSet()
        // All 30 of the older ones are gone, and 20 of the newer; 10 of the newer wait for the next pass.
        assertTrue((1L..30L).none { it in left })
        assertEquals(10, (31L..60L).count { it in left })
    }

    @Test
    fun aMassAbsenceOverHalfIsHeldInFrontOfThePassCap() {
        // A .nomedia in a big folder, or many photos moved into the Vault: most entries "vanish" together. Held, not drained 50 a pass.
        val (lib, photos) = manyTagged(1_000)
        assertEquals(0, dropped(monthLater(lib, photos, 501)))
        assertEquals(0, dropped(monthLater(lib, photos, 900)))
        // Up to half is an ordinary backlog.
        assertEquals(50, dropped(monthLater(lib, photos, 500)))
    }

    @Test
    fun moreThanHalfGoneAreHeldEvenWhenFewerThanFifty() {
        val (lib, photos) = manyTagged(40)
        assertEquals(0, dropped(monthLater(lib, photos, 30)))
        assertEquals(0, dropped(monthLater(lib, photos, 21)))
        // Exactly half is not more than half.
        assertEquals(20, dropped(monthLater(lib, photos, 20)))
    }

    @Test
    fun nothingIsDroppedWhileAVolumeThatHeldTaggedPhotosIsNotMounted() {
        val (lib, photos) = manyTagged(10)
        val both = setOf("external_primary", "1234-5678")
        // A read that sees everything with both volumes mounted: they are now known.
        val known = lib.reconcile(photos + item(9_999, name = "other.jpg", size = 1), emptyList(), nowMs = 500, mounted = both)!!
        assertEquals(both, known.library.volumes)
        assertTrue(known.ops.any { it == TagOp.SetVolumes(both) })
        // The card is taken out: 3 photos are missing, a month later still: a few, but held.
        val internalOnly = setOf("external_primary")
        assertEquals(0, dropped(monthLater(known.library, photos, 3, mounted = internalOnly)))
        val marked = known.library.reconcile(photos.drop(3) + item(9_999, name = "other.jpg", size = 1), emptyList(), nowMs = 1_000, mounted = internalOnly)!!.library
        assertEquals("a volume once known stays known while photos are missing", both, marked.volumes)
        // The same read with the card mounted and the photos still not there: now they may go.
        assertEquals(3, dropped(monthLater(known.library, photos, 3, mounted = both)))
        // Unknown volumes (MediaStore would not say): that is "perhaps a card is out", never a reason to forget anything.
        assertEquals(0, dropped(monthLater(known.library, photos, 3, mounted = null)))
        assertEquals(0, dropped(monthLater(lib, photos, 3, mounted = null)))
    }

    @Test
    fun aVolumeThatIsOutWithNothingMissingIsForgotten() {
        val (lib, photos) = manyTagged(5)
        val both = setOf("external_primary", "1234-5678")
        val known = lib.reconcile(photos + item(9_999, name = "other.jpg", size = 1), emptyList(), nowMs = 500, mounted = both)!!.library
        // Nothing tagged is missing: the card is simply not in this read, and nothing is held for it.
        val later = known.reconcile(photos + item(9_999, name = "other.jpg", size = 1), emptyList(), nowMs = 600, mounted = setOf("external_primary"))!!
        assertEquals(setOf("external_primary"), later.library.volumes)
    }

    @Test
    fun volumesAreRecordedByTheReadsBeforeAnyPhotoIsTagged() {
        val both = setOf("external_primary", "1234-5678")
        val other = item(9_999, name = "other.jpg", size = 1)
        // Nothing is tagged yet: the read still records which volumes are there, and writes only that.
        val first = TagLibrary.EMPTY.reconcile(listOf(other), emptyList(), nowMs = 100, mounted = both)!!
        assertEquals(both, first.library.volumes)
        assertEquals(listOf<TagOp>(TagOp.SetVolumes(both)), first.ops)
        // The same read again, an unknown set, or no library at all changes nothing.
        assertNull(first.library.reconcile(listOf(other), emptyList(), nowMs = 200, mounted = both))
        assertNull(TagLibrary.EMPTY.reconcile(listOf(other), emptyList(), nowMs = 100, mounted = null))
        assertNull(TagLibrary.EMPTY.reconcile(emptyList(), emptyList(), nowMs = 100, mounted = both))

        // Photos on the card are tagged after that read, and the card is pulled before the library reloads: it was known.
        val (l, x) = made(first.library, "x")
        val photos = (1L..10L).map { item(it, name = "p$it.jpg", size = 1000 + it) }
        val lib = l.addTags(photos, listOf(x.id)).library
        assertEquals(both, lib.volumes)
        assertEquals(0, dropped(monthLater(lib, photos, 3, mounted = setOf("external_primary"))))
        // Without that record the same month would have dropped them.
        val (ul, ux) = made(TagLibrary.EMPTY, "x")
        val unrecorded = tagged(ul, ux, *photos.toTypedArray())
        assertEquals(3, dropped(monthLater(unrecorded, photos, 3, mounted = setOf("external_primary"))))
    }

    @Test
    fun anEntryIsDroppedAtOnceOnlyWhenTheFileThisAppDeletedIsReallyIt() {
        val y = item(7, name = "y.jpg", size = 500)
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = tagged(l, beach, y, a)
        val read = listOf(c)
        // Photo y is gone and this app deleted a photo with y's id and y's print: forgotten now.
        val dropsY = lib.reconcile(read, emptyList(), nowMs = 1_000, deleted = mapOf(7L to FilePrint("y.jpg", y.relativePath, 500)))!!
        assertEquals(setOf(a.id), dropsY.library.entries.map { it.key.id }.toSet())
        // The same id for a DIFFERENT file (MediaStore gave 7 to another photo after a rebuild): y's entry is only marked missing.
        val other = lib.reconcile(read, emptyList(), nowMs = 1_000, deleted = mapOf(7L to FilePrint("z.png", "Pictures/", 12)))!!
        assertEquals(setOf(7L, a.id), other.library.entries.map { it.key.id }.toSet())
        assertEquals(1_000L, other.library.entryOf(y)!!.missingSinceMs)
        // No print known for the deleted id (it was not in the read before): the usual grace applies.
        val none = lib.reconcile(read, emptyList(), nowMs = 1_000, deleted = emptyMap())!!
        assertEquals(2, none.library.entries.size)
    }

    @Test
    fun theDeletedFilesPrintsAreTakenFromTheReadBeforeTheyWereDeleted() {
        val before = listOf(a, b, c)
        assertEquals(
            mapOf(2L to FilePrint(b.name, b.relativePath, b.sizeBytes)),
            TagLibrary.printsOf(setOf(2L, 99L), before),
        )
        assertTrue(TagLibrary.printsOf(emptySet(), before).isEmpty())
    }

    // --- Two files with one print (an SD card copy and an internal copy) ---

    /** The same name, folder and size on two volumes (RELATIVE_PATH has no volume): tag A on the card's, tag B on the internal one. */
    private val twinOnCard = item(10, name = "x.jpg", size = 500)
    private val twinInside = item(20, name = "x.jpg", size = 500)

    /**
     * One entry per copy, as clean-up leaves them once both are live (made directly: an edit cannot tell a twin from a photo that
     * was renumbered, see docs/TAGS.md). [cardFirst]: which entry has the lower fileId, the one iterated first.
     */
    private fun twins(cardFirst: Boolean): Triple<TagLibrary, Tag, Tag> {
        val tagA = Tag(1, "card", 0)
        val tagB = Tag(2, "inside", 0)
        val onCard = TaggedFile(if (cardFirst) 1 else 2, TagKey.of(twinOnCard), setOf(tagA.id))
        val inside = TaggedFile(if (cardFirst) 2 else 1, TagKey.of(twinInside), setOf(tagB.id))
        return Triple(TagLibrary.of(listOf(tagA, tagB), listOf(onCard, inside)), tagA, tagB)
    }

    @Test
    fun whenTheCardIsPulledTheInternalCopyKeepsItsOwnTagsWhicheverEntryWasMadeFirst() {
        for (cardFirst in listOf(true, false)) {
            val (lib, tagA, tagB) = twins(cardFirst)
            val read = lib.reconcile(listOf(twinInside, c), emptyList(), nowMs = 1_000, mounted = setOf("external_primary", "1234-5678"))
            val after = read?.library ?: lib
            assertEquals("cardFirst=$cardFirst", listOf("inside"), after.tagsOf(twinInside).map { it.name })
            // The card's entry is not borrowed by the other copy: it is simply missing for now.
            val cardEntry = after.entries.first { tagA.id in it.tagIds }
            assertEquals(10L, cardEntry.key.id)
            assertEquals(1_000L, cardEntry.missingSinceMs)
            assertEquals(setOf(tagB.id), after.entryOf(twinInside)!!.tagIds)
        }
    }

    @Test
    fun aCopyDeletedForGoodDoesNotLetItsEntryTakeTheOtherCopy() {
        // The internal copy's entry is the first one, the order that used to let it take the card copy.
        val (lib, tagA, _) = twins(cardFirst = false)
        val gone = mapOf(20L to FilePrint("x.jpg", twinInside.relativePath, 500))
        val read = lib.reconcile(listOf(twinOnCard, c), emptyList(), nowMs = 1_000, deleted = gone, mounted = setOf("external_primary", "1234-5678"))!!
        // The deleted copy's entry goes at once; the card copy keeps its own, unmissing.
        assertEquals(1, read.library.entries.size)
        val kept = read.library.entries.single()
        assertEquals(setOf(tagA.id), kept.tagIds)
        assertEquals(10L, kept.key.id)
        assertEquals(0L, kept.missingSinceMs)
        // And a month later it is still there.
        assertNull(read.library.reconcile(listOf(twinOnCard, c), emptyList(), nowMs = 1_000 + grace, mounted = setOf("external_primary", "1234-5678")))
    }

    @Test
    fun undoingTheRemovalOfOneCopysTagNeverTouchesTheOtherCopysEntry() {
        val (lib, tagA, tagB) = twins(cardFirst = true)
        val removed = lib.removeTags(listOf(twinOnCard), listOf(tagA.id))
        assertEquals(1, removed.library.entries.size)
        val back = removed.library.undo(removed.undo!!)!!.library
        assertEquals(2, back.entries.size)
        assertEquals(setOf(tagA.id), back.entries.first { it.key.id == 10L }.tagIds)
        assertEquals(setOf(tagB.id), back.entries.first { it.key.id == 20L }.tagIds)
    }

    @Test
    fun aReadWithTrashButNoLibraryIsAFailedReadAndStartsNoTimers() {
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val lib = tagged(l, beach, a, b)
        assertNull(lib.reconcile(emptyList(), listOf(b), nowMs = 100 * day))
        assertNull(lib.reconcile(emptyList(), emptyList(), nowMs = 100 * day))
        // With a library the same Trash is read as usual.
        assertEquals(1_000L, lib.reconcile(listOf(c), listOf(b), nowMs = 1_000)!!.library.entryOf(a)!!.missingSinceMs)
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
        lib.warm()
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
        // Measured 45 to 70 ms with the host busy (load 35 to 50). This is about 6 times that: a lookup that regroups the entries or
        // scans them per photo costs seconds at this size, which is what the bound is there to catch.
        assertTrue("took $ms ms", ms < 400)
    }

    @Test
    fun everyPhotoOfFiftyThousandTaggedStaysCheapToReadAndToEdit() {
        val library = (1L..50_000L).map { item(it, name = "IMG_$it.jpg", size = 10_000 + it) }
        val (l, beach) = made(TagLibrary.EMPTY, "beach")
        val t0 = System.nanoTime()
        val all = l.addTags(library, listOf(beach.id))
        val bulkMs = (System.nanoTime() - t0) / 1_000_000
        val lib = all.library.warm()
        // A lookup of every photo, hits and a miss each.
        val t1 = System.nanoTime()
        val hits = lib.itemsWith(beach.id, library)
        val miss = lib.entryOf(item(99_999, name = "nothing.jpg", size = 1))
        val readMs = (System.nanoTime() - t1) / 1_000_000
        // One star on one photo of the 50,000 (the copy of the entries and the indexes, as a tap costs it).
        val t2 = System.nanoTime()
        val one = lib.setStars(listOf(library[10]), 5).library.warm()
        val editMs = (System.nanoTime() - t2) / 1_000_000
        println("TagsTest 50k tagged: bulk add $bulkMs ms, read all $readMs ms, one edit $editMs ms")
        assertEquals(50_000, hits.size)
        assertNull(miss)
        assertEquals(5, one.starsOf(library[10]))
        assertEquals(50_000, all.undo!!.deltas.size)
        // Measured with the host busy (load 35): bulk add 100 ms, read of all 27 ms, one edit 45 ms. The bounds are 8 to 11 times that, so
        // a slow machine passes, and an edit or a missed lookup that starts doing per-photo work of its own (many seconds here) fails.
        assertTrue("bulk add took $bulkMs ms", bulkMs < 1_000)
        assertTrue("reading took $readMs ms", readMs < 300)
        assertTrue("one edit took $editMs ms", editMs < 400)
    }
}
