package com.markfoundry.gallery.convert

import com.markfoundry.gallery.data.DateKey
import com.markfoundry.gallery.data.DateOverride
import com.markfoundry.gallery.data.DateOverrides
import com.markfoundry.gallery.domain.AlbumMember
import com.markfoundry.gallery.domain.FilePrint
import com.markfoundry.gallery.domain.MemoryPrefs
import com.markfoundry.gallery.domain.TagIdChange
import com.markfoundry.gallery.domain.VirtualAlbum
import com.markfoundry.gallery.domain.VirtualAlbums
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaIdRemapTest {
    private val jpg = FileId("IMG_1.jpg", "DCIM/Camera/", 4_000_000)
    private val heic = FileId("IMG_1.heic", "DCIM/Camera/", 1_800_000)
    private val change = IdChange(oldId = 1, newId = 101, old = jpg, new = heic)

    @Test
    fun theTagsStoreIsAskedForTheOldAndTheNewFileByNameFolderAndSize() {
        assertEquals(
            listOf(TagIdChange(1, 101, FilePrint("IMG_1.jpg", "DCIM/Camera/", 4_000_000), FilePrint("IMG_1.heic", "DCIM/Camera/", 1_800_000))),
            tagChangesOf(listOf(change)),
        )
    }

    @Test
    fun aChangeReversesForUndo() {
        val back = change.reversed()
        assertEquals(101L, back.oldId)
        assertEquals(1L, back.newId)
        assertEquals(heic, back.old)
        assertEquals(jpg, back.new)
        assertEquals(change, back.reversed())
    }

    @Test
    fun aDateSetInPhotosFollowsThePhotoWithItsNewNameAndSize() {
        val other = DateOverride(DateKey(2, "DCIM/Camera/", "IMG_2.jpg", 10), 5_000)
        val mine = DateOverride(DateKey(1, jpg.path, jpg.name, jpg.size), 9_000, estimated = true)
        val before = DateOverrides.of(listOf(other, mine))
        val after = DateRemap.apply(before, listOf(change))
        // Found under the new id with the new file's name and size (SameFile would drop it otherwise).
        assertEquals(9_000L, after.millisFor(101, heic.path, heic.name, heic.size))
        assertEquals(true, after.find(101, heic.path, heic.name, heic.size)!!.estimated)
        assertEquals(null, after.millisFor(1, jpg.path, jpg.name, jpg.size))
        assertEquals(5_000L, after.millisFor(2, "DCIM/Camera/", "IMG_2.jpg", 10))
        // Undo puts it back; running a change twice changes nothing more.
        assertEquals(before.entries.toSet(), DateRemap.apply(after, listOf(change.reversed())).entries.toSet())
        assertEquals(after, DateRemap.apply(after, listOf(change)))
    }

    @Test
    fun anOverrideForAnotherFileWithTheSameIdIsLeftAlone() {
        // Same id but neither the size nor the name matches: SameFile says it is not this file.
        val stranger = DateOverride(DateKey(1, "Pictures/", "OTHER.jpg", 77), 1_000)
        val before = DateOverrides.of(listOf(stranger))
        assertSame(before, DateRemap.apply(before, listOf(change)))
    }

    @Test
    fun albumMembersAndCoversMoveToTheHeic() {
        val a = VirtualAlbum(
            "a1", "Trip", 1, 2,
            members = listOf(AlbumMember(5, 10, "IMG_5.jpg", 50, path = "DCIM/Camera/"), AlbumMember(1, 11, jpg.name, jpg.size, path = jpg.path)),
            coverId = 1,
        )
        val b = VirtualAlbum("a2", "Other", 1, 2, members = listOf(AlbumMember(5, 10, "IMG_5.jpg", 50, path = "DCIM/Camera/")), coverId = 5)
        val before = VirtualAlbums(listOf(a, b))
        val after = AlbumRemap.apply(before, listOf(change))
        val moved = after.albums[0].members[1]
        assertEquals(AlbumMember(101, 11, heic.name, heic.size, path = heic.path), moved)
        assertEquals(101L, after.albums[0].coverId)
        assertEquals(b, after.albums[1])
        // Order in the album is kept.
        assertEquals(listOf(5L, 101L), after.albums[0].members.map { it.id })
        assertEquals(before, AlbumRemap.apply(after, listOf(change.reversed())))
        assertSame(after, AlbumRemap.apply(after, listOf(change)))
    }

    @Test
    fun anAlbumThatAlreadyHoldsTheHeicKeepsOneMember() {
        val a = VirtualAlbum("a1", "Both", 1, 2, members = listOf(AlbumMember(1, 11, jpg.name, jpg.size, path = jpg.path), AlbumMember(101, 12, heic.name, heic.size, path = heic.path)))
        val after = AlbumRemap.apply(VirtualAlbums(listOf(a)), listOf(change))
        assertEquals(listOf(101L), after.albums[0].members.map { it.id })
    }

    @Test
    fun memoryCoversFollowThePhoto() {
        val prefs = MemoryPrefs(hidden = setOf("m9"), covers = mapOf("m1" to 1L, "m2" to 5L))
        val after = MemoryCoverRemap.apply(prefs, listOf(change))
        assertEquals(mapOf("m1" to 101L, "m2" to 5L), after.covers)
        assertEquals(setOf("m9"), after.hidden)
        assertEquals(prefs, MemoryCoverRemap.apply(after, listOf(change.reversed())))
        assertSame(prefs, MemoryCoverRemap.apply(prefs, emptyList()))
    }

    @Test
    fun aStoreIsReadyUnlessItSaysOtherwiseAndOneThatThrowsIsNotReady() {
        val registry = MediaIdRemap.Registry()
        registry.register(object : MediaIdStore {
            override val name = "cache"
            override fun remap(changes: List<IdChange>) = true
        })
        assertTrue(registry.notReady().isEmpty())
        registry.register(object : MediaIdStore {
            override val name = "tags"
            override fun remap(changes: List<IdChange>) = true
            override fun ready() = false
        })
        registry.register(object : MediaIdStore {
            override val name = "broken"
            override fun remap(changes: List<IdChange>) = true
            override fun ready(): Boolean = error("boom")
        })
        assertEquals(listOf("tags", "broken"), registry.notReady())
    }

    @Test
    fun theRegistryRunsEveryStoreAndReportsTheOnesThatFailed() {
        val seen = ArrayList<String>()
        val registry = MediaIdRemap.Registry()
        registry.register(object : MediaIdStore {
            override val name = "ok"
            override fun remap(changes: List<IdChange>): Boolean { seen += "ok:${changes.size}"; return true }
        })
        registry.register(object : MediaIdStore {
            override val name = "broken"
            override fun remap(changes: List<IdChange>): Boolean = error("boom")
        })
        registry.register(object : MediaIdStore {
            override val name = "refuses"
            override fun remap(changes: List<IdChange>): Boolean = false
        })
        registry.register(object : MediaIdStore {
            override val name = "ok" // registering the same name again replaces it
            override fun remap(changes: List<IdChange>): Boolean { seen += "ok2:${changes.size}"; return true }
        })
        val failed = registry.apply(listOf(change))
        // A store that threw and one that said it could not save are both reported: the converter keeps the JPG for either.
        assertEquals(listOf("broken", "refuses"), failed)
        assertEquals(listOf("ok2:1"), seen)
        assertEquals(listOf("ok", "broken", "refuses"), registry.names())
        assertTrue(registry.apply(emptyList()).isEmpty())
    }
}
