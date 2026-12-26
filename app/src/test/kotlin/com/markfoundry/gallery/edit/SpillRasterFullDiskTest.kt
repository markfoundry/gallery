package com.markfoundry.gallery.edit

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A full disk used to kill the app: the spill file was sparse, and the first write into a mapped page is a SIGBUS. */
class SpillRasterFullDiskTest {
    @Test
    fun aDiskThatCannotHoldTheFileFailsAtCreateAndLeavesNothing() {
        val dir = Files.createTempDirectory("spill").toFile()
        val file = File(dir, "s.px")
        try {
            SpillRaster.create(file, 40, 30) { _, _ -> throw IOException("no room") }
            fail("create must fail before the file is mapped")
        } catch (e: IOException) {
            assertEquals("no room", e.message)
        }
        assertFalse("the half-made temp file is deleted", file.exists())
        dir.deleteRecursively()
    }

    @Test
    fun theReservationIsAskedForTheWholeFile() {
        val dir = Files.createTempDirectory("spill").toFile()
        var asked = -1L
        SpillRaster.create(File(dir, "s.px"), 40, 30) { _, bytes -> asked = bytes }.use { }
        assertEquals(SpillRaster.bytesFor(40, 30), asked)
        assertTrue(asked == 40L * 30 * 4)
        dir.deleteRecursively()
    }
}
