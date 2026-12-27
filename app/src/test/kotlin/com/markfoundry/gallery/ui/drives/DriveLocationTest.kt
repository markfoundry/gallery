package com.markfoundry.gallery.ui.drives

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveLocationTest {
    private val tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3A"
    private val root = DriveLocation(tree)

    @Test
    fun theRootHasNoSteps() {
        assertTrue(root.atRoot)
        assertEquals("1234-ABCD:", root.docId("1234-ABCD:"))
        assertEquals("My card", root.title("My card"))
        assertEquals("My card", root.path("My card"))
    }

    @Test
    fun goingIntoAFolderAndBackUp() {
        val dcim = root.into("1234-ABCD:DCIM", "DCIM")
        val camera = dcim.into("1234-ABCD:DCIM/Camera", "Camera")
        assertFalse(camera.atRoot)
        assertEquals("1234-ABCD:DCIM/Camera", camera.docId("1234-ABCD:"))
        assertEquals("Camera", camera.title("My card"))
        assertEquals("My card / DCIM / Camera", camera.path("My card"))
        assertEquals(dcim, camera.up())
        assertEquals(root, dcim.up())
        assertEquals(root, root.up())
    }

    @Test
    fun itSurvivesBeingSavedAndRestored() {
        val here = root.into("1234-ABCD:Trips", "Trips").into("1234-ABCD:Trips/Goa, 2026", "Goa, 2026")
        assertEquals(here, DriveLocation.of(here.flat()))
        assertEquals(root, DriveLocation.of(root.flat()))
    }

    @Test
    fun aNameWithOddCharactersIsKept() {
        val odd = root.into("1234-ABCD:a|b\u0000c", "a|b / \"c\"")
        assertEquals(odd, DriveLocation.of(odd.flat()))
    }

    @Test
    fun nothingSavedMeansNoLocation() {
        assertNull(DriveLocation.of(emptyList()))
        assertNull(DriveLocation.of(listOf("")))
    }

    @Test
    fun aHalfSavedStepIsDropped() {
        assertEquals(root, DriveLocation.of(listOf(tree, "1234-ABCD:Trips")))
    }

    @Test
    fun aFolderBelowTheRootIsOneStepForEachNameOfItsPath() {
        // A tree at the root of a volume: its id ends with a colon and the children follow it with no slash.
        val here = DriveLocation.inside(tree, "2026/12")
        assertEquals(listOf(DriveStep("1234-ABCD:2026", "2026"), DriveStep("1234-ABCD:2026/12", "12")), here.steps)
        assertEquals("1234-ABCD:2026/12", here.docId("1234-ABCD:"))
        assertEquals("My card / 2026 / 12", here.path("My card"))
        assertEquals(here, DriveLocation.of(here.flat()))
        // A tree at a folder of the volume: its id has no trailing colon, the children follow with a slash.
        val inFolder = "content://com.android.externalstorage.documents/tree/1234-ABCD%3ABackup"
        assertEquals(listOf(DriveStep("1234-ABCD:Backup/2026", "2026")), DriveLocation.inside(inFolder, "2026/").steps)
    }

    @Test
    fun theRootOfTheDriveIsTheFallbackWhenAFolderCannotBeNamed() {
        assertEquals(root, DriveLocation.inside(tree, ""))
        assertEquals(root, DriveLocation.inside(tree, "/"))
        val other = "content://com.example.provider/tree/abc"
        assertEquals("another provider's ids are opaque: the root", DriveLocation(other), DriveLocation.inside(other, "2026/12"))
        assertEquals(DriveLocation("not a tree"), DriveLocation.inside("not a tree", "2026"))
    }

    @Test
    fun theStartIsKeptAsTwoStringsAndOnlyWhenItIsWhole() {
        val start = DriveStart(tree, "2026/12")
        assertEquals(start, DriveStart.of(start.flat()))
        assertNull(DriveStart.of(null))
        assertNull(DriveStart.of(listOf(tree)))
        assertNull(DriveStart.of(listOf("", "2026")))
    }
}
