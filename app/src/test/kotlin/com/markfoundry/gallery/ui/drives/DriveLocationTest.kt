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
}
