@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud.library

import android.content.Context
import android.content.ContextWrapper
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.library.CachePolicy
import com.markfoundry.sealedbucket.backup.cloud.library.CloudChunks
import com.markfoundry.sealedbucket.backup.cloud.library.SealedStore
import com.markfoundry.sealedbucket.backup.cloud.restore.FakeRestorePhone
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The app's side of the cloud library's caches: the sweep at app start and when the app comes back, the owner's cap, the forget of Stop using, and
 * that the visit's caches are made in the package's one place. Where they live, the saved copies and their counts are the package's
 * (`LibraryCachesTest`, `RepositoryLibraryTest`). A context of its own over a temporary cache folder: the real files are made and removed.
 */
class CloudCachesTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The cache folder, and a files folder beside it for `cloud.json` (the cap): a context with no files folder would read `cloud.json` from the working folder. */
    private fun contextOver(cache: File): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File = cache
        override fun getFilesDir(): File = File(cache.parentFile, "files").apply { mkdirs() }
        override fun getNoBackupFilesDir(): File = File(cache.parentFile, "no_backup").apply { mkdirs() }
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
    fun forgettingRemovesEveryFolderAndNothingElseOfTheCacheAndAVideoStillOpenWritesNothingBack() {
        val cache = tmp.newFolder("cache")
        val c = contextOver(cache)
        File(File(c.cacheDir, "cloud-thumbs"), "stamp/" + "a".repeat(64)).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        File(File(c.cacheDir, "cloud-open"), "b".repeat(32) + "/0").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        val other = File(cache, "share/x.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(3)) }
        // A session's store with an object open (a video playing) while Stop using runs.
        val live = SealedStore.of(File(c.cacheDir, "cloud-media"), stamp, { CachePolicy.DEFAULT_CAP }, { Long.MAX_VALUE / 4 })
        val length = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, 10)
        assertTrue(live.putHead(id(1), ByteArray(CloudChunks.HEAD), length, 0))
        val lease = live.open(id(1))
        CloudSession.phoneRepository(c).forgetLocal(FakeRestorePhone())
        assertFalse(File(c.cacheDir, "cloud-thumbs").exists())
        assertFalse(File(c.cacheDir, "cloud-open").exists())
        assertFalse(File(c.cacheDir, "cloud-media").exists())
        assertTrue("another cache of the app stays", other.isFile)
        // The video closes after: no index of the forgotten destination comes back, and nothing more is kept by that store.
        lease.close()
        assertFalse(live.putHead(id(2), ByteArray(CloudChunks.HEAD), length, 0))
        assertFalse("nothing of the forgotten destination is written again", File(c.cacheDir, "cloud-media").exists())
        assertFalse("the next session has a store of its own", live === SealedStore.of(File(c.cacheDir, "cloud-media"), stamp, { 0 }, { 0 }))
    }

    @Test
    fun theStartSweepDeletesWhatAKilledProcessLeftOpen() {
        val cache = tmp.newFolder("cache")
        val c = contextOver(cache)
        val left = File(File(c.cacheDir, "cloud-open"), "c".repeat(32) + "/0").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        val now = System.currentTimeMillis()
        saved(File(c.cacheDir, "cloud-media"), 2)
        saved(File(c.cacheDir, "cloud-media"), 1)
        lastOpened(File(c.cacheDir, "cloud-media"), 1, now - CachePolicy.DAY_MS - CachePolicy.HOUR_MS)
        val old = File(File(c.cacheDir, "cloud-media"), "$stamp/${id(1)}")
        assertTrue(old.isFile)
        CloudCaches.sweepAtStart(c)
        val until = System.currentTimeMillis() + 5_000
        while ((left.exists() || old.exists()) && System.currentTimeMillis() < until) Thread.sleep(20)
        assertFalse("what was left open is gone", left.exists())
        assertFalse("a saved copy past its day is gone", old.exists())
        assertTrue("one opened today stays", File(File(c.cacheDir, "cloud-media"), "$stamp/${id(2)}").isFile)
        // App start sweeps on a thread of its own, never on the main one.
        val app = SourceScan.code(SourceScan.files().first { it.first == "GalleryApp.kt" }.second)
        val create = app.substring(app.indexOf("override fun onCreate()"), app.indexOf("override fun onTrimMemory("))
        assertTrue(create.contains("CloudCaches.sweepAtStart(this)"))
        val sweep = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/library/CloudCaches.kt" }.second)
        assertTrue(sweep.contains("background(\"cloud-cache-sweep\") {"))
        assertTrue(sweep.contains("Thread(work, name)"))
        // What it sweeps is the package's (RepositoryLibraryTest), over the phone's repository and its cache folder, made on the sweep's thread.
        val sweepNow = sweep.substring(sweep.indexOf("fun sweepNow("), sweep.indexOf("private val sweeping"))
        val onItsThread = sweepNow.substring(sweepNow.indexOf("background(\"cloud-cache-sweep\") {"))
        assertEquals(1, Regex(Regex.escape("CloudSession.phoneRepository(app).sweepOpen(cap)")).findAll(onItsThread).count())
        assertEquals("the repository is made only there", 1, Regex(Regex.escape("phoneRepository(")).findAll(sweepNow).count())
    }

    @Test
    fun theSweepWhenTheAppComesBackRunsOnItsOwnThreadOneAtATime() {
        // A sweep an earlier test started (or an app start) ends first: this test owns the one at a time.
        assertTrue(CloudCaches.awaitSweep(10_000))
        val c = contextOver(tmp.newFolder("cache"))
        val media = File(c.cacheDir, "cloud-media")
        saved(media, 2)
        saved(media, 1)
        lastOpened(media, 1, System.currentTimeMillis() - CachePolicy.DAY_MS - CachePolicy.HOUR_MS)
        val old = File(media, "$stamp/${id(1)}")
        // The sweep held on its own thread, where the phone's repository is made (the store's own lock is the engine's now, out of a test's reach):
        // it waits there, and the calls made meanwhile start no other.
        val held = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        // The stub jar's wrapper hands nothing on to its base: every folder is given here.
        val slow = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this

            override fun getFilesDir(): File = c.filesDir

            override fun getNoBackupFilesDir(): File = c.noBackupFilesDir

            override fun getCacheDir(): File {
                if (Thread.currentThread().name == "cloud-cache-sweep") {
                    held.countDown()
                    go.await(10, java.util.concurrent.TimeUnit.SECONDS)
                }
                return c.cacheDir
            }
        }
        val started = CloudCaches.sweepsStarted.get()
        try {
            CloudCaches.sweepNow(slow)
            assertTrue(held.await(5, java.util.concurrent.TimeUnit.SECONDS))
            repeat(2) { CloudCaches.sweepNow(slow) }
            assertEquals("one sweep at a time", 1, CloudCaches.sweepsStarted.get() - started)
            assertFalse("it waits, off the caller's thread", CloudCaches.awaitSweep(200))
            assertTrue(old.exists())
        } finally {
            go.countDown()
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
    fun theCapIsTheOwnersChoiceInCloudJsonReadAtEveryUseAndANewOneSweepsAtOnce() {
        val c = contextOver(tmp.newFolder("cache"))
        val config = CloudStores.config(c)
        val before = config.flow.value.savedCapBytes
        try {
            assertEquals(CachePolicy.capOrDefault(before), CloudCaches.capBytes(c))
            val now = System.currentTimeMillis()
            saved(File(c.cacheDir, "cloud-media"), 2)
            saved(File(c.cacheDir, "cloud-media"), 1)
            lastOpened(File(c.cacheDir, "cloud-media"), 1, now - CachePolicy.DAY_MS - CachePolicy.HOUR_MS)
            // A copy past its day under a stamp no count has looked at: a new cap sweeps it at once.
            val later = "d".repeat(64)
            saved(File(c.cacheDir, "cloud-media"), 4, later)
            lastOpened(File(c.cacheDir, "cloud-media"), 4, now - CachePolicy.DAY_MS - CachePolicy.HOUR_MS, later)
            CloudCaches.setCapBytes(c, 5 * CachePolicy.GB)
            assertFalse("a new cap sweeps at once: the copy past its day went", File(File(c.cacheDir, "cloud-media"), "$later/${id(4)}").exists())
            assertEquals(5 * CachePolicy.GB, config.flow.value.savedCapBytes)
            assertEquals(5 * CachePolicy.GB, CloudCaches.capBytes(c))
            assertFalse("and so did the one of the destination in use", File(File(c.cacheDir, "cloud-media"), "$stamp/${id(1)}").exists())
            assertTrue("a copy within its day stays", File(File(c.cacheDir, "cloud-media"), "$stamp/${id(2)}").isFile)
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
            // The counts of the Back up page and Settings are the package's (RepositoryLibraryTest) under this cap, read again (it sees 1 match).
            assertEquals(1, Regex(Regex.escape("CloudSession.phoneRepository(context).savedCopies(cap(context))")).findAll(code).count())
        } finally {
            config.update { it.copy(savedCapBytes = before) }
        }
    }

    @Test
    fun theScreensMakeTheirCachesOnlyHereSoTheyMeasureTheRightVolume() {
        // The visit's ThumbStore and CloudOriginals are the package's now (LibraryCaches): made there only, so they measure the volume their files go to.
        val maker = Regex("""(?<![\w.])(ThumbStore|CloudOriginals)\(""")
        val made = SourceScan.files().associate { (rel, f) -> rel to maker.findAll(SourceScan.code(f).lines().filterNot { "class " in it }.joinToString("\n")).count() }.filterValues { it > 0 }
        assertEquals("a ThumbStore or CloudOriginals made elsewhere picks its own free space", mapOf("backup/cloud/LibraryCaches.kt" to 2), made)
        val code = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/LibraryCaches.kt" }.second)
        fun count(what: String) = Regex(Regex.escape(what)).findAll(code).count()
        assertEquals(1, count("ThumbStore(reader, thumbs, freeBytes = free, takenOf = takenOf, phone = phone(reader), log = host.log)"))
        assertEquals(1, count("CloudOriginals(reader, open, sizeOf, free, store = store, phone = phone(reader))"))
        assertEquals(1, count("SealedStore.of(media, reader.stamp, library.savedCap, free, log = host.log)"))
        assertEquals("the cache folder's own free space", 1, count("val free: () -> Long = host.cache.let { dir -> { dir.usableSpace } }"))
        assertEquals("the folders are the host's cache", 3, count("File(host.cache, RepoFiles."))
        // The fifth is Delete from cloud's forgetIds: it opens the saved copies of one destination to drop those of the ids that are gone.
        assertEquals("the log goes to the index, the thumbnails, the saved copies, the look at the phone and the saved copies a delete drops (forgetIds)", 5, count("log = host.log"))
        assertEquals("forgetIds opens the saved copies as the visit does, with the same log", 1, count("val copies = SealedStore.of(media, stamp, cap, free, log = host.log)"))
        // The phone gives the cap it reads again at every write and sweep, the one Settings writes.
        val phone = SourceScan.code(SourceScan.files().first { it.first == "ui/cloudlib/PhoneLibrary.kt" }.second)
        assertEquals(1, Regex(Regex.escape("savedCap = CloudCaches.cap(app),")).findAll(phone).count())
    }
}
