package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.actions.SharePreparer
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** "Share log": a copy of the log in the one cache folder the app's file provider exposes, cleaned like the photo shares. */
class LogShareTest {
    @get:Rule val tmp = TemporaryFolder()

    private val now = 1_800_000_000_000L
    private fun share() = File(tmp.root, "cache/share")

    private fun writes(text: String): (File) -> Boolean = { target ->
        target.parentFile!!.mkdirs()
        target.writeText(text)
        true
    }

    @Test
    fun theCopyIsInALogFolderOfTheShareFolder() {
        val file = LogShare.prepare(share(), now, writes("12-29 15:04:05.678 I/T(1): hello\n"))!!
        assertEquals(File(share(), "log-$now/gallery-log.txt"), file)
        assertEquals("12-29 15:04:05.678 I/T(1): hello\n", file.readText())
    }

    @Test
    fun theFolderNameIsNotAPhotoIdSoTheVaultCleanUpLeavesItAlone() {
        val file = LogShare.prepare(share(), now, writes("x"))!!
        assertNull(file.parentFile!!.name.substringBefore('-', "").toLongOrNull())
    }

    @Test
    fun nothingToShareLeavesNoFolderBehind() {
        assertNull(LogShare.prepare(share(), now) { false })
        assertFalse(File(share(), "log-$now").exists())
        // An export that wrote an empty file is nothing to share either.
        assertNull(LogShare.prepare(share(), now, writes("")))
        assertFalse(File(share(), "log-$now").exists())
    }

    @Test
    fun aNewCopyRemovesLogCopiesOverADayOldAndLeavesRecentShares() {
        val old = File(share(), "log-1/gallery-log.txt").apply { parentFile!!.mkdirs(); writeText("old") }
        old.setLastModified(now - SharePreparer.DAY_MS - 60_000)
        val recent = File(share(), "42-7/photo.jpg").apply { parentFile!!.mkdirs(); writeText("recent") }
        recent.setLastModified(now - 60_000)
        LogShare.prepare(share(), now, writes("new"))
        assertFalse(old.exists())
        assertFalse(old.parentFile!!.exists())
        assertTrue(recent.exists())
        assertTrue(File(share(), "log-$now/gallery-log.txt").exists())
    }
}
