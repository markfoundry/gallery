package com.markfoundry.gallery.backup.cloud.library

import android.content.Context
import android.content.ContextWrapper
import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Where the cloud library's caches live and what free space they are measured against (design 3.2, 3.3), the sweep at app start, and the forget of
 * Stop using. A context of its own over a temporary cache folder: the real files are made and removed.
 */
class CloudCachesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun contextOver(cache: File): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File = cache
    }

    @Test
    fun bothFoldersAreUnderTheCacheAndTheFreeSpaceIsTheCachesVolume() {
        val cache = tmp.newFolder("cache")
        val c = contextOver(cache)
        assertEquals(File(cache, ThumbStore.DIR), CloudCaches.thumbsRoot(c))
        assertEquals(File(cache, ChunkCache.DIR), CloudCaches.openRoot(c))
        assertFalse("the folders are not made before they are needed", CloudCaches.thumbsRoot(c).exists() || CloudCaches.openRoot(c).exists())
        val free = CloudCaches.freeBytes(c)()
        assertTrue("a real value (a folder that does not exist would say 0)", free > 0)
        assertEquals(cache.usableSpace.toDouble(), free.toDouble(), (64L shl 20).toDouble())
    }

    @Test
    fun forgettingRemovesBothFoldersAndNothingElseOfTheCache() {
        val cache = tmp.newFolder("cache")
        val c = contextOver(cache)
        File(CloudCaches.thumbsRoot(c), "stamp/" + "a".repeat(64)).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        File(CloudCaches.openRoot(c), "b".repeat(32) + "/0").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        val other = File(cache, "share/x.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(3)) }
        CloudCaches.forget(c)
        assertFalse(CloudCaches.thumbsRoot(c).exists())
        assertFalse(CloudCaches.openRoot(c).exists())
        assertTrue("another cache of the app stays", other.isFile)
    }

    @Test
    fun theStartSweepDeletesWhatAKilledProcessLeftOpen() {
        val cache = tmp.newFolder("cache")
        val c = contextOver(cache)
        val left = File(CloudCaches.openRoot(c), "c".repeat(32) + "/0").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        CloudCaches.sweepAtStart(c)
        val until = System.currentTimeMillis() + 5_000
        while (left.exists() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertFalse("what was left open is gone", left.exists())
        // App start sweeps on a thread of its own, never on the main one.
        val app = SourceScan.code(SourceScan.files().first { it.first == "GalleryApp.kt" }.second)
        val create = app.substring(app.indexOf("override fun onCreate()"), app.indexOf("override fun onTrimMemory("))
        assertTrue(create.contains("CloudCaches.sweepAtStart(this)"))
        val sweep = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/library/CloudCaches.kt" }.second)
        assertTrue(sweep.contains("Thread({ ChunkCache.sweepOnce(root) }"))
    }

    @Test
    fun theScreensMakeTheirCachesOnlyHereSoTheyMeasureTheRightVolume() {
        val makers = SourceScan.files().filter { (rel, f) ->
            rel != "backup/cloud/library/CloudCaches.kt" && Regex("""(?<![\w.])(ThumbStore|CloudOriginals)\(""").containsMatchIn(SourceScan.code(f).lines().filterNot { "class " in it }.joinToString("\n"))
        }.map { it.first }
        assertEquals("a ThumbStore or CloudOriginals made elsewhere picks its own free space", emptyList<String>(), makers)
        val code = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/library/CloudCaches.kt" }.second)
        assertTrue(code.contains("ThumbStore(reader, thumbsRoot(context), freeBytes = freeBytes(context))"))
        assertTrue(code.contains("CloudOriginals(reader, openRoot(context), sizeOf, freeBytes(context))"))
        assertTrue(code.contains("return { dir.usableSpace }"))
    }
}
