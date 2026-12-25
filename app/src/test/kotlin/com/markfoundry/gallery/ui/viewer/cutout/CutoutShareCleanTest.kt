package com.markfoundry.gallery.ui.viewer.cutout

import com.markfoundry.gallery.actions.SharePreparer
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cut-out's PNGs live in the share folder, `<id>-<stamp>/<name>.png`, and go with the same one-day rule as share copies. */
class CutoutShareCleanTest {
    private val root = Files.createTempDirectory("cutout-share").toFile()

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun made(folder: String, modified: Long): File {
        val dir = File(root, folder).apply { mkdirs() }
        return File(dir, "IMG_cutout.png").apply { writeText("png"); setLastModified(modified) }
    }

    @Test
    fun aCutOutOverADayOldGoesWithItsFolderAndANewOneStays() {
        val old = made("12-1700000000000", modified = 1_000)
        val fresh = made("13-1700000000001", modified = SharePreparer.DAY_MS + 500)
        CutoutExport.cleanOldShares(root, nowMs = SharePreparer.DAY_MS + 2_000)
        assertFalse(old.exists())
        assertFalse(old.parentFile!!.exists())
        assertTrue(fresh.exists())
    }

    @Test
    fun aLooseOldFileGoesAndAFolderWithANewFileKeepsOnlyThat() {
        val loose = File(root, "old.jpg").apply { writeText("x"); setLastModified(1_000) }
        val dir = File(root, "14-1700000000002").apply { mkdirs() }
        File(dir, "a_cutout.png").apply { writeText("png"); setLastModified(1_000) }
        val keep = File(dir, "a_sticker.png").apply { writeText("png"); setLastModified(SharePreparer.DAY_MS + 500) }
        CutoutExport.cleanOldShares(root, nowMs = SharePreparer.DAY_MS + 2_000)
        assertFalse(loose.exists())
        assertTrue(keep.exists())
        assertFalse(File(dir, "a_cutout.png").exists())
    }
}
