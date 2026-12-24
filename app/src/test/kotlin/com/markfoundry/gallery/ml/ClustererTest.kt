package com.markfoundry.gallery.ml

import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClustererTest {
    private fun axis(i: Int) = FloatArray(128).also { it[i] = 1f }

    /** A unit vector with cosine [s] to axis [a] (the rest on axis [b]). */
    private fun mix(s: Float, a: Int, b: Int) = FloatArray(128).also {
        it[a] = s
        it[b] = sqrt(1 - s * s)
    }

    private fun Clusterer.add(photo: Long, vararg vs: FloatArray): List<Long> = addPhoto(photo, vs.mapIndexed { i, v -> result(v, slot(i)) })

    private fun Clusterer.personOf(faceId: Long) = face(faceId)!!.personId!!

    private fun Clusterer.grouping() = allFaces().associate { it.id to it.personId }

    @Test
    fun facesOfOnePersonFormOneGroup() {
        val s = Synth(11)
        val asha = s.unit()
        val c = Clusterer()
        val ids = (1L..10L).map { c.add(it, s.face(asha)).single() }
        c.mergePass()
        assertEquals(1, ids.map { c.personOf(it) }.distinct().size)
        assertEquals(10, c.photosOf(c.personOf(ids[0])).size)
    }

    @Test
    fun strangersStaySeparate() {
        val s = Synth(12)
        val people = List(6) { s.unit() }
        val c = Clusterer()
        val owner = HashMap<Long, Int>()
        var photo = 0L
        repeat(6) { people.forEachIndexed { who, id -> owner[c.add(++photo, s.face(id)).single()] = who } }
        c.mergePass()
        val groups = c.allFaces().groupBy { it.personId }
        assertEquals(6, groups.size)
        for (g in groups.values) assertEquals(1, g.map { owner.getValue(it.id) }.distinct().size)
    }

    @Test
    fun theStrictThresholdDecidesJoins() {
        val c = Clusterer()
        val p = c.personOf(c.add(1, axis(0)).single())
        // Against a one-face person the score is the plain cosine: 0.48 stays out, 0.52 joins.
        assertNotEquals(p, c.personOf(c.add(2, mix(0.48f, 0, 1)).single()))
        val joined = c.add(3, mix(0.52f, 0, 2)).single()
        assertEquals(p, c.personOf(joined))
        // A join under the confident line is flagged for review and is not an exemplar.
        assertEquals(0.52f, c.face(joined)!!.confidence, 1e-5f)
        assertFalse(joined in c.person(p)!!.exemplars)
    }

    @Test
    fun twoFacesInOnePhotoAreTwoPeopleEvenWhenIdentical() {
        val c = Clusterer()
        val (a, b) = c.add(1, axis(0), axis(0))
        assertNotEquals(c.personOf(a), c.personOf(b))
        // A later photo joins one of them, and the merge pass never joins the pair.
        val later = c.add(2, axis(0)).single()
        assertEquals(c.personOf(a), c.personOf(later))
        assertEquals(0, c.mergePass())
        assertNotEquals(c.personOf(a), c.personOf(b))
    }

    @Test
    fun notThisPersonStaysTrueAfterThePhotoIsRescanned() {
        val c = Clusterer()
        val faces = (1L..4L).map { c.add(it, axis(0)).single() }
        val asha = c.personOf(faces[0])
        assertEquals(asha, c.personOf(faces[3]))
        c.notThisPerson(asha, listOf(faces[3]))
        assertNotEquals(asha, c.personOf(faces[3]))
        // Edited elsewhere, scanned again: a new face row with the same box.
        val again = c.add(4, axis(0)).single()
        assertNotEquals(faces[3], again)
        assertNotEquals(asha, c.personOf(again))
        assertFalse(4L in c.photosOf(asha))
        assertEquals(0, c.mergePass())
        assertFalse(4L in c.photosOf(asha))
    }

    @Test
    fun aGroupShowsFromThreePhotos() {
        val c = Clusterer()
        val first = c.add(1, axis(0)).single()
        c.add(2, axis(0))
        val p = c.personOf(first)
        assertFalse(c.isVisible(p))
        assertTrue(c.visiblePeople().isEmpty())
        c.add(3, axis(0))
        assertTrue(c.isVisible(p))
        assertEquals(listOf(3), c.visiblePeople().map { it.photoCount })
    }

    @Test
    fun userMadeAndNamedGroupsAreExemptFromTheMinimum() {
        val c = Clusterer()
        val faces = (1L..4L).map { c.add(it, axis(0)).single() }
        c.moveFaces(listOf(faces[3]), null)
        val newPerson = c.personOf(faces[3])
        assertTrue(c.person(newPerson)!!.userCreated)
        assertTrue(c.isVisible(newPerson))
        val pair = (10L..11L).map { c.add(it, axis(5)).single() }
        val p2 = c.personOf(pair[0])
        assertFalse(c.isVisible(p2))
        c.rename(p2, "Dev")
        assertTrue(c.isVisible(p2))
    }

    @Test
    fun countsAreDistinctPhotos() {
        val c = Clusterer()
        val (a, b) = c.add(1, axis(0), axis(1))
        c.add(2, axis(0))
        c.merge(c.personOf(a), listOf(c.personOf(b)))
        assertEquals(c.personOf(a), c.personOf(b))
        assertEquals(2, c.summary(c.personOf(a))!!.photoCount)
    }

    @Test
    fun mergeGivesTheUnionAndUndoRestoresItExactly() {
        val c = Clusterer()
        val a = (1L..3L).map { c.add(it, axis(0)).single() }
        val b = (4L..6L).map { c.add(it, axis(1)).single() }
        val pa = c.personOf(a[0])
        val pb = c.personOf(b[0])
        c.rename(pb, "Asha")
        val before = c.grouping()
        val undo = c.merge(pb, listOf(pa))
        assertEquals(1, c.visiblePeople().size)
        assertEquals(6, c.visiblePeople().single().photoCount)
        assertEquals("Asha", c.visiblePeople().single().name)
        assertNull(c.person(pa))
        c.undo(undo)
        assertEquals(before, c.grouping())
        assertNotNull(c.person(pa))
        assertEquals("Asha", c.person(pb)!!.name)
        assertEquals(listOf(3, 3), c.visiblePeople().map { it.photoCount })
    }

    @Test
    fun undoOfNotThisPersonRestoresTheGroupingAndTheLinks() {
        val c = Clusterer()
        val faces = (1L..5L).map { c.add(it, axis(0)).single() }
        val p = c.personOf(faces[0])
        val before = c.grouping()
        val undo = c.notThisPerson(p, listOf(faces[3], faces[4]))
        assertEquals(3, c.photosOf(p).size)
        assertEquals(2, c.cannotLinks().size)
        c.undo(undo)
        assertEquals(before, c.grouping())
        assertTrue(c.cannotLinks().isEmpty())
    }

    @Test
    fun aSplitIsNeverAutoMergedBack() {
        val s = Synth(21)
        val id = s.unit()
        val c = Clusterer()
        val faces = (1L..8L).map { c.add(it, s.face(id)).single() }
        val p = c.personOf(faces[0])
        assertEquals(8, c.photosOf(p).size)
        c.moveFaces(faces.takeLast(3), null)
        val split = c.personOf(faces[7])
        assertEquals(0, c.mergePass())
        assertEquals(5, c.photosOf(p).size)
        assertEquals(3, c.photosOf(split).size)
        assertTrue(PersonPair.of(p, split) in c.notSamePairs())
        // New faces of that identity still go to one of them, never a third group.
        val later = c.add(100, s.face(id)).single()
        assertTrue(c.personOf(later) in setOf(p, split))
    }

    @Test
    fun mergePassJoinsFragmentsOfOnePerson() {
        val s = Synth(31)
        val id = s.unit()
        val rows = (1L..10L).map { FaceRecord(it, it, slot(0), 0.95f, 0f, s.face(id), personId = if (it <= 5) 1L else 2L) }
        val c = Clusterer()
        c.load(rows, listOf(PersonRecord(1), PersonRecord(2)), emptyList(), emptyList())
        assertEquals(2, c.personCount)
        assertEquals(1, c.mergePass())
        assertEquals(1, c.personCount)
        assertEquals(10, c.visiblePeople().single().photoCount)
    }

    @Test
    fun theMergePassOnlyComparesGroupsThatChanged() {
        val s = Synth(41)
        val c = Clusterer()
        for (p in 1L..200L) c.add(p, s.unit())
        c.mergePass()
        assertEquals(200 * 199 / 2, c.lastMergeComparisons)
        assertEquals(0, c.mergePass())
        assertEquals(0, c.lastMergeComparisons)
        c.add(1000, s.unit())
        c.mergePass()
        assertEquals(200, c.lastMergeComparisons)
    }

    @Test
    fun mergePassNeverJoinsTwoNamedPeopleOrHiddenOnes() {
        val s = Synth(32)
        val id = s.unit()
        val rows = (1L..12L).map { FaceRecord(it, it, slot(0), 0.95f, 0f, s.face(id), personId = (it - 1) / 4 + 1) }
        val c = Clusterer()
        c.load(rows, listOf(PersonRecord(1, name = "Asha"), PersonRecord(2, name = "Maa"), PersonRecord(3, hidden = true)), emptyList(), emptyList())
        assertEquals(0, c.mergePass())
        assertEquals(3, c.personCount)
    }

    @Test
    fun reviewOffersDoubtfulMembersAndNearFaces() {
        val c = Clusterer()
        val core = (1L..3L).map { c.add(it, axis(0)).single() }
        val asha = c.personOf(core[0])
        val near = c.add(10, mix(0.45f, 0, 7)).single()
        val doubtful = c.add(11, mix(0.54f, 0, 5)).single()
        assertNotEquals(asha, c.personOf(near))
        assertEquals(asha, c.personOf(doubtful))
        val list = c.suggestions(asha)
        assertEquals(listOf(doubtful to true, near to false), list.map { it.faceId to it.member })
        assertEquals(1, c.summary(asha)!!.reviewCount)
        // Yes to the near face moves it in; No to the doubtful member sends it away for good.
        c.acceptSuggestion(asha, near)
        assertEquals(asha, c.personOf(near))
        assertTrue(c.face(near)!!.userAssigned)
        c.rejectSuggestion(asha, doubtful)
        assertNotEquals(asha, c.personOf(doubtful))
        assertTrue(c.suggestions(asha).isEmpty())
    }

    @Test
    fun rejectingANearFaceOnlyStopsTheSuggestion() {
        val c = Clusterer()
        val core = (1L..3L).map { c.add(it, axis(0)).single() }
        val asha = c.personOf(core[0])
        val near = c.add(10, mix(0.45f, 0, 7)).single()
        val owner = c.personOf(near)
        c.rejectSuggestion(asha, near)
        assertEquals(owner, c.personOf(near))
        assertTrue(c.suggestions(asha).isEmpty())
    }

    @Test
    fun hiddenPeopleKeepTheirFacesAndLeaveTheGrid() {
        val c = Clusterer()
        val faces = (1L..3L).map { c.add(it, axis(0)).single() }
        val p = c.personOf(faces[0])
        c.setHidden(p, true)
        assertTrue(c.visiblePeople().isEmpty())
        assertEquals(listOf(p), c.hiddenPeople().map { it.id })
        // New photos of them still go to the hidden person.
        assertEquals(p, c.personOf(c.add(4, axis(0)).single()))
    }

    @Test
    fun forgettingPhotosRemovesTheirFacesAndEmptyPeople() {
        val c = Clusterer()
        val faces = (1L..3L).map { c.add(it, axis(0)).single() }
        val other = c.add(9, axis(3)).single()
        c.drainChanges()
        c.forgetPhotos(listOf(1L, 2L, 3L))
        assertNull(c.face(faces[0]))
        assertEquals(1, c.personCount)
        val ch = c.drainChanges()
        assertEquals(faces.toSet(), ch.deletedFaces)
        assertEquals(1, ch.deletedPersons.size)
        assertNotNull(c.face(other))
    }

    @Test
    fun changesAreReportedOnce() {
        val c = Clusterer()
        val ids = c.add(1, axis(0), axis(1))
        val first = c.drainChanges()
        assertEquals(ids.toSet(), first.newFaces.map { it.id }.toSet())
        assertEquals(2, first.persons.size)
        assertTrue(c.drainChanges().isEmpty)
        // Created and deleted before a drain: nothing to write.
        val tmp = c.add(2, axis(2)).single()
        c.forgetPhotos(listOf(2L))
        val second = c.drainChanges()
        assertTrue(second.newFaces.none { it.id == tmp })
        assertFalse(tmp in second.deletedFaces)
    }

    @Test
    fun namesAreCleanedAndFoundIgnoringCase() {
        val c = Clusterer()
        val p = c.personOf(c.add(1, axis(0)).single())
        c.rename(p, "  Asha   Rao ")
        assertEquals("Asha Rao", c.person(p)!!.name)
        assertEquals(p, c.findByName("asha rao")!!.id)
        assertNull(c.findByName("asha rao", excluding = p))
        c.rename(p, "   ")
        assertNull(c.person(p)!!.name)
    }

    @Test
    fun removePersonDropsOnlyThatGroup() {
        val c = Clusterer()
        val a = (1L..3L).map { c.add(it, axis(0)).single() }
        val b = c.add(7, axis(0), axis(4))
        val p = c.personOf(a[0])
        val keep = c.personOf(b[1])
        c.removePerson(p)
        assertNull(c.person(p))
        assertEquals(keep, c.personOf(b[1]))
        assertTrue(c.allFaces().none { it.personId == p })
    }

    @Test
    fun userMergeDropsTheCannotLinksItContradicts() {
        val c = Clusterer()
        val faces = (1L..4L).map { c.add(it, axis(0)).single() }
        val asha = c.personOf(faces[0])
        c.notThisPerson(asha, listOf(faces[3]))
        val other = c.personOf(faces[3])
        assertEquals(1, c.cannotLinks().size)
        c.merge(asha, listOf(other))
        assertEquals(asha, c.personOf(faces[3]))
        assertTrue(c.cannotLinks().isEmpty())
    }

    @Test
    fun loadRebuildsStateAndPlacesOrphans() {
        val c = Clusterer()
        val faces = (1L..3L).map { c.add(it, axis(0)).single() }
        val rows = c.allFaces().toList()
        val persons = c.allPersons().toList()
        val c2 = Clusterer()
        // One face points at a person that no longer exists.
        c2.load(rows + FaceRecord(99, 99, slot(0), 0.9f, 0f, axis(0), personId = 777), persons, emptyList(), emptyList())
        assertEquals(c.personOf(faces[0]), c2.personOf(99))
        assertEquals(4, c2.photosOf(c.personOf(faces[0])).size)
    }
}
