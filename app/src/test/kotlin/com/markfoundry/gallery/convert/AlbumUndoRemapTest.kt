package com.markfoundry.gallery.convert

import com.markfoundry.gallery.domain.OrganizeFixtures
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.VirtualAlbums
import org.junit.Assert.assertEquals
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
        val undone = AlbumRemap.apply(merged, listOf(heic)).unmerge(AlbumRemap.apply(change!!, listOf(heic)))
        assertEquals(listOf(99L, 2L), undone.byKey(goa)!!.members.map { it.id })
        assertEquals(listOf(3L), undone.byKey(trips)!!.members.map { it.id })
        assertEquals("IMG_1.heic", undone.byKey(goa)!!.members.first().name)
    }

    @Test
    fun aMergeUndoneAfterAConversionAndAnAddTakesTheHeicOutOfTheTargetAndKeepsTheAdd() {
        val (merged, change) = two().merge(goa, trips, t0 + 100)
        val later = AlbumRemap.apply(merged, listOf(heic)).add(trips, listOf(item(5)), t0 + 200).first
        val undone = later.unmerge(AlbumRemap.apply(change!!, listOf(heic)))
        assertEquals(listOf(3L, 5L), undone.byKey(trips)!!.members.map { it.id })
        assertEquals(listOf(99L, 2L), undone.byKey(goa)!!.members.map { it.id })
    }

    @Test
    fun aDeleteUndoneAfterAConversionBringsTheHeicBack() {
        val (deleted, gone) = two().delete(goa)
        val back = AlbumRemap.apply(deleted, listOf(heic)).restore(AlbumRemap.apply(gone!!, listOf(heic)))
        assertEquals(listOf(99L, 2L), back.byKey(goa)!!.members.map { it.id })
    }

    @Test
    fun theJournalGivesTheChangesSinceAMarkAndForgetsOldOnes() {
        var clock = 0L
        val journal = AlbumIdJournal { clock }
        val other = IdChange(5, 50, FileId("a.jpg", "DCIM/", 1), FileId("a.heic", "DCIM/", 1))
        journal.recording(listOf(other)) {}
        val mark = journal.mark()
        var wrote = false
        journal.recording(listOf(heic)) { wrote = true }
        assertTrue("the write runs with the record", wrote)
        assertEquals(listOf(heic), journal.since(mark) { it })
        assertEquals(listOf(other, heic), journal.since(0) { it })

        clock = AlbumIdJournal.MAX_AGE_MS + 1
        journal.recording(emptyList()) {}
        assertEquals("forgotten once old, the mark still counts from where it was", emptyList<IdChange>(), journal.since(mark) { it })
        assertEquals(mark + 1, journal.mark())
    }
}
