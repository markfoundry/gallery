package com.markfoundry.sealedbucket.backup.cloud

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Where a repository's library keeps its caches and what free space they are measured against (design 3.2, 3.3). Moved from the app's CloudCachesTest. */
class LibraryCachesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun theFoldersAreUnderTheHostsCacheAndTheFreeSpaceIsTheCachesVolume() {
        val cache = tmp.newFolder("cache")
        val keep = tmp.newFolder("keep")
        val caches = LibraryCaches(Host(keep, cache, FakeDeviceWrap(), { _, _ -> null }, { _, _ -> true }))
        // Literals: a renamed folder is a phone's saved copies lost without a word.
        assertEquals(File(cache, "cloud-thumbs"), caches.thumbs)
        assertEquals(File(cache, "cloud-open"), caches.open)
        assertEquals(File(cache, "cloud-media"), caches.media)
        assertFalse("the folders are not made before they are needed", caches.thumbs.exists() || caches.open.exists() || caches.media.exists())
        val free = caches.free()
        assertTrue("a real value (a folder that does not exist would say 0)", free > 0)
        assertEquals(cache.usableSpace.toDouble(), free.toDouble(), (64L shl 20).toDouble())
    }
}
