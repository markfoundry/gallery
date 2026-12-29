package com.markfoundry.gallery.convert

import com.markfoundry.gallery.domain.OrganizeFixtures
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.VirtualAlbums
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An album Undo held while a conversion moves a photo to its HEIC (review b46, P2 2; the reviewer's probes): the Undo's
 * albums move with it ([AlbumRemap]), so the photo comes back as the HEIC where it was, and [AlbumIdJournal] gives the
 * changes made since the Undo was made. The album hub's own tests drive the same through a hub.
 */
class AlbumUndoRemapTest {
    private val t0 = OrganizeFixtures.now
    private val goa = VirtualAlbums.keyOf("goa")
    private val trips = VirtualAlbums.keyOf("trips")
    private val heic = IdChange(1, 99, FileId("IMG_1.jpg", "DCIM/Camera/", 1_000_000), FileId("IMG_1.heic", "DCIM/Camera/", 400_000))

    private fun two(): VirtualAlbums {
        val s = VirtualAlbums().create("goa", "Goa", listOf(item(1), item(2)), t0).first
        return s.create("trips", "Trips", listOf(item(3)), t0 + 10).first
    }

    @Test
    fun aMergeUndoneAfterAConversionGivesTheSourceTheHeicAndTheTargetItsOwnBack() {
        val (merged, change) = two().merge(goa, trips, t0 + 100)
        val undone = AlbumRemap.apply(merged, listOf(heic)).unmerge(AlbumRemap.apply(change!!, listOf(listOf(heic))))
        assertEquals(listOf(99L, 2L), undone.byKey(goa)!!.members.map { it.id })
        assertEquals(listOf(3L), undone.byKey(trips)!!.members.map { it.id })
        assertEquals("IMG_1.heic", undone.byKey(goa)!!.members.first().name)
    }

    @Test
    fun aMergeUndoneAfterAConversionAndAnAddTakesTheHeicOutOfTheTargetAndKeepsTheAdd() {
        val (merged, change) = two().merge(goa, trips, t0 + 100)
        val later = AlbumRemap.apply(merged, listOf(heic)).add(trips, listOf(item(5)), t0 + 200).first
        val undone = later.unmerge(AlbumRemap.apply(change!!, listOf(listOf(heic))))
        assertEquals(listOf(3L, 5L), undone.byKey(trips)!!.members.map { it.id })
        assertEquals(listOf(99L, 2L), undone.byKey(goa)!!.members.map { it.id })
    }

    @Test
    fun aDeleteUndoneAfterAConversionBringsTheHeicBack() {
        val (deleted, gone) = two().delete(goa)
        val back = AlbumRemap.apply(deleted, listOf(heic)).restore(AlbumRemap.apply(gone!!, listOf(listOf(heic))))
        assertEquals(listOf(99L, 2L), back.byKey(goa)!!.members.map { it.id })
    }

    /** As AlbumHub.merge and unmerge, and the albums store's remap, do it: each batch is one conversion run's changes. */
    private fun undoAfter(vararg batches: List<IdChange>, start: VirtualAlbums = two()): VirtualAlbums {
        val journal = AlbumIdJournal { t0 }
        var albums = start
        val mark = journal.mark()
        val (merged, change) = albums.merge(goa, trips, t0 + 100)
        albums = merged
        for (b in batches) journal.recording(b) { albums = AlbumRemap.apply(albums, b) }
        return journal.since(mark) { ch -> albums.unmerge(AlbumRemap.apply(change!!, ch)) }!!
    }

    @Test
    fun aConversionRolledBackInsideTheUndoWindowLeavesThePhotoAsItWas() {
        // Review 2, P2 1 (probe forwardThenRollBackInsideTheUndoWindow): the store went 1 -> 99 -> 1, so must the Undo.
        val undone = undoAfter(listOf(heic), listOf(heic.reversed()))
        assertEquals(listOf(3L), undone.byKey(trips)!!.members.map { it.id })
        assertEquals(listOf(1L, 2L), undone.byKey(goa)!!.members.map { it.id })
    }

    @Test
    fun anUndoAllThatFailedAndWasPutForwardAgainLeavesTheHeic() {
        // Review 2, P2 1 (probe undoAllFailedAndPutForwardAgain).
        val undone = undoAfter(listOf(heic.reversed()), listOf(heic), start = AlbumRemap.apply(two(), listOf(heic)))
        assertEquals(listOf(3L), undone.byKey(trips)!!.members.map { it.id })
        assertEquals(listOf(99L, 2L), undone.byKey(goa)!!.members.map { it.id })
    }

    @Test
    fun aDeletedAlbumPutBackAfterAConversionAndItsRollBackHasItsPhotoAndCoverAsBefore() {
        val start = two().setCover(goa, 1)
        val (deleted, gone) = start.delete(goa)
        val back = AlbumRemap.apply(AlbumRemap.apply(deleted, listOf(heic)), listOf(heic.reversed()))
            .restore(AlbumRemap.apply(gone!!, listOf(listOf(heic), listOf(heic.reversed()))))
        assertEquals(listOf(1L, 2L), back.byKey(goa)!!.members.map { it.id })
        assertEquals(1L, back.byKey(goa)!!.coverId)
    }

    @Test
    fun theJournalGivesTheBatchesSinceAMarkAndNothingOnceOneOfThemIsForgotten() {
        var clock = 0L
        val journal = AlbumIdJournal { clock }
        val other = IdChange(5, 50, FileId("a.jpg", "DCIM/", 1), FileId("a.heic", "DCIM/", 1))
        journal.recording(listOf(other)) {}
        val mark = journal.mark()
        clock = 100
        var wrote = false
        journal.recording(listOf(heic)) { wrote = true }
        assertTrue("the write runs with the record", wrote)
        assertEquals(listOf(listOf(heic)), journal.since(mark) { it })
        assertEquals(listOf(listOf(other), listOf(heic)), journal.since(0) { it })
        journal.recording(emptyList()) {}
        assertEquals("a write with no change is no batch", mark + 1, journal.mark())

        clock = AlbumIdJournal.MAX_AGE_MS + 50
        journal.recording(emptyList()) {}
        assertEquals("only a batch from before the mark is forgotten: the Undo has all it needs", listOf(listOf(heic)), journal.since(mark) { it })
        clock = AlbumIdJournal.MAX_AGE_MS + 101
        journal.recording(emptyList()) {}
        assertNull("a batch the Undo needed is forgotten", journal.since(mark) { it })
        assertEquals("a mark taken now has nothing to miss", emptyList<List<IdChange>>(), journal.since(journal.mark()) { it })
    }
}
