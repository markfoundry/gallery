package com.markfoundry.sealedbucket.backup.cloud.library

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * `cache/cloud-open` (design section 3.3, docs/CLOUD_BACKUP.md section 13.9): a folder of its own for each big photo that is open, what a killed
 * process left gone before the first new folder, every folder gone at Stop using. A video's chunks never come here (CloudOriginalsTest).
 */
class ChunkCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private val root by lazy { File(tmp.newFolder(), "cache/cloud-open") }

    @Test
    fun eachOpenHasAFolderOfItsOwnAndASweepRemovesEveryFolder() {
        val a = ChunkCache.newFolder(root).apply { mkdirs() }
        val b = ChunkCache.newFolder(root).apply { mkdirs() }
        assertTrue("a folder of its own: ${a.name}", a != b && a.name.matches(Regex("[0-9a-f]{32}")) && a.parentFile == root)
        ChunkCache.sweep(root)
        assertFalse(root.exists())
    }

    @Test
    fun whatAKilledProcessLeftGoesBeforeTheFirstFolderAndAStartSweepNeverTakesOneOpenedSince() {
        val left = File(root, "0123456789abcdef0123456789abcdef").apply { mkdirs() }
        File(left, "original").writeBytes(ByteArray(10))
        val a = ChunkCache.newFolder(root).apply { mkdirs() }
        assertFalse("a killed process's files are gone before the first folder", left.exists())
        File(a, "original").writeBytes(ByteArray(10))
        ChunkCache.sweepOnce(root)
        assertTrue("a start sweep that comes late keeps what is open", File(a, "original").isFile)
        val other = File(tmp.newFolder(), "cloud-open")
        File(other, "0123456789abcdef0123456789abcdef").mkdirs()
        ChunkCache.sweepOnce(other)
        assertFalse("app start clears it before anything opens", other.exists())
        val b = ChunkCache.newFolder(other).apply { mkdirs() }
        ChunkCache.newFolder(other)
        assertTrue("one sweep per process", b.exists())
    }
}
