package com.markfoundry.gallery.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** heicconv: a JPG converted to HEIC keeps its faces, names and cannot-links under the HEIC's id, without a rescan. */
class MovePhotosTest {
    private val s = Synth(21)
    private val asha = s.unit()
    private val rohan = s.unit()

    private fun filled(h: EngineHarness) {
        val batch = (1L..6L).map { p ->
            PhotoOutcome(ScanItem(p, 1), listOf(result(s.face(if (p <= 4) asha else rohan))) + if (p <= 3) listOf(result(s.face(rohan), slot(2))) else emptyList())
        }
        assertTrue(h.engine.applyBatch(h.engine.epoch, batch))
        h.engine.mergePass(h.engine.epoch)
    }

    @Test
    fun facesNamesAndMarkersMoveToTheNewId() {
        val h = EngineHarness()
        filled(h)
        val a = h.engine.peopleInPhoto(1).first { p -> h.engine.photosOfPerson(p.id).size == 4 }.id
        h.engine.rename(a, "Asha")
        val before = h.engine.peopleInPhoto(1).map { it.id }.toSet()
        val facesBefore = h.tables.faces.values.count { it.photoId == 1L }

        assertTrue(h.engine.movePhotos(h.engine.epoch, listOf(PhotoMove(from = 1, to = 101, toVersion = 77))))

        assertEquals(before, h.engine.peopleInPhoto(101).map { it.id }.toSet())
        assertTrue(h.engine.peopleInPhoto(1).isEmpty())
        assertTrue(101L in h.engine.photosOfPerson(a))
        assertFalse(1L in h.engine.photosOfPerson(a))
        assertEquals("Asha", h.engine.person(a)!!.summary.name)
        assertEquals(101L in h.engine.person(a)!!.faceIdByPhoto, true)
        // Stored: the face rows point at 101, the marker is the HEIC's version, the JPG's marker is gone.
        assertEquals(facesBefore, h.tables.faces.values.count { it.photoId == 101L })
        assertEquals(0, h.tables.faces.values.count { it.photoId == 1L })
        assertEquals(77L, h.tables.photos.getValue(101).version)
        assertFalse(1L in h.tables.photos)
        // The planner sees nothing to scan for the HEIC at that version.
        val items = (2L..6L).map { ScanItem(it, 1) } + ScanItem(101, 77)
        val plan = h.engine.reconcile(h.engine.epoch, LibraryView(items, items.mapTo(HashSet()) { it.photoId }, full = true))!!
        assertTrue(plan.toScan.isEmpty())
        assertTrue(plan.toForget.isEmpty())
    }

    @Test
    fun aReloadFromTheStoreSeesTheMove() {
        val h = EngineHarness()
        filled(h)
        h.engine.movePhotos(h.engine.epoch, listOf(PhotoMove(2, 202, 5)))
        val again = EngineHarness(tables = h.tables, cipher = h.cipher)
        assertEquals(h.engine.peopleInPhoto(202).map { it.id }.toSet(), again.engine.peopleInPhoto(202).map { it.id }.toSet())
        assertTrue(again.engine.peopleInPhoto(2).isEmpty())
    }

    @Test
    fun undoMovesBackAndUnknownPhotosAreIgnored() {
        val h = EngineHarness()
        filled(h)
        val before = h.engine.peopleInPhoto(3).map { it.id }.toSet()
        h.engine.movePhotos(h.engine.epoch, listOf(PhotoMove(3, 303, 9)))
        h.engine.movePhotos(h.engine.epoch, listOf(PhotoMove(303, 3, 1)))
        assertEquals(before, h.engine.peopleInPhoto(3).map { it.id }.toSet())
        assertEquals(1L, h.tables.photos.getValue(3).version)
        // A photo People never scanned: nothing to move, nothing written.
        val writes = h.tables.transactions
        assertFalse(h.engine.movePhotos(h.engine.epoch, listOf(PhotoMove(999, 1999, 1))))
        assertEquals(writes, h.tables.transactions)
    }

    @Test
    fun nothingMovesWhilePeopleIsOff() {
        val h = EngineHarness(enabled = false)
        assertFalse(h.engine.movePhotos(h.engine.epoch, listOf(PhotoMove(1, 101, 1))))
    }
}
