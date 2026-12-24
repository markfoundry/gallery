package com.markfoundry.gallery.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whole-library simulations with synthetic embeddings. They pin behaviour under the default thresholds:
 * if a threshold change makes any of these fail, it changed what users see. Precision (never a stranger
 * on someone's page) is asserted strictly; recall (one group per person) loosely, since a split is one
 * merge away.
 */
class ClusterRegressionTest {
    private class Face(val photo: Long, val who: Int, val embedding: FloatArray)

    private class Outcome(val c: Clusterer, val owner: Map<Long, Int>) {
        /** Faces that sit in a group whose majority is someone else. */
        val wrongFaces: Int
            get() = c.allPersons().sumOf { p ->
                val whos = c.facesOf(p.id).map { owner.getValue(it.id) }
                whos.size - (whos.groupingBy { it }.eachCount().values.maxOrNull() ?: 0)
            }

        /** Groups that hold faces of more than one real person. */
        val mixedGroups: Int
            get() = c.allPersons().count { p -> c.facesOf(p.id).map { owner.getValue(it.id) }.distinct().size > 1 }

        /** Visible groups holding person [who]. */
        fun visibleGroupsOf(who: Int): Int = c.visiblePeople().count { s -> c.facesOf(s.id).any { owner.getValue(it.id) == who } }

        /** Share of [who]'s faces in their biggest group. */
        fun recall(who: Int): Float {
            val mine = owner.filterValues { it == who }.keys
            val best = mine.groupingBy { c.face(it)!!.personId }.eachCount().values.maxOrNull() ?: 0
            return best.toFloat() / mine.size
        }
    }

    /** Scans [faces] in order, with a merge pass every 100 photos and at the end, like the worker. */
    private fun scan(faces: List<Face>): Outcome {
        val c = Clusterer()
        val owner = HashMap<Long, Int>()
        val byPhoto = faces.groupBy { it.photo }
        var n = 0
        for ((photo, list) in byPhoto) {
            val ids = c.addPhoto(photo, list.mapIndexed { i, f -> result(f.embedding, slot(i)) })
            // addPhoto places faces largest-first; all slots are equal, so the order is kept.
            ids.forEachIndexed { i, id -> owner[id] = list[i].who }
            if (++n % 100 == 0) c.mergePass()
        }
        c.mergePass()
        return Outcome(c, owner)
    }

    private fun library(s: Synth, identities: List<FloatArray>, counts: List<Int>, make: (who: Int, k: Int) -> FloatArray = { who, _ -> s.face(identities[who]) }): List<Face> {
        val faces = ArrayList<Face>()
        var photo = 0L
        counts.forEachIndexed { who, count -> repeat(count) { k -> faces += Face(++photo, who, make(who, k)) } }
        faces.shuffle(s.rnd)
        return faces
    }

    @Test
    fun aTypicalLibraryGroupsCleanly() {
        val s = Synth(101)
        val counts = listOf(80, 60, 40, 25, 15, 10, 6, 4, 3, 2)
        val ids = List(counts.size + 60) { s.unit() }
        // 60 strangers seen once each.
        val o = scan(library(s, ids, counts + List(60) { 1 }))
        assertEquals(0, o.mixedGroups)
        for (who in 0..5) {
            assertEquals("person $who", 1, o.visibleGroupsOf(who))
            assertTrue("recall $who", o.recall(who) >= 0.95f)
        }
        // Strangers and pairs never reach the grid.
        for (who in 9 until ids.size) assertEquals(0, o.visibleGroupsOf(who))
    }

    @Test
    fun lookalikeSiblingsAreNotMerged() {
        val s = Synth(102)
        val a = s.unit()
        // Relatives: identities with cosine 0.45 (faces of the two score about 0.27 against each other).
        val b = s.lookalike(a, 0.45f)
        val c = s.lookalike(a, 0.45f)
        val o = scan(library(s, listOf(a, b, c), listOf(40, 40, 40)))
        assertEquals(0, o.mixedGroups)
        for (who in 0..2) assertEquals(1, o.visibleGroupsOf(who))
    }

    @Test
    fun closerLookalikesLeakAtMostAFewFaces() {
        val s = Synth(103)
        val a = s.unit()
        val b = s.lookalike(a, 0.55f)
        val o = scan(library(s, listOf(a, b), listOf(60, 60)))
        // At identity cosine 0.55 the defaults still separate them here; a few faces of slack, never whole groups.
        assertTrue("wrong faces ${o.wrongFaces}", o.wrongFaces <= 3)
        assertEquals(2, o.c.visiblePeople().size)
    }

    @Test
    fun sunglassesDoNotMakeAGroupOfTheirOwnAcrossPeople() {
        val s = Synth(104)
        val ids = List(6) { s.unit() }
        val glasses = s.unit()
        // A third of every person's photos with sunglasses: a strong direction shared by everyone wearing them.
        val o = scan(library(s, ids, List(6) { 30 }) { who, k -> if (k % 3 == 0) s.face(ids[who], extra = glasses, extraWeight = 0.9f) else s.face(ids[who]) })
        assertEquals(0, o.mixedGroups)
        for (who in 0..5) assertTrue("recall $who ${o.recall(who)}", o.recall(who) >= 0.8f)
    }

    @Test
    fun aGrowingChildStaysOnePersonAndApartFromTheirSibling() {
        val s = Synth(105)
        val kid = s.unit()
        val sibling = s.lookalike(kid, 0.45f)
        val driftKid = s.unit()
        val driftSibling = s.unit()
        // Ten years of photos: the face drifts until its first and last photos are about 0.64 alike.
        fun at(id: FloatArray, d: FloatArray, t: Float) = Vec.normalized(FloatArray(id.size) { id[it] + t * d[it] })
        val o = scan(
            library(s, listOf(kid, sibling), listOf(80, 80)) { who, k ->
                val t = 1.2f * k / 79f
                if (who == 0) s.face(at(kid, driftKid, t)) else s.face(at(sibling, driftSibling, t))
            },
        )
        assertEquals(0, o.mixedGroups)
        for (who in 0..1) {
            assertTrue("groups $who ${o.visibleGroupsOf(who)}", o.visibleGroupsOf(who) <= 2)
            assertTrue("recall $who ${o.recall(who)}", o.recall(who) >= 0.6f)
        }
    }

    @Test
    fun noiseFacesNeverBecomePeople() {
        val s = Synth(106)
        // False detections, statues, posters: unrelated vectors.
        val o = scan(library(s, List(200) { s.unit() }, List(200) { 1 }) { who, _ -> s.unit() })
        assertTrue(o.c.visiblePeople().isEmpty())
    }

    @Test
    fun theSameLibraryAlwaysGroupsTheSameWay() {
        fun run(): List<List<Long>> {
            val s = Synth(107)
            val o = scan(library(s, List(8) { s.unit() }, List(8) { 12 }))
            return o.c.allPersons().map { p -> o.c.facesOf(p.id).map { it.id }.sorted() }.sortedBy { it.first() }
        }
        assertEquals(run(), run())
    }
}
