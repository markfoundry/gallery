package com.markfoundry.gallery.domain

import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.settings.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Merge into another album" for albums of the user's own (b46): [VirtualAlbums.merge] and its Undo. */
class VirtualAlbumMergeTest {
    private val t0 = OrganizeFixtures.now
    private val a = item(1)
    private val b = item(2, path = "Pictures/WhatsApp/", bucket = "WhatsApp")
    private val c = item(3)
    private val d = item(4)
    private val e = item(5)
    private val goa = VirtualAlbums.keyOf("goa")
    private val trips = VirtualAlbums.keyOf("trips")
    private val other = VirtualAlbums.keyOf("other")

    /**
     * Other (d), then Goa (a at t0, b at t0 + 5, b its chosen cover), then Trips (b at t0 + 10, c at t0 + 20, the newest as
     * cover). b is in both Goa and Trips, added to Goa first.
     */
    private fun three(): VirtualAlbums {
        var s = VirtualAlbums().create("other", "Other", listOf(d), t0).first
        s = s.create("goa", "Goa", listOf(a), t0).first.add(goa, listOf(b), t0 + 5).first.setCover(goa, 2L)
        return s.create("trips", "Trips", listOf(b), t0 + 10).first.add(trips, listOf(c), t0 + 20).first
    }

    @Test
    fun everyPhotoJoinsOnceWithTheEarliestAddedTimeInTheOrderTheyWereAdded() {
        val before = three()
        val (merged, change) = before.merge(goa, trips, t0 + 100)
        val into = merged.byKey(trips)!!
        assertEquals(listOf(1L, 2L, 3L), into.members.map { it.id })
        assertEquals("b keeps the time Goa had it from", listOf(t0, t0 + 5, t0 + 20), into.members.map { it.addedMs })
        assertEquals(listOf(1L), change!!.added)
        assertNull("the source goes", merged.byKey(goa))
        assertEquals(listOf("Other", "Trips"), merged.albums.map { it.name })
        assertSame("other albums are not touched", before.byKey(other), merged.byKey(other))
    }

    @Test
    fun theTargetKeepsItsNameCoverAndCreationAndTheSourcesCoverIsDropped() {
        val before = three()
        val (auto, _) = before.merge(goa, trips, t0 + 100)
        val target = auto.byKey(trips)!!
        assertEquals("Trips", target.name)
        assertEquals(t0 + 10, target.createdMs)
        assertNull("still the newest photo, not Goa's chosen cover", target.coverId)
        assertEquals("photos joined: used now", t0 + 100, target.usedMs)

        val chosen = before.setCover(trips, 3L).merge(goa, trips, t0 + 100).first.byKey(trips)!!
        assertEquals(3L, chosen.coverId)
    }

    @Test
    fun undoPutsBothAlbumsBackByteForByte() {
        val before = three()
        val (merged, change) = before.merge(goa, trips, t0 + 100)
        val undone = merged.unmerge(change!!)
        assertEquals(before, undone)
        assertEquals(before.toJson(), undone.toJson())
        assertEquals("Goa back in its place, between the other two", listOf("Other", "Goa", "Trips"), undone.albums.map { it.name })
        assertEquals("undoing twice adds nothing", undone, undone.unmerge(change))
    }

    @Test
    fun aChangeToTheTargetAfterTheMergeSurvivesItsUndo() {
        val before = three()
        val (merged, change) = before.merge(goa, trips, t0 + 100)
        val later = merged.add(trips, listOf(e), t0 + 200).first
        val undone = later.unmerge(change!!)
        val into = undone.byKey(trips)!!
        assertEquals(listOf(2L, 3L, 5L), into.members.map { it.id })
        assertEquals("b back to the time Trips had it from", t0 + 10, into.members.first().addedMs)
        assertEquals(before.byKey(goa), undone.byKey(goa))
        assertEquals(1, undone.albums.indexOfFirst { it.key == goa })
    }

    @Test
    fun undoAfterARenamePutsTheUsedTimeAndTheTargetsOwnOrderBack() {
        // Review P3 1 (probeRenameThenUndoPutsUsedTimeBack): only the merge's own changes are taken back, all of them.
        val before = three()
        val (merged, change) = before.merge(goa, trips, t0 + 100)
        val undone = merged.rename(trips, "Holidays").unmerge(change!!)
        assertEquals(before.byKey(trips)!!.usedMs, undone.byKey(trips)!!.usedMs)
        assertEquals("Holidays", undone.byKey(trips)!!.name)

        val unsorted = VirtualAlbum("trips", "Trips", t0, t0 + 20, listOf(AlbumMember(3, t0 + 20, "IMG_3.jpg", 1_000_000), AlbumMember(2, t0 + 10, "IMG_2.jpg", 1_000_000)))
        val mixed = VirtualAlbums(listOf(before.byKey(goa)!!, unsorted))
        val (m2, c2) = mixed.merge(goa, trips, t0 + 100)
        assertEquals(listOf(3L, 2L), m2.rename(trips, "Holidays").unmerge(c2!!).byKey(trips)!!.members.map { it.id })
    }

    @Test
    fun undoAfterTheTargetWasDeletedStillBringsTheSourceBack() {
        val before = three()
        val (merged, change) = before.merge(goa, trips, t0 + 100)
        val gone = merged.delete(trips).first.unmerge(change!!)
        assertEquals(listOf("Other", "Goa"), gone.albums.map { it.name })
        assertEquals(before.byKey(goa), gone.byKey(goa))
    }

    @Test
    fun mergingIntoItselfOrAMissingAlbumChangesNothing() {
        val before = three()
        val (self, none) = before.merge(goa, goa, t0)
        assertSame(before, self)
        assertNull(none)
        val (missingTarget, refused) = before.merge(goa, VirtualAlbums.keyOf("gone"), t0)
        assertSame(before, missingTarget)
        assertNull(refused)
        assertNull(before.merge(VirtualAlbums.keyOf("gone"), trips, t0).second)
        assertNull("a folder is never a target here", before.merge(goa, "DCIM/Camera/", t0).second)
    }

    @Test
    fun anEmptySourceSimplyGoesAndTheTargetIsUnchanged() {
        val before = three().create("empty", "Empty", emptyList(), t0).first
        val empty = VirtualAlbums.keyOf("empty")
        val (merged, change) = before.merge(empty, trips, t0 + 100)
        assertNull(merged.byKey(empty))
        assertEquals("nothing joined, so not used now either", before.byKey(trips), merged.byKey(trips))
        assertTrue(change!!.added.isEmpty())
        assertEquals(before, merged.unmerge(change))
    }

    @Test
    fun aPhotoInTrashOrMissingComesAlongAndShowsOnceItIsBack() {
        // a is in Trash now (absent from the library); the merge keeps the reference, so a restore shows it in Trips.
        val before = three()
        val merged = before.merge(goa, trips, t0 + 100).first
        val inTrash = merged.resolve(listOf(c, b, d)).first { it.key == trips }
        assertEquals(listOf(3L, 2L), inTrash.items.map { it.id })
        val restored = merged.resolve(listOf(c, b, a, d)).first { it.key == trips }
        assertEquals(listOf(3L, 2L, 1L), restored.items.map { it.id })

        val missing = before.reconcile(listOf(b, c, d), emptyList(), t0 + 50)!!
        val carried = missing.merge(goa, trips, t0 + 100).first.byKey(trips)!!.members.first { it.id == 1L }
        assertEquals("its missing mark goes with it, so the grace still applies", t0 + 50, carried.missingSinceMs)
    }

    @Test
    fun theSourcesPinRowHidingNameAndLookGoAndTheTargetsStay() {
        val prefs = AlbumPrefs()
            .pin(trips).pin(goa).showInRow(goa).hide(other)
            .withView(goa, AlbumView(look = Look.MAGAZINE)).withView(trips, AlbumView(look = Look.COMPACT))
        val after = prefs.forget(goa)
        assertEquals(listOf(trips), after.pinned)
        assertTrue(after.inRow.isEmpty())
        assertEquals(Look.COMPACT, after.viewOf(trips).look)
        assertEquals(AlbumView(), after.viewOf(goa))
        assertEquals("Undo puts the source's back as it was", prefs, after.unforget(goa, prefs))
    }
}
