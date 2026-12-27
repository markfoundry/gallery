package com.markfoundry.gallery.ui.freeup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeUpFoldersTest {
    private val all = listOf(FolderChoice("DCIM/Camera/", "Camera", 100), FolderChoice("Pictures/Screenshots/", "Screenshots", 20), FolderChoice("WhatsApp/Media/", "WhatsApp", 5))

    @Test
    fun noChoiceMeansEveryBackedUpFolderIsOn() {
        assertEquals(3, FolderPicks.count(all, null))
        assertTrue(all.all { FolderPicks.isOn(all, null, it.key) })
    }

    @Test
    fun tappingOneFolderOffLeavesTheOthersTicked() {
        val chosen = FolderPicks.toggle(all, null, "Pictures/Screenshots/")
        assertEquals(setOf("DCIM/Camera/", "WhatsApp/Media/"), chosen)
        assertEquals(2, FolderPicks.count(all, chosen))
        assertFalse(FolderPicks.isOn(all, chosen, "Pictures/Screenshots/"))
    }

    @Test
    fun tickingTheLastOneAgainIsEveryFolderAgain() {
        val chosen = FolderPicks.toggle(all, null, "Pictures/Screenshots/")
        assertNull(FolderPicks.toggle(all, chosen, "Pictures/Screenshots/"))
    }

    @Test
    fun noFolderTickedIsAnEmptyChoiceNotEveryFolder() {
        var chosen: Set<String>? = null
        for (f in all) chosen = FolderPicks.toggle(all, chosen, f.key)
        assertEquals(emptySet<String>(), chosen)
        assertEquals(0, FolderPicks.count(all, chosen))
    }

    @Test
    fun foldersAreMatchedWithoutCaseOrTheLastSlash() {
        assertTrue(FolderPicks.isOn(all, setOf("dcim/camera"), "DCIM/Camera/"))
        assertEquals(1, FolderPicks.count(all, setOf("dcim/camera")))
        assertEquals(0, FolderPicks.count(all, setOf("Music/")))
    }
}
