package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.cloud.library.CachePolicy
import com.markfoundry.sealedbucket.backup.cloud.library.CloudChunks
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryBucket
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryKit
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.NoBucket
import com.markfoundry.sealedbucket.backup.cloud.library.OpenResult
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalKit
import com.markfoundry.sealedbucket.backup.cloud.library.SavedCopies
import com.markfoundry.sealedbucket.backup.cloud.library.SealedStore
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbResult
import com.markfoundry.sealedbucket.backup.cloud.restore.ChunkBucket
import com.markfoundry.sealedbucket.backup.cloud.restore.FakeRestorePhone
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import com.markfoundry.sealedbucket.net.LoopbackNet
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The cloud library a repository makes ([Repository.library], [Repository.libraryParts]) and the caches it keeps under the host's folders (design 3.2,
 * 3.3; docs/CLOUD_BACKUP.md 13.9): the saved copies of what was opened, opened again offline with no request, counted for the destination in use,
 * swept and cleared; the visit's sessions, the phone's ports and the host's log. Moved from the app's CloudCachesTest with the code.
 */
class RepositoryLibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val keep by lazy { tmp.newFolder("keep") }
    private val cache by lazy { tmp.newFolder("cache") }
    private val media by lazy { File(cache, "cloud-media") }
    private val wrap = FakeDeviceWrap()
    private val consent = BucketConsent { _, _ -> true }
    private val place by lazy { Destination("127.0.0.1", rig.server.bucket, rig.prefix, rig.server.region) }
    private val scopes = CopyOnWriteArrayList<CoroutineScope>()
    private val cap = { CachePolicy.DEFAULT_CAP }
    private val stamp = "e".repeat(64)

    @After
    fun stop() {
        for (s in scopes) s.cancel()
        rig.close()
    }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }

    private val doors = BucketDoors { to, access -> BucketGateway(LoopbackNet.bucketPolicy(to.host, to.bucket, rig.server.port), LoopbackNet.transport(), consent, access, to.region) }

    private fun repository(destination: () -> Destination? = { place }, log: CoreLog = CoreLog.None) = Repository(Host(keep, cache, wrap, doors, consent, log), destination)

    private fun host(phone: FakeRestorePhone = FakeRestorePhone(), ledger: BackupLedger = MemoryLedger(), link: Link = Link.UNMETERED) =
        LibraryHost({ link }, { phone }, ledger, { "content://phone/${it.mediaId}" }, privateFolder = { it == "Private/" }, savedCap = cap)

    private fun save() {
        val access = rig.server.credentials
        CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save(access.keyId, access.secret, rig.code, rig.master, place.targetId)
    }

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

    private fun awaitGone(vararg files: File) {
        val until = System.currentTimeMillis() + 5_000
        while (files.any { it.exists() } && System.currentTimeMillis() < until) Thread.sleep(20)
    }

    @Test
    fun aPhotoOpenedThroughAVisitsOriginalsIsSavedAndTheNextVisitOpensItOfflineWithNoRequestUntilItIsCleared() {
        save()
        val repository = repository()
        val parts = repository.libraryParts(host())
        val p = Random(3).nextBytes(3 * CloudChunks.CHUNK + 5)
        rig.server.objects["o/" + id(1)] = Stored(OriginalKit.seal(rig.master, id(1), p), emptyMap())
        val online = rig.reader()
        val first = runBlocking { parts.originals(online) { p.size.toLong() }.photo(id(1), false) { _, _ -> } }
        assertArrayEquals(p, (first as OpenResult.InMemory).bytes)
        online.close()
        assertTrue("kept sealed under the host's cache folder", File(media, "${online.stamp}/${id(1)}").isFile)
        assertEquals("counted for the destination in use (its stamp is the session's)", 1, repository.savedCopies(cap).items)
        val bucket = NoBucket(rig)
        val offline = bucket.reader(online.stamp)
        val again = runBlocking { parts.originals(offline) { p.size.toLong() }.photo(id(1), false) { _, _ -> } }
        assertArrayEquals(p, (again as OpenResult.InMemory).bytes)
        assertEquals("offline, from the saved copy: not one request", 0, bucket.calls.get())
        // The library's Clear with no session: the saved list and the thumbnails go and the saved copies stay; the saved copies' clear empties them.
        val thumb = File(cache, "cloud-thumbs/${online.stamp}/${id(1)}").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        val list = File(keep, "cloud-library/x").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(1)) }
        parts.forgetSaved()
        assertFalse(thumb.exists() || list.exists())
        assertFalse("the folders go too, as the app's did", File(cache, "cloud-thumbs").exists() || File(keep, "cloud-library").exists())
        assertEquals("the thumbnails' clear is not the saved copies'", 1, repository.savedCopies(cap).items)
        repository.clearSavedCopies()
        assertEquals(SavedCopies(0, 0), repository.savedCopies(cap))
        val gone = runBlocking { parts.originals(offline) { p.size.toLong() }.photo(id(1), false) { _, _ -> } }
        assertTrue("$gone", gone is OpenResult.Failed)
        assertEquals(0, bucket.calls.get())
        offline.close()
    }

    @Test
    fun aVisitDropsAnotherKeysCopiesAndWhatExpiredOnAThreadOfItsOwn() {
        val now = System.currentTimeMillis()
        saved(media, 2)
        saved(media, 1)
        lastOpened(media, 1, now - CachePolicy.DAY_MS - CachePolicy.HOUR_MS)
        val other = File(media, "f".repeat(64) + "/" + id(3)).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        val reader = NoBucket(rig).reader(stamp)
        try {
            repository().libraryParts(host()).originals(reader) { null }
            val expired = File(media, "$stamp/${id(1)}")
            awaitGone(expired, other)
            assertFalse("another key's copies went", other.parentFile!!.exists())
            assertFalse("past its day", expired.exists())
            assertTrue("within its day", File(media, "$stamp/${id(2)}").isFile)
        } finally {
            reader.close()
        }
    }

    @Test
    fun theCountsAreThoseOfTheDestinationInUseAndANewCapSweepsAtOnce() {
        save()
        val repository = repository()
        val mine = rig.reader().use { it.stamp }
        val now = System.currentTimeMillis()
        saved(media, 2, mine)
        saved(media, 1, mine)
        lastOpened(media, 1, now - CachePolicy.DAY_MS - CachePolicy.HOUR_MS, mine)
        // Copies under another key or place (a setup that kept another key here): not counted, and they go when counted.
        val other = File(media, "f".repeat(64) + "/" + id(3)).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        assertEquals("the copy past its day is not counted", 1, repository.savedCopies(cap).items)
        assertFalse("and it went", File(media, "$mine/${id(1)}").exists())
        assertFalse(other.parentFile!!.exists())
        assertEquals("nothing without a destination", SavedCopies(0, 0), repository({ null }).savedCopies(cap))
        // A copy past its day under a stamp no count has looked at: a sweep after a new cap takes it at once.
        val later = "d".repeat(64)
        saved(media, 4, later)
        lastOpened(media, 4, now - CachePolicy.DAY_MS - CachePolicy.HOUR_MS, later)
        repository.sweepSaved(cap)
        assertFalse(File(media, "$later/${id(4)}").exists())
        assertEquals(1, repository.savedCopies(cap).items)
    }

    @Test
    fun theOpenSweepDeletesWhatAKilledProcessLeftOpenAndEveryCopyPastItsDay() {
        val left = File(cache, "cloud-open/" + "c".repeat(32) + "/0").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        saved(media, 2)
        saved(media, 1)
        lastOpened(media, 1, System.currentTimeMillis() - CachePolicy.DAY_MS - CachePolicy.HOUR_MS)
        val old = File(media, "$stamp/${id(1)}")
        assertTrue(old.isFile)
        repository().sweepOpen(cap)
        assertFalse("what was left open is gone", left.exists())
        assertFalse("a saved copy past its day is gone", old.exists())
        assertTrue("one opened today stays", File(media, "$stamp/${id(2)}").isFile)
    }

    @Test
    fun clearWithNoVisitTakesTheSavedListTheThumbnailsAndTheKeptOriginalsAndNothingElse() {
        // The Back up page's Clear: what a visit's own Clear takes (its saved list and thumbnails, then the kept originals), with no visit open.
        save()
        val mine = rig.reader().use { it.stamp }
        val list = File(keep, "cloud-library/$mine/s.bin").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        val thumb = File(cache, "cloud-thumbs/$mine/" + id(1)).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        saved(media, 2, mine)
        val open = File(cache, "cloud-open/" + "c".repeat(32) + "/0").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        assertEquals(1, repository().savedCopies(cap).items)
        repository().clearSaved()
        assertFalse("the saved list", list.exists())
        assertFalse("the saved thumbnails", thumb.exists())
        assertEquals("the kept originals", 0, repository().savedCopies(cap).items)
        assertTrue("what is open now stays (it reads from the bucket)", open.isFile)
        assertTrue("and the keys stay", File(keep, "cloud-secrets.bin").isFile)
    }

    @Test
    fun aVisitIsMadeOfTheRepositorysSessionsTheHostsPortsAndItsLog() {
        save()
        val lines = CopyOnWriteArrayList<String>()
        val log = object : CoreLog {
            override fun d(tag: String, message: String) {
                lines += "$tag: $message"
            }

            override fun i(tag: String, message: String) {
                lines += "$tag: $message"
            }

            override fun w(tag: String, message: String) {
                lines += "$tag: $message"
            }
        }
        LibraryBucket.put(rig, LibraryKit.name(1), 1, (1..3).map { LibraryKit.entry(it, folder = if (it == 2) "Private/" else "DCIM/Camera/") })
        rig.server.objects[rig.prefix + "t/" + LibraryKit.id(1)] = Stored(rig.sealThumb(LibraryKit.id(1), byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1)), emptyMap())
        val phone = FakeRestorePhone().apply { add("IMG_9.jpg", ByteArray(900)) }
        val asked = CopyOnWriteArrayList<String>()
        val ledger = object : BackupLedger by MemoryLedger() {
            override fun records(target: String): Map<String, BackupRecord> {
                asked += target
                return emptyMap()
            }
        }
        val library = repository(log = log).library(host(phone, ledger))
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        val end = System.currentTimeMillis() + 15_000
        while (library.state.value !is LibraryState.Ready) {
            if (System.currentTimeMillis() > end) fail("not ready: ${library.state.value}")
            Thread.sleep(10)
        }
        val rows = (library.state.value as LibraryState.Ready).rows
        assertEquals(3, rows.size)
        assertTrue("the host's private folders blur their tiles", rows.isPrivate(rows.indexOf(LibraryKit.id(2))))
        assertTrue(runBlocking { library.thumbs.jpeg(LibraryKit.id(1), allowMetered = false) } is ThumbResult.Jpeg)
        assertTrue("the thumbnail is kept under the host's cache folder", File(cache, "cloud-thumbs").walkTopDown().any { it.isFile })
        assertTrue("the saved list under the folder kept out of a device backup", File(keep, "cloud-library").walkTopDown().any { it.isFile })
        // The phone's own file is found by the id a backup would give it now, at the host's address for it, and the ledger of this destination is read.
        val source = phone.library().single()
        val here = rig.reader().use { ChunkBucket(it).idOf(source) }
        assertEquals("content://phone/${source.mediaId}", runBlocking { library.thumbs.onPhone(here) })
        assertTrue(asked.isNotEmpty() && asked.all { it == place.targetId })
        runBlocking { library.originals.photo(LibraryKit.id(3), allowMetered = false) { _, _ -> } }
        library.end()
        for (from in listOf("CloudLibrary: visit: Done", "LibraryIndex: visit:", "SegmentCache: prepare:", "ThumbStore: prepare:", "SealedStore: load:", "CloudReader: ")) {
            assertTrue("$from: $lines", lines.any { it.startsWith(from) })
        }
    }
}
