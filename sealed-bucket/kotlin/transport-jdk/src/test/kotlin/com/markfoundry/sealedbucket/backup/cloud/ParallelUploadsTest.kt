package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupControl
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.KeyedTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.PauseKind
import com.markfoundry.sealedbucket.backup.SimulatedKill
import com.markfoundry.sealedbucket.backup.SourceReader
import com.markfoundry.sealedbucket.backup.UploadSlots
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.BucketRequest
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.net.NetError
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Several files at once to one bucket (docs/CLOUD_BACKUP.md 13.11): the real engine, target and client against the signature-checking fake. The
 * waits that order the uploads are latches the fake holds a request on, never sleeps; a client's own waits only count time.
 */
class ParallelUploadsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()

    /** The phone's files, opened from the uploads' threads ([MemoryPhone] counts its opens in a plain list). */
    private val reader = SourceReader { s -> synchronized(phone) { phone.open(s) } }
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val mib = 1024 * 1024

    @After
    fun stop() = rig.close()

    private fun engine(target: KeyedTarget, ledger: BackupLedger = this.ledger, reader: SourceReader = this.reader) =
        BackupEngine(target, ledger, reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    private fun video(id: Long, size: Int = 9 * mib) = phone.add(id, name = "VID_$id.mp4", size = size)

    private fun uploadThreads() = Thread.getAllStackTraces().keys.count { it.name == "backup-upload" && it.isAlive }

    private fun await(latch: CountDownLatch) = latch.await(10, TimeUnit.SECONDS)

    private fun sha(bytes: ByteArray) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** A client of [rig] over [transport], whose waits only count time: each thread's clock moves by its own waits, as it would if it slept. */
    private fun client(transport: BucketTransport, consent: BucketConsent = BucketConsent { _, _ -> true }, sleep: (Long) -> Unit = {}): S3Client {
        val slept = ThreadLocal.withInitial { 0L }
        val gateway = BucketGateway(LoopbackNet.bucketPolicy("127.0.0.1", rig.server.bucket, rig.server.port), transport, consent, { rig.server.credentials }, rig.server.region)
        return S3Client(gateway, "", stop = { rig.stopped }, sleep = { ms -> slept.set(slept.get() + ms); sleep(ms) }, now = { System.currentTimeMillis() + slept.get() })
    }

    private fun live() = LoopbackNet.transport()

    /** A stream that stops at byte [at] until the other files of [meeting] got there too: two files that are read at once, or the test fails. */
    private class MeetAt(private val input: InputStream, private val at: Int, private val meeting: CyclicBarrier) : InputStream() {
        private var read = 0

        override fun read(): Int = throw UnsupportedOperationException()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (read == at) {
                try {
                    meeting.await(10, TimeUnit.SECONDS)
                } catch (e: Exception) {
                    throw IOException("the other file never came", e)
                }
            }
            val n = input.read(b, off, if (read < at) minOf(len, at - read) else len)
            if (n > 0) read += n
            return n
        }
    }

    /** [size] bytes made as they are read (a long video the phone need not hold). */
    private class Made(private val size: Long, private val seed: Long) : InputStream() {
        private var at = 0L

        override fun read(): Int = throw UnsupportedOperationException()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= size) return -1
            val n = minOf(len.toLong(), size - at).toInt()
            for (i in 0 until n) b[off + i] = ((at + i) * 31 + seed).toByte()
            at += n
            return n
        }
    }

    /** A consent that is withdrawn once: counts the yeses it gives, and keeps the count as it stood at the withdrawal. */
    private class WithdrawableConsent : BucketConsent {
        private val lock = Any()
        private var withdrawn = false
        private var yeses = 0
        private var yesesBefore = -1

        override fun allows(host: String, bucket: String) = synchronized(lock) { !withdrawn && ++yeses > 0 }

        fun withdraw() {
            synchronized(lock) {
                if (!withdrawn) yesesBefore = yeses
                withdrawn = true
            }
        }

        /** The yeses given before the withdrawal (-1 while it has not come). */
        val allowedBefore get() = synchronized(lock) { yesesBefore }

        /** The yeses given in all. */
        val allowed get() = synchronized(lock) { yeses }
    }

    /** What reaches [inner], counted at the door. The gateway asks consent on the same thread just before it sends, so each yes is one count here. */
    private class CountingTransport(private val inner: BucketTransport, private val beforeSend: (BucketRequest) -> Unit = {}) : BucketTransport {
        val sent = AtomicInteger()

        override fun send(request: BucketRequest): HttpResponse {
            sent.incrementAndGet()
            beforeSend(request)
            return inner.send(request)
        }

        override fun cancelAll() = inner.cancelAll()
    }

    // ------------------------------------------------------------------------------------------------------ a part that stands still

    @Test(timeout = 120_000)
    fun aPartThatStopsGoingOutIsCutAndSentAgainAndTheRunEndsWithItsIndexWritten() {
        val big = video(1, 9 * mib + 77)
        val small = (2L..5L).map { phone.add(it, size = 17_000 * it.toInt()) }
        // The path to the bucket dies under the first part: the connection stays open and takes nothing. Nothing presses Stop.
        rig.server.deafTo.set(1)
        val transport = com.markfoundry.sealedbucket.net.JdkTransport(allowCleartext = true, stallMs = 500)
        val started = System.nanoTime()
        val r = engine(rig.target(s3 = client(transport), uploads = 3)).run(listOf(big) + small)
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertEquals("one part stood still", 1, rig.server.deafened.get())
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(5, r.copied)
        assertEquals(0, r.failed)
        assertTrue("the run did not wait for the socket to give up by itself: $tookMs ms", tookMs < 60_000)
        for (s in listOf(big) + small) assertArrayEquals("content of ${s.name}", phone.content(s.mediaId), rig.openOriginal(rig.idOf(s)))
        // The same transport wrote the run's last segment of the index after the cut (cancelAll would have refused it).
        assertEquals((listOf(big) + small).map(rig::idOf).toSet(), rig.indexEntries().map { it.id }.toSet())
        assertEquals(5, ledger.records(rig.targetId).size)
        assertEquals(0, uploadThreads())
    }

    // ------------------------------------------------------------------------------------------------------ what goes up

    @Test
    fun filesOfMixedSizesGoUpAtOnceAndEachComesOutWholeUnderASaltOfItsOwn() {
        val big = listOf(video(1, 9 * mib + 77), video(2, 17 * mib + 5))
        val small = (3L..14L).map { phone.add(it, size = if (it == 3L) 0 else 17_000 * it.toInt()) }
        // The two videos meet half way through their first parts: their parts are filled at the same time (one at a time, neither gets there).
        val halfway = CyclicBarrier(2)
        val meeting = SourceReader { s -> reader.open(s)?.let { if (s.mediaId <= 2) MeetAt(it, 4 * mib, halfway) else it } }
        val r = engine(rig.target(uploads = 3), reader = meeting).run(big + small)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(14, r.copied)
        assertEquals(0, r.failed)
        for (s in big + small) assertArrayEquals("content of ${s.name}", phone.content(s.mediaId), rig.openOriginal(rig.idOf(s)))
        val entries = rig.indexEntries().associateBy { it.id }
        assertEquals((big + small).map(rig::idOf).toSet(), entries.keys)
        for (s in big + small) assertEquals(sha(phone.content(s.mediaId)), entries.getValue(rig.idOf(s)).sha256)
        assertEquals(14, ledger.records(rig.targetId).size)
        assertTrue("no upload is left open", rig.server.uploads.isEmpty() && rig.state().all().isEmpty())
        assertTrue("the journal was emptied into the bucket", rig.journalEntries().isEmpty())
        // Invariant 3: every object, thumbnail and segment has a salt (and so a key) of its own.
        val salts = rig.server.objects.filterKeys { it.startsWith("o/") || it.startsWith("t/") || it.startsWith("x/") }.values.map { it.bytes.copyOfRange(8, 24).toList() }
        assertEquals(14 * 2 + rig.segments().size, salts.size)
        assertEquals(salts.size, salts.toSet().size)
        assertTrue(rig.server.mostAtOnce.get() >= 2)
        assertEquals(0, uploadThreads())
    }

    @Test
    fun theBucketIsNeverAskedMoreThanTheSettingAtOnceAndIsAskedThatMany() {
        for (n in 1..UploadSlots.MAX) {
            CloudRig(tmp.newFolder()).use { rig ->
                rig.writeRepo()
                val sources = (1L..10L).map { phone.add(it, size = 500 + it.toInt()) }
                val thumbs = AtomicInteger()
                val together = CountDownLatch(n)
                val met = AtomicBoolean(true)
                // Each upload's first request is its thumbnail: the first n are held until n are at the bucket together.
                rig.server.onRequest = { s ->
                    if (s.method == "PUT" && s.key.startsWith("t/") && thumbs.incrementAndGet() <= n) {
                        together.countDown()
                        if (!await(together)) met.set(false)
                    }
                }
                val r = BackupEngine(rig.target(uploads = n), MemoryLedger(), reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(sources)
                assertEquals(BackupEnd.Complete, r.end)
                assertEquals(10, r.copied)
                assertTrue("$n uploads at once", met.get())
                assertEquals("never more than $n requests at once, and $n", n, rig.server.mostAtOnce.get())
            }
        }
    }

    @Test
    fun moreThanFourAtOnceIsNeverAskedForWhateverTheSettingSays() {
        val sources = (1L..12L).map { phone.add(it, size = 400) }
        val r = engine(rig.target(uploads = 9)).run(sources)
        assertEquals(12, r.copied)
        assertEquals(UploadSlots.MAX, rig.target(uploads = 9).uploadsAtOnce)
        assertTrue(rig.server.mostAtOnce.get() <= UploadSlots.MAX)
    }

    @Test
    fun longVideosLeaveTheLastSlotToThePhotosBehindThem() {
        val videos = (1L..3L).map { video(it, 1).copy(sizeBytes = UploadSlots.SMALL_BELOW + 1) }
        val photos = (4L..9L).map { phone.add(it, size = 2000 + it.toInt()) }
        val made = SourceReader { s -> if (s.mediaId <= 3) Made(s.sizeBytes, s.mediaId) else reader.open(s) }
        val release = CountDownLatch(1)
        val twoVideosUp = CountDownLatch(2)
        val photosIn = CountDownLatch(photos.size)
        val photoObjects = photos.map { "o/" + rig.idOf(it) }.toSet()
        val photoThumbs = photos.map { "t/" + rig.idOf(it) }.toSet()
        val videosWhilePhotos = CopyOnWriteArrayList<Int>()
        // Every video's first part is held at the bucket until each photo is in: three videos in three slots would hold the photos for as long. The
        // photos go only once two videos are uploading, and each one that is in counts the videos begun by then.
        rig.server.onRequest = { s ->
            if (s.method == "POST" && s.has("uploads")) twoVideosUp.countDown()
            if (s.method == "PUT" && s.has("uploadId")) await(release)
            if (s.method == "PUT" && s.key in photoThumbs) await(twoVideosUp)
            if (s.method == "HEAD" && s.key in photoObjects) {
                videosWhilePhotos += rig.server.requests("POST").count { it.has("uploads") }
                photosIn.countDown()
            }
        }
        val result = AtomicReference<BackupResult>()
        val run = thread { result.set(engine(rig.target(uploads = 3), reader = made).run(videos + photos, BackupControl(stop = { rig.stopped }))) }
        val allIn = await(photosIn)
        rig.stopped = true
        release.countDown()
        run.join(30_000)
        assertTrue("every photo was copied while the videos were held", allIn)
        assertEquals("two videos upload at once, the third waits for a slot that is not the photos'", List(photos.size) { 2 }, videosWhilePhotos)
        val r = result.get()
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals(6, r.copied)
        for (p in photos) assertArrayEquals(phone.content(p.mediaId), rig.openOriginal(rig.idOf(p)))
        assertEquals(0, uploadThreads())
    }

    @Test
    fun aHostThatAllowsOneBigUploadGetsOneVideoAtATimeAndThePhotosStillGoBesideIt() {
        // A run in the background has ten minutes a slice: two long uploads that share the line both miss it where one alone would get through.
        val videos = (1L..3L).map { video(it, 1).copy(sizeBytes = UploadSlots.SMALL_BELOW + 1) }
        val photos = (4L..9L).map { phone.add(it, size = 2000 + it.toInt()) }
        val made = SourceReader { s -> if (s.mediaId <= 3) Made(s.sizeBytes, s.mediaId) else reader.open(s) }
        val release = CountDownLatch(1)
        val oneVideoUp = CountDownLatch(1)
        val photosIn = CountDownLatch(photos.size)
        val photoObjects = photos.map { "o/" + rig.idOf(it) }.toSet()
        val photoThumbs = photos.map { "t/" + rig.idOf(it) }.toSet()
        val videosWhilePhotos = CopyOnWriteArrayList<Int>()
        rig.server.onRequest = { s ->
            if (s.method == "POST" && s.has("uploads")) oneVideoUp.countDown()
            if (s.method == "PUT" && s.has("uploadId")) await(release)
            if (s.method == "PUT" && s.key in photoThumbs) await(oneVideoUp)
            if (s.method == "HEAD" && s.key in photoObjects) {
                videosWhilePhotos += rig.server.requests("POST").count { it.has("uploads") }
                photosIn.countDown()
            }
        }
        val result = AtomicReference<BackupResult>()
        val control = BackupControl(stop = { rig.stopped }, bigUploadsAllowed = { 1 })
        val run = thread { result.set(engine(rig.target(uploads = 4), reader = made).run(videos + photos, control)) }
        val allIn = await(photosIn)
        // No photo waits any more: the lanes are all free, and still no second video starts beside the first.
        Thread.sleep(300)
        val begun = rig.server.requests("POST").count { it.has("uploads") }
        rig.stopped = true
        release.countDown()
        run.join(30_000)
        assertTrue("every photo was copied while the video was held", allIn)
        assertEquals("one video uploads, the others wait for it", List(photos.size) { 1 }, videosWhilePhotos)
        assertEquals("also once the photos are done and three slots are free", 1, begun)
        assertEquals(6, result.get().copied)
        assertEquals(0, uploadThreads())
    }

    @Test
    fun aHostThatAsksForBigFilesAloneGetsEveryPhotoInBeforeTheFirstVideoStarts() {
        val videos = (1L..2L).map { video(it, 1).copy(sizeBytes = UploadSlots.SMALL_BELOW + 1) }
        val photos = (4L..9L).map { phone.add(it, size = 2000 + it.toInt()) }
        val made = SourceReader { s -> if (s.mediaId <= 3) Made(s.sizeBytes, s.mediaId) else reader.open(s) }
        val photoObjects = photos.map { "o/" + rig.idOf(it) }.toSet()
        val photosIn = java.util.concurrent.atomic.AtomicInteger()
        val photosAtVideoStart = CopyOnWriteArrayList<Int>()
        val videosAtOnce = java.util.concurrent.atomic.AtomicInteger()
        val mostVideosAtOnce = java.util.concurrent.atomic.AtomicInteger()
        rig.server.onRequest = { s ->
            if (s.method == "HEAD" && s.key in photoObjects) photosIn.incrementAndGet()
            if (s.method == "POST" && s.has("uploads")) {
                photosAtVideoStart += photosIn.get()
                mostVideosAtOnce.accumulateAndGet(videosAtOnce.incrementAndGet(), ::maxOf)
            }
            if (s.method == "POST" && s.has("uploadId")) videosAtOnce.decrementAndGet()
        }
        // The videos are first in the plan, and the host asks for big files alone (a run in the background, cut after ten minutes).
        val result = engine(rig.target(uploads = 4), reader = made).run(videos + photos, BackupControl(bigUploadsAllowed = { 0 }))
        assertEquals("every photo was in before either video began", listOf(photos.size, photos.size), photosAtVideoStart.toList())
        assertEquals("and the videos went one at a time", 1, mostVideosAtOnce.get())
        assertEquals(8, result.copied)
        assertEquals(0, uploadThreads())
    }

    // --------------------------------------------------------------------------------------------- the order of a commit

    @Test
    fun noEntryAndNoLedgerRowComesBeforeItsObjectIsCompleteAndItsLengthChecked() {
        val sources = listOf(video(1), video(2, 10 * mib)) + (3L..12L).map { phone.add(it, size = 3000 + it.toInt()) }
        val bySourceId = sources.associateBy { rig.idOf(it) }
        val early = CopyOnWriteArrayList<String>()
        // At the object's own write and at the check of its length, the journal holds nothing of the file yet.
        rig.server.onRequest = { s ->
            val id = s.key.removePrefix("o/").takeIf { s.key.startsWith("o/") && it in bySourceId }
            val commitStep = s.method == "HEAD" || s.method == "PUT" && !s.has("uploadId") || s.method == "POST" && s.has("uploadId")
            if (id != null && commitStep && rig.journalEntries().any { it.id == id }) early += "${s.method} $id"
        }
        val checked = object : BackupLedger by ledger {
            override fun record(target: String, record: BackupRecord) {
                val id = record.destPath.removePrefix("o/")
                val stored = rig.server.objects["o/$id"]?.bytes?.size?.toLong()
                if (stored != CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, record.sizeBytes)) early += "ledger row before its object $id"
                if (rig.journalEntries().none { it.id == id }) early += "ledger row before its entry $id"
                ledger.record(target, record)
            }
        }
        val r = engine(rig.target(uploads = 3), checked).run(sources)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(12, r.copied)
        assertEquals(emptyList<String>(), early)
    }

    @Test
    fun theIndexIsWrittenByOneWriterAtATimeEveryFewFilesAndAtTheEnd() {
        val sources = (1L..41L).map { phone.add(it, size = 300 + it.toInt()) }
        val sizes = CopyOnWriteArrayList<Int>()
        val emptiedEarly = AtomicBoolean(false)
        // A segment goes up while the journal still holds every entry in it: the journal is emptied after the upload, never before.
        rig.server.onRequest = { s ->
            if (s.method == "PUT" && s.key.startsWith("x/")) {
                val id = CloudIndex.segmentId(s.key.removePrefix("x/"))!!
                val ids = CloudEntry.parseSegment(CloudSeal.open(rig.master, CloudFormat.KIND_INDEX, id, s.body))!!.entries.map { it.id }
                if (!rig.journalEntries().map { it.id }.containsAll(ids)) emptiedEarly.set(true)
                sizes += ids.size
            }
        }
        val r = engine(rig.target(uploads = 4, flushEvery = 5)).run(sources)
        assertEquals(41, r.copied)
        assertFalse("the journal was emptied before its segment was stored", emptiedEarly.get())
        assertTrue("a segment is asked for at 5 entries and takes those that came meanwhile: $sizes", sizes.all { it in 1..5 + 3 })
        assertTrue("$sizes", sizes.size >= 41 / 8)
        val written = rig.segmentEntries().map { it.id }
        assertEquals("no entry lost and none twice", sources.map(rig::idOf).sorted(), written.sorted())
        assertTrue(rig.journalEntries().isEmpty())
    }

    // ----------------------------------------------------------------------------------------------- the bucket asks for less

    @Test
    fun aThrottleAnswerToOneUploadHoldsBackEveryOther() {
        val sources = (1L..3L).map { phone.add(it, size = 700 + it.toInt()) }
        val byThread = ConcurrentHashMap<Long, Long>()
        val throttled = CountDownLatch(1)
        // The uploads' own waits (the run's thread waits too, for its last segment, but it is not an upload).
        val s3 = client(live()) { ms ->
            if (Thread.currentThread().name == "backup-upload") byThread.merge(Thread.currentThread().id, ms, Long::plus)
            throttled.countDown()
        }
        val thumbs = CountDownLatch(3)
        val firstObject = AtomicBoolean(true)
        val met = AtomicBoolean(true)
        rig.server.onRequest = { s ->
            if (s.method == "PUT" && s.key.startsWith("t/")) {
                thumbs.countDown()
                if (!await(thumbs)) met.set(false)
            }
            // The other two objects are answered once the told upload waits: their next requests (the HEADs) come after the throttle answer.
            if (s.method == "PUT" && s.key.startsWith("o/") && !firstObject.getAndSet(false) && !await(throttled)) met.set(false)
        }
        rig.server.inject(fault = Fault.Status(503, "SlowDown", headers = mapOf("Retry-After" to "10"))) { it.method == "PUT" && it.key.startsWith("o/") }
        val r = engine(rig.target(s3 = s3, uploads = 3)).run(sources)
        assertTrue(met.get())
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(3, r.copied)
        assertEquals("the told upload and both others waited out the ten seconds: $byThread", 3, byThread.values.count { it >= 5_000 })
        for (s in sources) assertArrayEquals(phone.content(s.mediaId), rig.openOriginal(rig.idOf(s)))
    }

    // ------------------------------------------------------------------------------------------------------------- ends

    @Test
    fun aStopEndsEveryUploadInFlightAndLeavesNothingHalfCommitted() {
        // The Stop of the page, the notification's Stop, the system's time limit (onTimeout) and a cancelled worker all reach the run as its stop test.
        val sources = (1L..3L).map { video(it) } + (4L..6L).map { phone.add(it, size = 900) }
        val parts = AtomicInteger()
        val together = CountDownLatch(3)
        val met = AtomicBoolean(true)
        rig.server.onRequest = { s ->
            if (s.method == "PUT" && s.has("uploadId") && parts.incrementAndGet() <= 3) {
                together.countDown()
                if (!await(together)) met.set(false)
                rig.stopped = true
            }
        }
        val r = engine(rig.target(uploads = 3)).run(sources, BackupControl(stop = { rig.stopped }))
        rig.stopped = false
        assertTrue("three videos were uploading together", met.get())
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals(0, r.copied)
        assertEquals(0, r.failed)
        assertEquals(6, r.remaining)
        assertEquals("no part after the stop", 3, rig.server.requests("PUT").count { it.has("uploadId") })
        assertEquals(3, rig.server.requests("POST").count { it.has("uploads") })
        assertTrue("each was aborted", rig.server.uploads.isEmpty() && rig.state().all().isEmpty())
        assertTrue(rig.objectKeys().isEmpty())
        assertTrue(rig.journalEntries().isEmpty() && rig.indexEntries().isEmpty())
        assertTrue(ledger.records(rig.targetId).isEmpty())
        assertEquals("nothing of the run outlives it (one run per destination stays one)", 0, uploadThreads())
    }

    @Test
    fun aLostNetworkEndsEveryUploadInFlightAndTheNextRunTidiesUp() {
        val sources = (1L..3L).map { video(it) } + (4L..8L).map { phone.add(it, size = 900) }
        val down = AtomicBoolean(false)
        val inner = live()
        val wifi = object : BucketTransport {
            override fun send(request: BucketRequest): HttpResponse = if (down.get()) throw NetError.Unreachable(IOException("offline")) else inner.send(request)
        }
        val parts = AtomicInteger()
        val together = CountDownLatch(3)
        // The Wi-Fi goes once the first part of each video is at the bucket.
        rig.server.onRequest = { s ->
            if (s.method == "PUT" && s.has("uploadId") && parts.incrementAndGet() <= 3) {
                together.countDown()
                await(together)
                down.set(true)
            }
        }
        val r = engine(rig.target(s3 = client(wifi), uploads = 3)).run(sources)
        assertEquals(BackupEnd.Cloud(CloudWhy.NO_CONNECTION), r.end)
        assertEquals(0, r.copied)
        assertTrue(rig.objectKeys().isEmpty())
        assertTrue(rig.journalEntries().isEmpty() && rig.indexEntries().isEmpty())
        assertEquals("the uploads that could not be aborted are kept for the next run", 3, rig.state().all().size)
        assertEquals(0, uploadThreads())
        down.set(false)
        rig.server.onRequest = null
        val again = engine(rig.target(uploads = 3)).run(sources)
        assertEquals(BackupEnd.Complete, again.end)
        assertEquals(8, again.copied)
        assertTrue("the next run aborted them first", rig.server.uploads.isEmpty() && rig.state().all().isEmpty())
        for (s in sources) assertArrayEquals(phone.content(s.mediaId), rig.openOriginal(rig.idOf(s)))
    }

    @Test
    fun anEndTheRunDecidesHaltsTheRequestsInFlightAndIsLiftedForTheLastSegment() {
        val photo = phone.add(1, size = 800)
        val clip = video(2)
        val halts = CopyOnWriteArrayList<Boolean>()
        val halted = CountDownLatch(1)
        // The clip's first part gets an error the client tries again; its wait lasts until the run has decided to end.
        val inner = rig.target(s3 = client(live()) { await(halted) }, uploads = 2)
        val watched = object : KeyedTarget by inner {
            override fun halt(on: Boolean) {
                inner.halt(on)
                halts += on
                if (on) halted.countDown()
            }
        }
        rig.server.inject(times = 10, fault = Fault.Status(500, "InternalError")) { it.method == "PUT" && it.has("uploadId") }
        val clipPart = CountDownLatch(1)
        rig.server.onRequest = { s ->
            if (s.method == "PUT" && s.has("uploadId")) clipPart.countDown()
            // The photo is done only once the clip's part has been asked for.
            if (s.method == "HEAD" && s.key == "o/" + rig.idOf(photo)) await(clipPart)
        }
        // An import into the Vault begins once the photo is done.
        val importing = AtomicBoolean(false)
        val r = engine(watched).run(listOf(photo, clip), BackupControl(progress = { p -> if (p.done == 1) importing.set(true) }, hold = { importing.get() }))
        assertEquals(BackupEnd.Held, r.end)
        assertEquals(1, r.copied)
        assertEquals(0, r.failed)
        assertEquals("the halt ended the clip's retry: its part was asked for once", 1, rig.server.requests("PUT").count { it.has("uploadId") })
        assertEquals("halted, then lifted once every upload had ended", listOf(true, false), halts)
        assertTrue("the clip's upload was aborted", rig.server.uploads.isEmpty())
        assertEquals("the photo's entry reached the bucket at the end of the run", listOf(rig.idOf(photo)), rig.indexEntries().map { it.id })
        assertEquals(0, uploadThreads())
    }

    @Test
    fun eachFileAsksForItsPartAndThePartBuffersNeverComeToMoreThanOnePerUpload() {
        val mib8 = BucketBackupTarget.MIN_PART.toLong()
        val target = rig.target(uploads = 3)
        assertEquals(3 * mib8, target.uploadMemoryBudget)
        assertEquals("four at most", 4 * mib8, rig.target(uploads = 9).uploadMemoryBudget)
        fun sized(bytes: Long) = BackupSource("DCIM/Camera/VID.mp4", "VID.mp4", "DCIM/Camera/", bytes, 1L, 1L, 99L, "video/mp4")
        assertEquals(mib8, target.uploadMemory(sized(900)))
        assertEquals("8 MiB parts up to about 75 GB", mib8, target.uploadMemory(sized(70L shl 30)))
        val over = 80L shl 30
        assertEquals(BucketBackupTarget.partSize(CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, over)).toLong(), target.uploadMemory(sized(over)))
        assertTrue(target.uploadMemory(sized(over)) > mib8)
        assertEquals("too big for its parts: refused before it reads a byte", 0L, target.uploadMemory(sized(700L shl 30)))
        // Clips of two and three parts among photos: every upload holds one part, and the buffers given back serve the next ones.
        val sources = (1L..4L).map { video(it, size = 9 * mib + it.toInt()) } + (5L..12L).map { phone.add(it, size = 700 + it.toInt()) } + video(13, size = 20 * mib)
        val r = engine(target).run(sources)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(13, r.copied)
        assertTrue("most part bytes ${CoreKit.mostPartBytes(target)}", CoreKit.mostPartBytes(target) in 1..3 * mib8)
    }

    @Test
    fun aPauseOfThePacerLetsTheLongUploadInFlightFinishAndStartsNoOtherFile() {
        // An unattended run: the phone is unplugged with "Only while charging" (a pause that lets uploads finish) while a video is half way up.
        val clip = video(1, size = 20 * mib)
        val photos = (2L..5L).map { phone.add(it, size = 800) }
        val asked = CountDownLatch(1)
        val parts = AtomicInteger()
        rig.server.onRequest = { s ->
            // The clip's second part reaches the bucket only once the pacer has said to leave the phone alone.
            if (s.method == "PUT" && s.has("uploadId") && parts.incrementAndGet() == 2) await(asked)
        }
        val r = engine(rig.target(uploads = 3)).run(listOf(clip) + photos, BackupControl(between = { asked.countDown(); false }, pausedFor = { PauseKind.LET_UPLOADS_FINISH }))
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals("the clip and the two photos in flight with it", 3, r.copied)
        assertEquals(0, r.failed)
        assertArrayEquals("the clip went up whole", phone.content(1), rig.openOriginal(rig.idOf(clip)))
        assertEquals("all three of its parts", 3, rig.server.requests("PUT").count { it.has("uploadId") })
        assertTrue("nothing was aborted", rig.server.requests("DELETE").none { it.has("uploadId") } && rig.server.uploads.isEmpty())
        assertTrue(ledger.records(rig.targetId).containsKey(clip.key))
        assertEquals("no file started after the pause", 3, rig.objectKeys().size)
        assertEquals(3, rig.indexEntries().size)
        assertEquals(0, uploadThreads())
    }

    @Test
    fun aHotPhoneEndsTheLongUploadInFlightAtOnce() {
        val clip = video(1, size = 20 * mib)
        val photos = (2L..5L).map { phone.add(it, size = 800) }
        val inner = rig.target(uploads = 3)
        val halted = CountDownLatch(1)
        val watched = object : KeyedTarget by inner {
            override fun halt(on: Boolean) {
                inner.halt(on)
                if (on) halted.countDown()
            }
        }
        val parts = AtomicInteger()
        val firstPart = CountDownLatch(1)
        rig.server.onRequest = { s ->
            if (s.method == "PUT" && s.has("uploadId")) {
                // The pacer is asked once the clip is half way up, and its second part is answered only once the run has halted the uploads.
                when (parts.incrementAndGet()) {
                    1 -> firstPart.countDown()
                    2 -> await(halted)
                }
            }
        }
        val r = engine(watched).run(listOf(clip) + photos, BackupControl(between = { await(firstPart); false }, pausedFor = { PauseKind.END_UPLOADS }))
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals(0, r.failed)
        assertTrue("no third part: ${parts.get()}", parts.get() in 1..2)
        assertFalse("the clip was not finished", ("o/" + rig.idOf(clip)) in rig.objectKeys())
        assertTrue("its upload was aborted", rig.server.uploads.isEmpty())
        assertEquals(r.copied, ledger.records(rig.targetId).size)
        assertEquals(0, uploadThreads())
    }

    // The tests BucketBackupEngineTest and CloudResilienceTest pin to one upload, at three: only what does not depend on how uploads met.

    @Test
    fun consentWithdrawnMidRunEndsItAsNotAllowedAndNoRequestIsSentAfterIt() {
        val sources = (1L..8L).map { phone.add(it, size = 800) }
        val consent = WithdrawableConsent()
        val wire = CountingTransport(live())
        val control = BackupControl(progress = { p -> if (p.done == 2) consent.withdraw() })
        // Counts the requests its own consent let through: the list that "Skip files already backed up" reads asks the rig's, so it is off here.
        val r = engine(rig.target(s3 = client(wire, consent = consent), uploads = 3, contents = null)).run(sources, control)
        assertEquals(BackupEnd.Cloud(CloudWhy.NOT_ALLOWED), r.end)
        assertTrue("withdrawn mid-run", consent.allowedBefore > 0)
        assertNoRequestAfterWithdrawal(consent, wire)
        assertTrue("the files in flight may finish, no other: ${r.copied}", r.copied in 2..4)
        assertEquals(r.copied, ledger.records(rig.targetId).size)
    }

    @Test
    fun aRequestCutOnItsWayOutAfterConsentNeverReachesTheBucketAndNoOtherIsSent() {
        val sources = (1L..8L).map { phone.add(it, size = 800) }
        val consent = WithdrawableConsent()
        val halted = CountDownLatch(1)
        val first = AtomicBoolean(true)
        // One thumbnail is let through and waits at the door until the run has halted its uploads: its body is cut at the first slice.
        val wire = CountingTransport(live()) { q -> if (q.method == "PUT" && "/t/" in q.url && first.compareAndSet(true, false)) await(halted) }
        val inner = rig.target(s3 = client(wire, consent = consent), uploads = 3, contents = null)
        val watched = object : KeyedTarget by inner {
            override fun halt(on: Boolean) {
                inner.halt(on)
                if (on) halted.countDown()
            }
        }
        val control = BackupControl(progress = { p -> if (p.done == 2) consent.withdraw() })
        val r = engine(watched).run(sources, control)
        assertEquals(BackupEnd.Cloud(CloudWhy.NOT_ALLOWED), r.end)
        assertTrue("withdrawn mid-run", consent.allowedBefore > 0)
        assertNoRequestAfterWithdrawal(consent, wire)
        assertTrue("the cut request never reached the bucket: it saw ${rig.server.requests.size} of ${wire.sent.get()}", rig.server.requests.size < wire.sent.get())
    }

    /**
     * The count that is exact is the one at the door: a request let through before the withdrawal and halted on its way out is cut before the bucket
     * has read it whole, so the bucket may see fewer than were let through, never more.
     */
    private fun assertNoRequestAfterWithdrawal(consent: WithdrawableConsent, wire: CountingTransport) {
        assertEquals("no request was let through after the withdrawal", consent.allowedBefore, consent.allowed)
        assertEquals("nothing left the app that was not let through before it", consent.allowedBefore, wire.sent.get())
        assertTrue("the bucket saw ${rig.server.requests.size} of the ${wire.sent.get()} that left", rig.server.requests.size <= wire.sent.get())
    }

    @Test
    fun aBucketThatFillsMidRunEndsItAsFull() {
        val sources = (1L..6L).map { phone.add(it, size = 500) }
        rig.server.inject(times = 100, fault = Fault.Status(403, "AccessDenied", "Cannot upload files, storage cap exceeded")) { it.method == "PUT" && it.key.startsWith("t/") && it.key.length > 5 && rig.server.requests("PUT", "t/").size >= 2 }
        val r = engine(rig.target(uploads = 3)).run(sources)
        assertEquals(BackupEnd.Cloud(CloudWhy.FULL), r.end)
        assertEquals(r.copied, ledger.records(rig.targetId).size)
        assertEquals(0, uploadThreads())
    }

    @Test
    fun aWipedFolderNumbersItsNewIndexFromOneWithUploadsAtOnce() {
        val files = (1L..3L).map { phone.add(it, size = 300) }
        engine(rig.target(flushEvery = 1, uploads = 3)).run(files)
        rig.server.objects.clear()
        val d = phone.add(4, size = 300)
        assertEquals(4, engine(rig.target(flushEvery = 1, uploads = 3)).run(files + d).copied)
        val read = rig.index().read()
        assertEquals("the new segments are numbered from 1", 1, (1..read.maxSeq).first { it !in read.gaps })
        assertTrue("no number is missing: ${read.gaps}", read.gaps.isEmpty())
        assertEquals(0, read.duplicateSeqs)
        assertEquals((files + d).map { rig.idOf(it) }.toSet(), read.entries.map { it.id }.toSet())
        // The weekly check on a later day says nothing is wrong with the list.
        rig.nowMs += 8 * 24 * 3_600_000L
        val later = rig.target(uploads = 3)
        engine(later).run(emptyList())
        assertEquals(0, later.damagedCount())
    }

    @Test
    fun aVaultImportThatStartsMidRunEndsItAsSuchAndEveryUploadEnds() {
        val sources = (1L..8L).map { phone.add(it, size = 600 + it.toInt()) }
        val importing = AtomicBoolean(false)
        val control = BackupControl(progress = { p -> if (p.done == 2) importing.set(true) }, hold = { importing.get() })
        val r = engine(rig.target(uploads = 3)).run(sources, control)
        assertEquals(BackupEnd.Held, r.end)
        assertTrue("the files in flight when it began may finish, nothing new starts: ${r.copied}", r.copied in 2..4)
        assertEquals(r.copied, ledger.records(rig.targetId).size)
        assertEquals(r.copied, rig.indexEntries().size)
        assertEquals(0, uploadThreads())
    }

    // ----------------------------------------------------------------------------------------------------------- kills

    /** A ledger that dies with the process ([dead]) at its [dieAt]th write. */
    private class DyingLedger(val inner: MemoryLedger, private val dead: AtomicBoolean, private val dieAt: Int?) : BackupLedger by inner {
        private var writes = 0

        override fun record(target: String, record: BackupRecord) {
            if (dead.get() || dieAt == ++writes) {
                dead.set(true)
                throw SimulatedKill()
            }
            inner.record(target, record)
        }
    }

    @Test
    fun aKillAtAnyPointLeavesNoEntryWithoutItsObjectAndTheNextRunFinishesTheJob() {
        val sources = listOf(video(1), video(2, 12 * mib)) + (3L..12L).map { phone.add(it, size = 1500 * it.toInt()) }
        val total = CloudRig(tmp.newFolder()).use { clean ->
            clean.writeRepo()
            BackupEngine(clean.target(uploads = 3), MemoryLedger(), reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(sources)
            clean.server.requests.size
        }
        for (seed in 1L..10L) {
            CloudRig(tmp.newFolder()).use { rig ->
                rig.writeRepo()
                val rnd = java.util.Random(seed)
                // The process dies at one request (any thread's) or at one ledger write; after it, nothing of it reaches the bucket or the ledger.
                val dead = AtomicBoolean(false)
                val killAt = 1 + rnd.nextInt(total)
                val sent = AtomicInteger()
                val inner = live()
                val dying = object : BucketTransport {
                    override fun send(request: BucketRequest): HttpResponse {
                        if (dead.get() || sent.incrementAndGet() >= killAt) {
                            dead.set(true)
                            throw SimulatedKill()
                        }
                        return inner.send(request)
                    }
                }
                val ledger = DyingLedger(MemoryLedger(), dead, if (rnd.nextInt(3) == 0) 1 + rnd.nextInt(sources.size) else null)
                val gateway = BucketGateway(LoopbackNet.bucketPolicy("127.0.0.1", rig.server.bucket, rig.server.port), dying, { _, _ -> true }, { rig.server.credentials }, rig.server.region)
                val s3 = S3Client(gateway, "", sleep = {})
                val state = rig.state()
                val target = BucketBackupTarget(s3, rig.keys, rig.code.copy(), CloudIndex(s3, rig.keys, rig.journal, state), state, { byteArrayOf(7, 7) }, { false },
                    CloudDestination("127.0.0.1", rig.server.bucket, ""), { rig.nowMs }, uploads = 3)
                try {
                    BackupEngine(target, ledger, reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(sources)
                } catch (_: SimulatedKill) {
                }
                assertEquals("seed $seed: nothing of the dead run goes on", 0, uploadThreads())
                val bySourceId = sources.associateBy { rig.idOf(it) }
                // Every entry it left, in the journal or in a segment, names an object of its file's length that opens to the file.
                for (e in rig.journalEntries() + rig.segmentEntries()) {
                    val s = bySourceId.getValue(e.id)
                    assertArrayEquals("seed $seed, ${s.name}", phone.content(s.mediaId), rig.openOriginal(e.id))
                }
                for (row in ledger.inner.records(rig.targetId).values) {
                    val s = sources.single { it.key == row.key }
                    assertArrayEquals("seed $seed, the row of ${s.name}", phone.content(s.mediaId), rig.openOriginal(rig.idOf(s)))
                }
                // The next run (a new process) finishes the job, and no file gets a second full entry.
                val next = rig.target(uploads = 3)
                val r = BackupEngine(next, ledger.inner, reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(sources)
                assertEquals("seed $seed", BackupEnd.Complete, r.end)
                // As the worker asks after every run: entries a kill left only in the journal (every file sent and recorded, the segment not stored) are stored now.
                assertTrue("seed $seed", next.listed())
                assertEquals(sources.map { it.key }.toSet(), ledger.inner.records(rig.targetId).keys)
                for (s in sources) assertArrayEquals("seed $seed, ${s.name}", phone.content(s.mediaId), rig.openOriginal(rig.idOf(s)))
                val full = rig.segmentEntries().filterNot { it.rebuilt }.map { it.id }
                assertEquals("seed $seed: one full entry per file", sources.map(rig::idOf).sorted(), full.sorted())
                assertTrue("seed $seed", rig.server.uploads.isEmpty())
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------ counts and words

    @Test
    fun aPhoneThatLostItsStateNumbersTheSegmentsOfItsUploadsAtOnceFromTheBucketsOwn() {
        // CloudResilienceTest counts one segment per file at one upload; at three, only what does not depend on how entries met is asserted.
        val sources = (1L..3L).map { phone.add(it, size = 300) }
        engine(rig.target(flushEvery = 1, uploads = 3)).run(sources)
        rig.stateFile.delete()
        rig.journal.delete()
        // The listing of the objects fails, so the check is skipped: the segments are still read before one is written.
        rig.server.inject(times = 1000, fault = Fault.Drop) { it.method == "GET" && it.has("list-type") && "o%2F" in it.query }
        val all = sources + phone.add(9, size = 300)
        val r = engine(rig.target(flushEvery = 1, uploads = 3)).run(all)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        val read = rig.index().read()
        assertEquals(emptyList<Int>(), read.gaps)
        assertEquals(0, read.unreadable)
        assertEquals("no number twice", 0, read.duplicateSeqs)
        assertEquals("numbered from 1, one after another", rig.segments().size, read.maxSeq)
        assertEquals(all.map { rig.idOf(it) }.toSet(), read.entries.map { it.id }.toSet())
    }

    @Test
    fun aProviderWhoseEtagTellsNothingCostsTheFilesInFlightTheirTriesAndNoMore() {
        rig.server.randomEtags = true
        val sources = (1L..9L).map { phone.add(it, size = 300) }
        val r = engine(rig.target(uploads = 3)).run(sources)
        assertEquals(BackupEnd.Cloud(CloudWhy.UNVERIFIABLE_ETAG), r.end)
        assertEquals(0, r.copied)
        // One at a time this was one file's thumbnail and five tries of its object; at three, it is up to three files' worth, never the library's.
        val writes = rig.server.requests("PUT").filter { it.key.startsWith("o/") || it.key.startsWith("t/") }
        assertTrue("only the files in flight: ${writes.map { it.key }.toSet()}", writes.map { it.key }.toSet().size <= 6)
        assertTrue("${writes.size} writes", writes.size <= 3 * 6)
    }

    @Test
    fun aProvidersEtagOfAnotherFormIsLearntOnceWithThreeFirstPartsAtTheBucketTogether() {
        rig.server.wrongEtags = true
        val videos = (1L..3L).map { video(it) }
        val firstParts = CountDownLatch(3)
        val parts = AtomicInteger()
        rig.server.onRequest = { s ->
            if (s.method == "PUT" && s.has("uploadId") && parts.incrementAndGet() <= 3) {
                firstParts.countDown()
                await(firstParts)
            }
        }
        val r = engine(rig.target(uploads = 3)).run(videos)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(3, r.copied)
        assertEquals(0, r.failed)
        for (v in videos) assertArrayEquals(phone.content(v.mediaId), rig.openOriginal(rig.idOf(v)))
    }
}
