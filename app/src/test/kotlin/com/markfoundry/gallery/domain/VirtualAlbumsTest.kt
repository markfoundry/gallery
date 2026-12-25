package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.OrganizeFixtures.ms
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualAlbumsTest {
    private val t0 = OrganizeFixtures.now
    private val day = 86_400_000L
    private val a = item(1, takenMs = ms(2026, 12, 20))
    private val b = item(2, takenMs = ms(2026, 12, 22), path = "Pictures/WhatsApp/", bucket = "WhatsApp")
    private val c = item(3, takenMs = ms(2026, 12, 23))
    private val d = item(4, takenMs = ms(2025, 6, 1))

    /** The library, newest first, as `LibraryViewModel.items` gives it. */
    private fun library(vararg items: com.markfoundry.gallery.data.MediaItem) = items.sortedByDescending { it.takenMs }

    private fun trip(vararg items: com.markfoundry.gallery.data.MediaItem): VirtualAlbums =
        VirtualAlbums().create("t1", "  Goa   trip ", items.toList(), t0).first

    private val key = VirtualAlbums.keyOf("t1")

    @Test
    fun createKeepsTheChosenPhotosOnceUnderAKeyNoFolderCanHave() {
        val (albums, change) = VirtualAlbums().create("t1", " Goa  trip ", listOf(a, b, a), t0)
        val album = albums.byKey(key)!!
        assertEquals("Goa trip", album.name)
        assertEquals(listOf(1L, 2L), album.members.map { it.id })
        assertEquals(AlbumAdd(key, listOf(1L, 2L), created = true), change)
        assertTrue(VirtualAlbums.isKey(key))
        assertFalse(VirtualAlbums.isKey(Albums.keyOf(a)))
        assertNull("a folder key never finds an album", albums.byKey("DCIM/Camera/"))
        assertEquals(VirtualAlbums.DEFAULT_NAME, VirtualAlbums().create("t2", "   ", listOf(a), t0).first.albums.single().name)
    }

    @Test
    fun addTakesOnlyNewPhotosAndUndoTakesBackExactlyThose() {
        val (added, change) = trip(a).add(key, listOf(a, b, c), t0 + 5)
        assertEquals(listOf(1L, 2L, 3L), added.byKey(key)!!.members.map { it.id })
        assertEquals(listOf(2L, 3L), change.added)
        assertEquals(t0 + 5, added.byKey(key)!!.usedMs)

        // A change made after the add survives its Undo.
        val later = added.add(key, listOf(d), t0 + 9).first
        val undone = later.undo(change)
        assertEquals(listOf(1L, 4L), undone.byKey(key)!!.members.map { it.id })
    }

    @Test
    fun undoOfANewAlbumDeletesItOnlyWhenNothingElseWasAddedSince() {
        val (made, change) = VirtualAlbums().create("t1", "Goa", listOf(a, b), t0)
        assertTrue(made.undo(change).albums.isEmpty())
        val grown = made.add(key, listOf(c), t0 + 1).first
        assertEquals(listOf(3L), grown.undo(change).byKey(key)!!.members.map { it.id })
    }

    @Test
    fun addingToAnUnknownAlbumChangesNothing() {
        val albums = trip(a)
        val (same, change) = albums.add("v:nope", listOf(b), t0)
        assertEquals(albums, same)
        assertTrue(change.added.isEmpty())
    }

    @Test
    fun removeAndPutBackRestoreTheOrderAndTheChosenCoverIsDroppedWithItsPhoto() {
        val albums = trip(a).add(key, listOf(b), t0 + 1).first.add(key, listOf(c), t0 + 2).first.setCover(key, 2)
        val (less, taken) = albums.remove(key, listOf(2L))
        assertEquals(listOf(1L, 3L), less.byKey(key)!!.members.map { it.id })
        assertNull(less.byKey(key)!!.coverId)
        assertEquals(listOf(1L, 2L, 3L), less.putBack(key, taken).byKey(key)!!.members.map { it.id })
        assertEquals(less, less.remove(key, listOf(99L)).first)
    }

    @Test
    fun coverMustBeAPhotoOfTheAlbum() {
        val albums = trip(a, b)
        assertEquals(2L, albums.setCover(key, 2).byKey(key)!!.coverId)
        assertNull(albums.setCover(key, 3).byKey(key)!!.coverId)
        assertNull(albums.setCover(key, 2).setCover(key, null).byKey(key)!!.coverId)
    }

    @Test
    fun renameCleansTheNameAndDuplicatesAreRefused() {
        val albums = trip(a).create("t2", "Family", listOf(b), t0).first
        assertEquals("Beach day", albums.rename(key, "  Beach   day ").byKey(key)!!.name)
        assertEquals("a blank name keeps the old one", "Goa trip", albums.rename(key, "   ").byKey(key)!!.name)
        assertEquals("Give the album a name", VirtualAlbums.nameProblem(" ", albums))
        assertNotNull(VirtualAlbums.nameProblem("family", albums))
        assertNull("its own name is fine when renaming it", VirtualAlbums.nameProblem("goa TRIP", albums, exceptKey = key))
        assertEquals(VirtualAlbums.MAX_NAME, VirtualAlbums.cleanName("x".repeat(200)).length)
    }

    @Test
    fun deleteNeverTouchesPhotosAndRestoreBringsTheAlbumBackInPlace() {
        val albums = trip(a).create("t2", "Family", listOf(b), t0).first
        val (less, removed) = albums.delete(key)
        assertEquals(listOf("Family"), less.albums.map { it.name })
        assertEquals(albums, less.restore(removed!!, at = 0))
        assertEquals("restoring twice adds nothing", albums, albums.restore(removed))
    }

    @Test
    fun aTrashedPhotoIsQuietlyAbsentAndBackOnceRestored() {
        val albums = trip(a, b, c)
        val all = albums.resolve(library(a, b, c, d)).single()
        assertEquals(listOf(3L, 2L, 1L), all.items.map { it.id })
        assertTrue(all.virtual)
        assertEquals("", all.path)

        // b in Trash: the library no longer lists it.
        val trashed = albums.resolve(library(a, c, d)).single()
        assertEquals(listOf(3L, 1L), trashed.items.map { it.id })
        assertEquals("the store still holds it", 3, albums.byKey(key)!!.members.size)

        assertEquals(listOf(3L, 2L, 1L), albums.resolve(library(a, b, c, d)).single().items.map { it.id })
    }

    @Test
    fun anIdThatNowNamesAnotherFileIsNotShown() {
        val albums = trip(a)
        val other = item(1, name = "OTHER.jpg", size = 42)
        assertTrue(albums.resolve(listOf(other)).single().items.isEmpty())
        // A rename alone, or an edit alone, is still the same photo.
        assertEquals(1, albums.resolve(listOf(a.copy(name = "renamed.jpg"))).single().count)
        assertEquals(1, albums.resolve(listOf(a.copy(sizeBytes = 7))).single().count)
    }

    @Test
    fun coverIsTheChosenPhotoWhileShownElseTheNewestAndNullWhenEmpty() {
        val albums = trip(a, c)
        assertEquals(3L, albums.resolve(library(a, c)).single().cover?.id)
        assertEquals(1L, albums.setCover(key, 1).resolve(library(a, c)).single().cover?.id)
        assertEquals("the chosen cover in Trash", 3L, albums.setCover(key, 1).resolve(library(c)).single().cover?.id)
        assertNull(albums.resolve(library(d)).single().cover)
    }

    @Test
    fun reconcileKeepsTrashedMembersAndChangesNothingWhenAllIsSeen() {
        val albums = trip(a, b)
        assertNull(albums.reconcile(library(a, b), emptyList(), t0))
        assertNull("b in Trash is kept", albums.reconcile(library(a), listOf(b), t0))
    }

    @Test
    fun anEmptyReadNeverForgetsAnything() {
        assertNull(trip(a, b).reconcile(emptyList(), emptyList(), t0 + 400 * day, deleted = setOf(1L, 2L)))
    }

    @Test
    fun aMemberGoneFromLibraryAndTrashIsMarkedThenDroppedAfterTheGrace() {
        val albums = trip(a, b)
        val marked = albums.reconcile(library(a, d), emptyList(), t0)!!
        assertEquals(t0, marked.byKey(key)!!.members.single { it.id == 2L }.missingSinceMs)

        // Still missing a day later: kept (nothing changes on disk).
        assertNull(marked.reconcile(library(a, d), emptyList(), t0 + day))
        val pruned = marked.reconcile(library(a, d), emptyList(), t0 + VirtualAlbums.PRUNE_GRACE_MS)!!
        assertEquals(listOf(1L), pruned.byKey(key)!!.members.map { it.id })
    }

    @Test
    fun aMemberThatComesBackLosesItsMissingMark() {
        val marked = trip(a, b).reconcile(library(a, d), emptyList(), t0)!!
        val back = marked.reconcile(library(a, b, d), emptyList(), t0 + 20 * day)!!
        assertEquals(0L, back.byKey(key)!!.members.single { it.id == 2L }.missingSinceMs)
        assertNull("and is never dropped", back.reconcile(library(a, b, d), emptyList(), t0 + 400 * day))
    }

    @Test
    fun aPhotoThisAppDeletedForGoodIsDroppedAtOnce() {
        val albums = trip(a, b).setCover(key, 2)
        val pruned = albums.reconcile(library(a, d), emptyList(), t0, deleted = setOf(2L))!!
        assertEquals(listOf(1L), pruned.byKey(key)!!.members.map { it.id })
        assertNull(pruned.byKey(key)!!.coverId)
        // Delete asked for but cancelled: still in Trash, kept.
        assertNull(albums.reconcile(library(a), listOf(b), t0, deleted = setOf(2L)))
    }

    @Test
    fun aPassThatWouldDropMostMembersAtOnceDropsNone() {
        val many = (100L..200L).map { item(it) }
        val albums = VirtualAlbums().create("t1", "Many", many, t0).first
        val marked = albums.reconcile(library(d), emptyList(), t0)!!
        assertTrue(marked.byKey(key)!!.members.all { it.missingSinceMs == t0 })
        val held = marked.reconcile(library(d), emptyList(), t0 + VirtualAlbums.PRUNE_GRACE_MS)
        assertNull("held: nothing dropped, nothing written", held)
        // A few at a time are fine.
        val few = VirtualAlbums().create("t1", "Few", many.take(10) + a, t0).first
            .reconcile(library(a), emptyList(), t0)!!
            .reconcile(library(a), emptyList(), t0 + VirtualAlbums.PRUNE_GRACE_MS)!!
        assertEquals(listOf(1L), few.byKey(key)!!.members.map { it.id })
    }

    @Test
    fun aLibraryRebuiltWithNewIdsFindsThePhotoByNameAndSize() {
        val albums = trip(a, b).setCover(key, 2)
        val rebuiltB = b.copy(id = 902)
        val moved = albums.reconcile(library(a, rebuiltB), emptyList(), t0)!!
        val album = moved.byKey(key)!!
        assertEquals(listOf(1L, 902L), album.members.map { it.id })
        assertEquals(902L, album.coverId)
        assertEquals(0L, album.members.last().missingSinceMs)

        // Two files with that name and size: no guess, the member is only marked missing.
        val twins = albums.reconcile(library(a, b.copy(id = 902), b.copy(id = 903)), emptyList(), t0)!!
        assertEquals(listOf(1L, 2L), twins.byKey(key)!!.members.map { it.id })
        assertEquals(t0, twins.byKey(key)!!.members.last().missingSinceMs)
    }

    @Test
    fun anIdRenumberedOntoAFileWithTheSameGenericNameElsewhereNeverTakesTheSlot() {
        val mine = item(500, name = "image.jpg", path = "Download/", size = 1_000)
        val albums = trip(mine)
        val stranger = item(500, name = "image.jpg", path = "Pictures/Telegram/", size = 4_242)
        assertTrue(albums.resolve(listOf(stranger)).single().items.isEmpty())
        // Reconcile marks the member missing instead of rewriting it to the stranger's name and size.
        val next = albums.reconcile(library(stranger, a), emptyList(), t0)!!
        val m = next.byKey(key)!!.members.single()
        assertEquals(listOf("image.jpg", "Download/", "1000"), listOf(m.name, m.path, m.size.toString()))
        assertEquals(t0, m.missingSinceMs)
    }

    @Test
    fun aMoveRenamedOnACollisionAndAnEditInPlaceStayInTheAlbum() {
        val albums = trip(a)
        assertEquals(1, albums.resolve(listOf(a.copy(name = "IMG_1 (1).jpg", relativePath = "Pictures/Trips/"))).single().count)
        assertEquals(1, albums.resolve(listOf(a.copy(sizeBytes = a.sizeBytes + 2))).single().count)
        val moved = albums.reconcile(library(a.copy(relativePath = "Pictures/Trips/")), emptyList(), t0)!!
        assertEquals("Pictures/Trips/", moved.byKey(key)!!.members.single().path)
    }

    @Test
    fun aMemberSavedBeforeFoldersWereRecordedMatchesByNameUntilItIsSeen() {
        val legacy = VirtualAlbums.fromJson("""{"version":1,"albums":[{"id":"t1","name":"Goa","members":[[1,5,77,"IMG_1.jpg",0]]}]}""")
        assertEquals("", legacy.byKey(key)!!.members.single().path)
        // Edited in place by another app (new size): the name alone still holds while the folder is unknown.
        assertEquals(1, legacy.resolve(listOf(a)).single().count)
        val seen = legacy.reconcile(library(a), emptyList(), t0)!!
        assertEquals(a.relativePath, seen.byKey(key)!!.members.single().path)
        assertEquals(seen, VirtualAlbums.fromJson(seen.toJson()))
    }

    @Test
    fun aSameNameSameSizeCopyInAnotherFolderDoesNotTakeAMissingMembersSlot() {
        val albums = trip(a, b)
        val copyElsewhere = b.copy(id = 902, relativePath = "Pictures/Backup/")
        val next = albums.reconcile(library(a, copyElsewhere), emptyList(), t0)!!
        assertEquals(listOf(1L, 2L), next.byKey(key)!!.members.map { it.id })
        assertEquals(t0, next.byKey(key)!!.members.last().missingSinceMs)
    }

    @Test
    fun withoutTakesMovedPhotosOutOfEveryAlbumAndTheirCover() {
        val albums = trip(a, b, c).setCover(key, 2).create("t2", "Family", listOf(b, d), t0).first
        val next = albums.without(setOf(2L))
        assertEquals(listOf(1L, 3L), next.byKey(key)!!.members.map { it.id })
        assertNull(next.byKey(key)!!.coverId)
        assertEquals(listOf(4L), next.byKey(VirtualAlbums.keyOf("t2"))!!.members.map { it.id })
        assertTrue("nothing to drop: the same value", albums.without(setOf(77L)) === albums)
    }

    @Test
    fun reconcileRefreshesTheNameAfterARename() {
        val renamed = a.copy(name = "Sunset.jpg")
        val next = trip(a).reconcile(library(renamed), emptyList(), t0)!!
        assertEquals("Sunset.jpg", next.byKey(key)!!.members.single().name)
    }

    @Test
    fun pickerListsRecentlyUsedFirstAndSaysWhatEachHolds() {
        val albums = VirtualAlbums()
            .create("t1", "Goa", listOf(a, b), t0).first
            .create("t2", "Family", listOf(c), t0 + 10).first
            .create("t3", "Alpha", listOf(d), t0 + 10).first
        val shown = albums.resolve(library(a, b, c, d))
        val rows = albums.pickerRows(shown, listOf(1L, 2L))
        assertEquals(listOf("Alpha", "Family", "Goa"), rows.map { it.name })
        assertEquals(listOf(Holds.NONE, Holds.NONE, Holds.ALL), rows.map { it.holds })
        assertEquals(Holds.SOME, albums.pickerRows(shown, listOf(1L, 3L)).last().holds)
        assertEquals(2, rows.last().count)

        // Adding to Goa makes it the most recent.
        val used = albums.add(VirtualAlbums.keyOf("t1"), listOf(c), t0 + 20).first
        assertEquals("Goa", used.recentFirst().first().name)
    }

    @Test
    fun jsonRoundTripsAndNeverThrows() {
        val albums = trip(a, b).setCover(key, 2).reconcile(library(a), emptyList(), t0)!!.create("t2", "Family", listOf(c), t0).first
        assertEquals(albums, VirtualAlbums.fromJson(albums.toJson()))
        assertEquals(VirtualAlbums(), VirtualAlbums.fromJson(null))
        assertEquals(VirtualAlbums(), VirtualAlbums.fromJson("{broken"))
        assertEquals(VirtualAlbums(), VirtualAlbums.fromJson("""{"albums":"nope"}"""))
        val messy = VirtualAlbums.fromJson(
            """{"version":1,"albums":[{"id":"x","name":"","members":[[5,1,10,"a.jpg",0],[5,2,10,"a.jpg",0],"junk",[-1]],"cover":77},{"id":"x","name":"dup"},{"name":"no id"}]}""",
        )
        val only = messy.albums.single()
        assertEquals(VirtualAlbums.DEFAULT_NAME, only.name)
        assertEquals(listOf(5L), only.members.map { it.id })
        assertNull("a cover that is not a member is dropped", only.coverId)
    }

    @Test
    fun theStoreSurvivesAReloadKeepsADamagedFileAndNeverDowngradesANewerOne() {
        val dir = Files.createTempDirectory("virtual-albums").toFile()
        val now = Executor { it.run() }
        try {
            val file = File(dir, "virtual_albums.json")
            val store = OrganizeStores.virtualAlbumsAt(file, now)
            store.update { trip(a, b) }
            assertEquals(trip(a, b), OrganizeStores.virtualAlbumsAt(file, now).flow.value)
            assertFalse(File(dir, "virtual_albums.json.tmp").exists())

            file.writeText("""{"version":1,"albums":[{"id":"x",""")
            val rescued = OrganizeStores.virtualAlbumsAt(file, now)
            assertEquals(VirtualAlbums(), rescued.flow.value)
            assertEquals("""{"version":1,"albums":[{"id":"x",""", File(dir, "virtual_albums.json.bak").readText())

            val newer = """{"version":${VirtualAlbums.VERSION + 1},"albums":[{"id":"n","name":"Future","members":[[1,0,1,"a",0]]}],"more":true}"""
            file.writeText(newer)
            val readOnly = OrganizeStores.virtualAlbumsAt(file, now)
            assertEquals("Future", readOnly.flow.value.albums.single().name)
            readOnly.update { it.rename(VirtualAlbums.keyOf("n"), "Changed") }
            assertEquals("Changed", readOnly.flow.value.albums.single().name)
            assertEquals(newer, file.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recentlyDeletedForgetsOldEntries() {
        var clock = 0L
        val gone = RecentlyDeleted { clock }
        gone.add(listOf(1L, 2L))
        clock = RecentlyDeleted.MAX_AGE_MS / 2
        gone.add(listOf(3L))
        assertEquals(setOf(1L, 2L, 3L), gone.ids())
        gone.forget(listOf(2L))
        clock = RecentlyDeleted.MAX_AGE_MS + 1
        assertEquals(setOf(3L), gone.ids())
    }

    @Test
    fun libraryOrderPutsPinnedAlbumsFirstAndEmptyAlbumsOfTheUsersOwnLast() {
        val folders = Albums.from(library(a, b, c, d))
        val mine = VirtualAlbums()
            .create("t1", "Old trip", listOf(d), t0).first
            .create("t2", "Empty now", listOf(item(50)), t0).first
            .resolve(library(a, b, c, d))
        val all = folders + mine
        val recent = Albums.arrange(all, AlbumPrefs())
        assertEquals(listOf("DCIM/Camera/", "Pictures/WhatsApp/", VirtualAlbums.keyOf("t1"), VirtualAlbums.keyOf("t2")), recent.visible.map { it.key })
        assertNull(recent.visible.last().cover)

        val pinned = Albums.arrange(all, AlbumPrefs().pin(VirtualAlbums.keyOf("t2")).hide(VirtualAlbums.keyOf("t1")))
        assertEquals(VirtualAlbums.keyOf("t2"), pinned.pinned.single().key)
        assertEquals(VirtualAlbums.keyOf("t1"), pinned.hidden.single().key)
        for (sort in AlbumSort.entries) assertEquals("an empty album never breaks a sort", all.size, Albums.sort(all, sort).size)
        // Hiding an album of the user's own never hides its photos from the timeline.
        assertEquals(4, Albums.visibleItems(library(a, b, c, d), setOf(VirtualAlbums.keyOf("t1"))).size)
    }

    @Test
    fun forgettingADeletedAlbumsPrefsCanBeUndoneWithoutLosingOtherChanges() {
        val k = VirtualAlbums.keyOf("t1")
        val before = AlbumPrefs().pin("DCIM/Camera/").pin(k).showInRow(k).withView(k, AlbumView(grouping = com.markfoundry.gallery.settings.Granularity.MONTH))
        val forgotten = before.forget(k)
        assertFalse(forgotten.isPinned(k) || forgotten.isInRow(k) || k in forgotten.views)
        val meanwhile = forgotten.hide("Download/")
        val back = meanwhile.unforget(k, before)
        assertEquals(before.pinned, back.pinned)
        assertTrue(back.isInRow(k))
        assertEquals(before.views[k], back.views[k])
        assertTrue(back.isHidden("Download/"))
    }
}
