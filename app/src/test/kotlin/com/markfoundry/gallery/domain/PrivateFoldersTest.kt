package com.markfoundry.gallery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateFoldersTest {
    private val camera = OrganizeFixtures.item(1, path = "DCIM/Camera/", bucket = "Camera")
    private val diary = OrganizeFixtures.item(2, path = "Pictures/Diary/", bucket = "Diary")
    private val noPath = OrganizeFixtures.item(3, path = "", bucket = "Odd")

    @Test
    fun nothingIsBlurredUntilAFolderIsAdded() {
        val none = PrivateFolders()
        assertFalse(none.any)
        assertFalse(none.isBlurred(camera))
        assertFalse(none.isBlurred("DCIM/Camera/"))
    }

    @Test
    fun theRuleIsTheFolderKeyTheAlbumsUse() {
        val p = PrivateFolders().blur("Pictures/Diary/")
        assertTrue(p.isBlurred(diary))
        assertFalse(p.isBlurred(camera))
        // An item without a path is in its bucket's album, and that is the key.
        assertTrue(PrivateFolders().blur("Odd").isBlurred(noPath))
        assertEquals(Albums.keyOf(diary), "Pictures/Diary/")
    }

    @Test
    fun aSubfolderIsItsOwnAlbumAndIsNotCoveredByItsParent() {
        val p = PrivateFolders().blur("Pictures/Diary/")
        assertFalse(p.isBlurred(OrganizeFixtures.item(9, path = "Pictures/Diary/Old/", bucket = "Old")))
    }

    @Test
    fun unblurringAndTogglingWork() {
        val on = PrivateFolders().blur("Pictures/Diary/").blur("DCIM/Camera/")
        assertEquals(setOf("Pictures/Diary/", "DCIM/Camera/"), on.keys)
        assertEquals(setOf("DCIM/Camera/"), on.unblur("Pictures/Diary/").keys)
        assertEquals(on, on.blur("Pictures/Diary/"))
        assertEquals(PrivateFolders(), on.unblur("Pictures/Diary/").unblur("DCIM/Camera/"))
        assertTrue(on.withBlurred("Pictures/Diary/", false).keys == setOf("DCIM/Camera/"))
        assertTrue(on.withBlurred("New/", true).isMarked("New/"))
    }

    @Test
    fun revealingLiftsTheBlurWithoutForgettingTheFolders() {
        val p = PrivateFolders().blur("Pictures/Diary/")
        val shown = p.reveal(true)
        assertFalse(shown.isBlurred(diary))
        assertFalse(shown.isBlurred("Pictures/Diary/"))
        assertTrue(shown.isMarked("Pictures/Diary/"))
        assertTrue(shown.any)
        assertTrue(shown.reveal(false).isBlurred(diary))
    }

    @Test
    fun anAlbumOfTheUsersOwnCannotBeBlurredBecauseItsPhotosLiveInOtherFolders() {
        val own = VirtualAlbums.keyOf("abc")
        assertFalse(PrivateFolders.canBlur(own))
        assertFalse(PrivateFolders.canBlur(""))
        assertTrue(PrivateFolders.canBlur("DCIM/Camera/"))
        assertEquals(PrivateFolders(), PrivateFolders().blur(own).blur(""))
    }

    @Test
    fun onlyTheFoldersAreSavedNeverTheReveal() {
        val p = PrivateFolders().blur("Pictures/Diary/").blur("DCIM/Camera/").reveal(true)
        val back = PrivateFolders.fromJson(p.toJson())
        assertEquals(p.keys, back.keys)
        assertFalse(back.revealed)
        assertFalse(p.toJson().contains("revealed"))
    }

    @Test
    fun brokenFilesGiveNoBlurredFoldersAndBadEntriesAreSkipped() {
        assertEquals(PrivateFolders(), PrivateFolders.fromJson(null))
        assertEquals(PrivateFolders(), PrivateFolders.fromJson(""))
        assertEquals(PrivateFolders(), PrivateFolders.fromJson("{oops"))
        assertEquals(PrivateFolders(), PrivateFolders.fromJson("[]"))
        val p = PrivateFolders.fromJson("""{"version":1,"folders":["a/",3,"",null,"v:x","a/","b/"]}""")
        assertEquals(setOf("a/", "b/"), p.keys)
    }

    @Test
    fun theJsonIsStableSoTheFileDoesNotChurn() {
        val a = PrivateFolders().blur("b/").blur("a/")
        val b = PrivateFolders().blur("a/").blur("b/")
        assertEquals(a.toJson(), b.toJson())
        assertNotEquals(a.toJson(), PrivateFolders().toJson())
    }

    @Test
    fun theCoverCountCountsOnlyBlurredItemsOfTheGivenList() {
        val p = PrivateFolders().blur("Pictures/Diary/")
        assertEquals(1, p.count(listOf(camera, diary, noPath)))
        assertEquals(0, p.reveal(true).count(listOf(camera, diary, noPath)))
    }
}
