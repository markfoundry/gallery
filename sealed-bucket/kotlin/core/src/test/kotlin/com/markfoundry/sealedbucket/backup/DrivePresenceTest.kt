package com.markfoundry.sealedbucket.backup

import com.markfoundry.sealedbucket.domain.BackupRecord
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DrivePresenceTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun record(path: String, size: Long) = BackupRecord("k$path", size, 1, path, 1)

    private fun drive(vararg files: Pair<String, Int>): FileBackupTarget {
        val root = File(tmp.root, "drive").also { it.mkdirs() }
        for ((path, size) in files) File(root, path).also { it.parentFile.mkdirs() }.writeBytes(ByteArray(size))
        return FileBackupTarget(root)
    }

    @Test
    fun aCopyThatIsThereWithItsSizeIsThere() {
        assertTrue(DrivePresence(drive("2026/12/a.jpg" to 10)).isThere(record("2026/12/a.jpg", 10)))
    }

    @Test
    fun aCopyDeletedOrCutShortIsNot() {
        val presence = DrivePresence(drive("2026/12/a.jpg" to 4))
        assertFalse(presence.isThere(record("2026/12/a.jpg", 10)))
        assertFalse(presence.isThere(record("2026/12/b.jpg", 10)))
        assertFalse(presence.isThere(record("2025/01/a.jpg", 10)))
    }

    @Test
    fun theNameIsMatchedWithoutCase() {
        assertTrue(DrivePresence(drive("2026/12/A.JPG" to 10)).isThere(record("2026/12/a.jpg", 10)))
    }

    @Test
    fun eachFolderIsListedOnceHoweverManyRecordsItHolds() {
        val inner = drive("2026/12/a.jpg" to 1, "2026/12/b.jpg" to 1, "2026/12/c.jpg" to 1)
        var listings = 0
        val counting = object : BackupTarget by inner {
            override fun list(dir: List<String>): List<TargetEntry> {
                listings++
                return inner.list(dir)
            }
        }
        val presence = DrivePresence(counting)
        for (n in listOf("a", "b", "c")) assertTrue(presence.isThere(record("2026/12/$n.jpg", 1)))
        assertEquals(1, listings)
    }

    @Test
    fun aListingThatFailsForItsOwnReasonSaysThereAndAGoneDriveIsToldOn() {
        val inner = drive("2026/12/a.jpg" to 1)
        val odd = object : BackupTarget by inner {
            override fun list(dir: List<String>): List<TargetEntry> = throw IOException("odd")
        }
        assertTrue("a copy is never made twice on a doubt", DrivePresence(odd).isThere(record("2026/12/a.jpg", 1)))
        val gone = object : BackupTarget by inner {
            override fun list(dir: List<String>): List<TargetEntry> = throw TargetUnavailable("unplugged")
        }
        var thrown = false
        try {
            DrivePresence(gone).isThere(record("2026/12/a.jpg", 1))
        } catch (e: TargetUnavailable) {
            thrown = true
        }
        assertTrue(thrown)
    }
}
