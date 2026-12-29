package com.markfoundry.gallery.backup.cloud.library

import android.content.Context
import android.content.ContextWrapper
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudRig
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.net.FakeS3Server.Stored
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Where the cloud library's caches live and what free space they are measured against (design 3.2, 3.3), the sweep at app start, and the forget of
 * Stop using. A context of its own over a temporary cache folder: the real files are made and removed.
 */
class CloudCachesTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The cache folder, and a files folder beside it for `cloud.json` (the cap): a context with no files folder would read `cloud.json` from the working folder. */
    private fun contextOver(cache: File): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File = cache
        override fun getFilesDir(): File = File(cache.parentFile, "files").apply { mkdirs() }
    }

    private val stamp = "e".repeat(64)

    private fun id(n: Int) = "%064x".format(n)

    /** One saved copy of [n] (a head and its one chunk) under [root], opened now. */
    private fun saved(root: File, n: Int, stamp: String = this.stamp) {
        val length = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, 10)
        val s = SealedStore(root, stamp, { CachePolicy.DEFAULT_CAP }, { Long.MAX_VALUE / 4 })
        assertTrue(s.putHead(id(n), ByteArray(CloudChunks.HEAD), length, 0))
        assertTrue(s.putChunk(id(n), 0, ByteArray(SealedStore.sealedLength(length, 0)), 0, SealedStore.sealedLength(length, 0)))
    }

    /** [n] as an earlier process left it: last opened at [openedMs] (its line of the index says so). */
    private fun lastOpened(root: File, n: Int, openedMs: Long, stamp: String = this.stamp) {
        val index = File(root, "$stamp/${SealedStore.INDEX}")
        index.writeText(index.readText().lines().joinToString("\n") { line -> line.split(' ').let { p -> if (p.size == 5 && p[0] == id(n)) "${p[0]} ${p[1]} $openedMs ${p[3]} ${p[4]}" else line } })
    }

    @Test
    fun bothFoldersAreUnderTheCacheAndTheFreeSpaceIsTheCachesVolume() {
        val cache = tmp.newFolder("cache")
        val c = contextOver(cache)
        assertEquals(File(cache, ThumbStore.DIR), CloudCaches.thumbsRoot(c))
        assertEquals(File(cache, ChunkCache.DIR), CloudCaches.openRoot(c))
        assertEquals(File(cache, SealedStore.DIR), CloudCaches.mediaRoot(c))
        assertFalse("the folders are not made before they are needed", CloudCaches.thumbsRoot(c).exists() || CloudCaches.openRoot(c).exists() || CloudCaches.mediaRoot(c).exists())
        val free = CloudCaches.freeBytes(c)()
        assertTrue("a real value (a folder that does not exist would say 0)", free > 0)
        assertEquals(cache.usableSpace.toDouble(), free.toDouble(), (64L shl 20).toDouble())
    }

    @Test
    fun forgettingRemovesEveryFolderAndNothingElseOfTheCacheAndAVideoStillOpenWritesNothingBack() {
        val cache = tmp.newFolder("cache")
        val c = contextOver(cache)
        File(CloudCaches.thumbsRoot(c), "stamp/" + "a".repeat(64)).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        File(CloudCaches.openRoot(c), "b".repeat(32) + "/0").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        val other = File(cache, "share/x.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(3)) }
        // A session's store with an object open (a video playing) while Stop using runs.
        val live = SealedStore.of(CloudCaches.mediaRoot(c), stamp, { CachePolicy.DEFAULT_CAP }, { Long.MAX_VALUE / 4 })
        val length = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, 10)
        assertTrue(live.putHead(id(1), ByteArray(CloudChunks.HEAD), length, 0))
        val lease = live.open(id(1))
        CloudCaches.forget(c)
        assertFalse(CloudCaches.thumbsRoot(c).exists())
        assertFalse(CloudCaches.openRoot(c).exists())
        assertFalse(CloudCaches.mediaRoot(c).exists())
        assertTrue("another cache of the app stays", other.isFile)
        // The video closes after: no index of the forgotten destination comes back, and nothing more is kept by that store.
        lease.close()
        assertFalse(live.putHead(id(2), ByteArray(CloudChunks.HEAD), length, 0))
        assertFalse("nothing of the forgotten destination is written again", CloudCaches.mediaRoot(c).exists())
        assertFalse("the next session has a store of its own", live === SealedStore.of(CloudCaches.mediaRoot(c), stamp, { 0 }, { 0 }))
    }

    @Test
    fun theStartSweepDeletesWhatAKilledProcessLeftOpen() {
        val cache = tmp.newFolder("cache")
        val c = contextOver(cache)
        val left = File(CloudCaches.openRoot(c), "c".repeat(32) + "/0").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        val now = System.currentTimeMillis()
        saved(CloudCaches.mediaRoot(c), 2)
        saved(CloudCaches.mediaRoot(c), 1)
        lastOpened(CloudCaches.mediaRoot(c), 1, now - CachePolicy.DAY_MS - CachePolicy.HOUR_MS)
        val old = File(CloudCaches.mediaRoot(c), "$stamp/${id(1)}")
        assertTrue(old.isFile)
        CloudCaches.sweepAtStart(c)
        val until = System.currentTimeMillis() + 5_000
        while ((left.exists() || old.exists()) && System.currentTimeMillis() < until) Thread.sleep(20)
        assertFalse("what was left open is gone", left.exists())
        assertFalse("a saved copy past its day is gone", old.exists())
        assertTrue("one opened today stays", File(CloudCaches.mediaRoot(c), "$stamp/${id(2)}").isFile)
        // App start sweeps on a thread of its own, never on the main one.
        val app = SourceScan.code(SourceScan.files().first { it.first == "GalleryApp.kt" }.second)
        val create = app.substring(app.indexOf("override fun onCreate()"), app.indexOf("override fun onTrimMemory("))
        assertTrue(create.contains("CloudCaches.sweepAtStart(this)"))
        val sweep = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/library/CloudCaches.kt" }.second)
        assertTrue(sweep.contains("background(\"cloud-cache-sweep\") {"))
        assertTrue(sweep.contains("Thread(work, name)"))
    }

    @Test
    fun theSweepWhenTheAppComesBackRunsOnItsOwnThreadOneAtATime() {
        // A sweep an earlier test started (or an app start) ends first: this test owns the one at a time.
        assertTrue(CloudCaches.awaitSweep(10_000))
        val c = contextOver(tmp.newFolder("cache"))
        val media = CloudCaches.mediaRoot(c)
        saved(media, 2)
        saved(media, 1)
        lastOpened(media, 1, System.currentTimeMillis() - CachePolicy.DAY_MS - CachePolicy.HOUR_MS)
        val old = File(media, "$stamp/${id(1)}")
        // The store's lock held (a first load, a write): the sweep waits on its thread, and the calls made meanwhile start no other.
        val store = SealedStore.of(media, stamp, { CachePolicy.DEFAULT_CAP }, { Long.MAX_VALUE / 4 })
        val held = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        val holder = Thread {
            synchronized(store) {
                held.countDown()
                go.await(10, java.util.concurrent.TimeUnit.SECONDS)
            }
        }.apply { start() }
        val started = CloudCaches.sweepsStarted.get()
        try {
            assertTrue(held.await(5, java.util.concurrent.TimeUnit.SECONDS))
            repeat(3) { CloudCaches.sweepNow(c) }
            assertEquals("one sweep at a time", 1, CloudCaches.sweepsStarted.get() - started)
            assertFalse("it waits, off the caller's thread", CloudCaches.awaitSweep(200))
            assertTrue(old.exists())
        } finally {
            go.countDown()
            holder.join(5_000)
        }
        assertTrue(CloudCaches.awaitSweep(5_000))
        assertFalse("past its day", old.exists())
        // The next call after it ended sweeps again.
        saved(media, 3, "c".repeat(64))
        lastOpened(media, 3, System.currentTimeMillis() - CachePolicy.DAY_MS - CachePolicy.HOUR_MS, "c".repeat(64))
        val next = File(media, "${"c".repeat(64)}/${id(3)}")
        CloudCaches.sweepNow(c)
        assertEquals(2, CloudCaches.sweepsStarted.get() - started)
        assertTrue(CloudCaches.awaitSweep(5_000))
        assertFalse(next.exists())
    }

    @Test
    fun aPhotoOpenedThroughTheScreensOriginalsIsSavedAndTheNextVisitOpensItOfflineWithNoRequestUntilItIsCleared() {
        val c = contextOver(tmp.newFolder("cache"))
        val rig = CloudRig(tmp.newFolder()).also { it.writeRepo() }
        try {
            val p = Random(3).nextBytes(3 * CloudChunks.CHUNK + 5)
            rig.server.objects["o/" + id(1)] = Stored(CloudChunksTest.seal(rig.master, id(1), p), emptyMap())
            val online = rig.reader()
            val first = runBlocking { CloudCaches.originals(c, online) { p.size.toLong() }.photo(id(1), false) { _, _ -> } }
            assertArrayEquals(p, (first as OpenResult.InMemory).bytes)
            online.close()
            assertTrue("kept sealed under the media folder", File(CloudCaches.mediaRoot(c), "${online.stamp}/${id(1)}").isFile)
            assertEquals(1, CloudCaches.savedCopies(c, online.stamp).items)
            val bucket = NoBucket(rig)
            val offline = bucket.reader(online.stamp)
            val again = runBlocking { CloudCaches.originals(c, offline) { p.size.toLong() }.photo(id(1), false) { _, _ -> } }
            assertArrayEquals(p, (again as OpenResult.InMemory).bytes)
            assertEquals("offline, from the saved copy: not one request", 0, bucket.calls.get())
            // The library's Clear: its thumbnails' clear alone leaves the saved copies (the screens call both), the saved copies' clear empties them.
            File(CloudCaches.thumbsRoot(c), "${online.stamp}/${id(1)}").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
            ThumbStore.forget(CloudCaches.thumbsRoot(c))
            assertEquals("the thumbnails' clear is not the saved copies'", 1, CloudCaches.savedCopies(c, online.stamp).items)
            CloudCaches.clearSavedCopies(c)
            assertFalse(CloudCaches.thumbsRoot(c).exists())
            assertEquals(SealedStore.Saved(0, 0), CloudCaches.savedCopies(c, online.stamp))
            val gone = runBlocking { CloudCaches.originals(c, offline) { p.size.toLong() }.photo(id(1), false) { _, _ -> } }
            assertTrue("$gone", gone is OpenResult.Failed)
            assertEquals(0, bucket.calls.get())
            offline.close()
        } finally {
            rig.close()
        }
    }

    @Test
    fun aLibraryVisitDropsAnotherKeysCopiesAndWhatExpiredOnAThreadOfItsOwn() {
        val c = contextOver(tmp.newFolder("cache"))
        val rig = CloudRig(tmp.newFolder()).also { it.writeRepo() }
        val now = System.currentTimeMillis()
        saved(CloudCaches.mediaRoot(c), 2)
        saved(CloudCaches.mediaRoot(c), 1)
        lastOpened(CloudCaches.mediaRoot(c), 1, now - CachePolicy.DAY_MS - CachePolicy.HOUR_MS)
        val other = File(CloudCaches.mediaRoot(c), "f".repeat(64) + "/" + id(3)).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        val reader = NoBucket(rig).reader(stamp)
        try {
            CloudCaches.originals(c, reader) { null }
            val expired = File(CloudCaches.mediaRoot(c), "$stamp/${id(1)}")
            val until = System.currentTimeMillis() + 5_000
            while ((expired.exists() || other.exists()) && System.currentTimeMillis() < until) Thread.sleep(20)
            assertFalse("another key's copies went", other.parentFile!!.exists())
            assertFalse("past its day", expired.exists())
            assertTrue("within its day", File(CloudCaches.mediaRoot(c), "$stamp/${id(2)}").isFile)
        } finally {
            reader.close()
            rig.close()
        }
    }

    @Test
    fun theCapIsTheOwnersChoiceInCloudJsonReadAtEveryUseAndANewOneSweepsAtOnce() {
        val c = contextOver(tmp.newFolder("cache"))
        val config = CloudStores.config(c)
        val before = config.flow.value.savedCapBytes
        try {
            assertEquals(CachePolicy.capOrDefault(before), CloudCaches.capBytes(c))
            val now = System.currentTimeMillis()
            saved(CloudCaches.mediaRoot(c), 2)
            saved(CloudCaches.mediaRoot(c), 1)
            lastOpened(CloudCaches.mediaRoot(c), 1, now - CachePolicy.DAY_MS - CachePolicy.HOUR_MS)
            // Copies under another key or place (a setup that kept another key here): not counted, and they go when counted.
            val other = File(CloudCaches.mediaRoot(c), "f".repeat(64) + "/" + id(3)).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
            assertEquals("the copy past its day is not counted", 1, CloudCaches.savedCopies(c, stamp).items)
            assertFalse("and it went", File(CloudCaches.mediaRoot(c), "$stamp/${id(1)}").exists())
            assertFalse(other.parentFile!!.exists())
            assertEquals("nothing without a destination", SealedStore.Saved(0, 0), CloudCaches.savedCopies(c, null))
            // A copy past its day under a stamp no count has looked at: a new cap sweeps it at once.
            val later = "d".repeat(64)
            saved(CloudCaches.mediaRoot(c), 4, later)
            lastOpened(CloudCaches.mediaRoot(c), 4, now - CachePolicy.DAY_MS - CachePolicy.HOUR_MS, later)
            CloudCaches.setCapBytes(c, 5 * CachePolicy.GB)
            assertFalse("a new cap sweeps at once: the copy past its day went", File(CloudCaches.mediaRoot(c), "$later/${id(4)}").exists())
            assertEquals(5 * CachePolicy.GB, config.flow.value.savedCapBytes)
            assertEquals(5 * CachePolicy.GB, CloudCaches.capBytes(c))
            assertEquals(1, CloudCaches.savedCopies(c, stamp).items)
            for (bad in listOf(0L, -1L, 3 * CachePolicy.GB, 11 * CachePolicy.GB)) {
                try {
                    CloudCaches.setCapBytes(c, bad)
                    fail("$bad")
                } catch (_: IllegalArgumentException) {
                }
            }
            assertEquals(5 * CachePolicy.GB, CloudCaches.capBytes(c))
            // Every store reads the cap again at each write and sweep (a value taken once would keep the old one).
            val code = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/library/CloudCaches.kt" }.second)
            assertTrue(code.contains("return { capBytes(app) }"))
        } finally {
            config.update { it.copy(savedCapBytes = before) }
        }
    }

    @Test
    fun theScreensMakeTheirCachesOnlyHereSoTheyMeasureTheRightVolume() {
        val makers = SourceScan.files().filter { (rel, f) ->
            rel != "backup/cloud/library/CloudCaches.kt" && Regex("""(?<![\w.])(ThumbStore|CloudOriginals)\(""").containsMatchIn(SourceScan.code(f).lines().filterNot { "class " in it }.joinToString("\n"))
        }.map { it.first }
        assertEquals("a ThumbStore or CloudOriginals made elsewhere picks its own free space", emptyList<String>(), makers)
        val code = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/library/CloudCaches.kt" }.second)
        assertTrue(code.contains("ThumbStore(reader, thumbsRoot(context), freeBytes = freeBytes(context), takenOf = takenOf, phone = phone(context, reader), log = AppLog)"))
        assertTrue(code.contains("CloudOriginals(reader, openRoot(context), sizeOf, freeBytes(context), store = store, phone = phone(context, reader))"))
        assertTrue(code.contains("SealedStore.of(mediaRoot(context), reader.stamp, cap(context), freeBytes(context), log = AppLog)"))
        assertTrue(code.contains("return { dir.usableSpace }"))
    }
}
