@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.sealedbucket.backup.cloud.BucketDoors
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudIndex
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudSeal
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.backup.cloud.FakeDeviceWrap
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.Repository
import com.markfoundry.sealedbucket.backup.cloud.library.CopyCheckWhy
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalKit
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import com.markfoundry.sealedbucket.net.LoopbackNet
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Free up space for the bucket from end to end on the JVM: the real [BucketCopies] session over the package's check, a fake bucket on
 * loopback, the real checker and mover over the fake library. A check verifies only what the bucket proves, the move asks for Trash
 * only, a copy erased while the dialog is up is offered back, and the bucket sees nothing but reads.
 */
class BucketEndToEndTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val keep by lazy { tmp.newFolder("keep") }
    private val wrap = FakeDeviceWrap()
    private val consent = BucketConsent { _, _ -> true }
    private val place by lazy { Destination("127.0.0.1", rig.server.bucket, rig.prefix, rig.server.region) }
    private val doors = BucketDoors { to, access -> BucketGateway(LoopbackNet.bucketPolicy(to.host, to.bucket, rig.server.port), LoopbackNet.transport(), consent, access, to.region) }
    @Volatile private var link = Link.UNMETERED

    private val clock = FakeClock()
    private val lib = FakeLibrary(clock)
    private val requests = FakeRequests(lib)
    private val store by lazy { storeIn(tmp.newFolder("store")) }

    private val repo by lazy {
        val access = rig.server.credentials
        CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save(access.keyId, access.secret, rig.code, rig.master, place.targetId)
        Repository(Host(keep, tmp.newFolder(), wrap, doors, consent)) { place }
    }
    private val dest by lazy {
        val config = BackupConfig().withCloud(place.targetId, "Holiday bucket")
        FreeUpRules.destinationOf(config, bucket = BucketPlace(repo.stamp(), null)).first!!
    }

    @After
    fun stop() = rig.close()

    private fun id(n: Long) = "%064x".format(n)

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Photo [n] on the phone, its original in the bucket as a backup writes it ([bucketBytes]: what was uploaded), and its entry. */
    private fun photo(n: Long, bucketBytes: ByteArray? = null, hash: Boolean = true): Pair<FreeUpCandidate, CloudEntry> {
        val bytes = FakeLibrary.bytesOf(n, 3_000)
        val item = lib.add(n, bytes)
        val uploaded = bucketBytes ?: bytes
        rig.server.objects["o/" + id(n)] = Stored(OriginalKit.seal(rig.master, id(n), uploaded), emptyMap())
        val entry = OriginalKit.entry(id(n), uploaded.size.toLong()).copy(sha256 = if (hash) sha(uploaded) else null)
        return candidate(item, destPath = "o/" + id(n)) to entry
    }

    private fun segment(seq: Int, entries: List<CloudEntry>) = segmentOf(seq, entries.map { it.toJson() })

    /** Segment [seq] with [lines] as they are (the header first), sealed as a backup seals it. */
    private fun segmentOf(seq: Int, lines: List<String>) {
        val name = "%032x".format(seq)
        val plain = (listOf("""{"seg":1,"seq":$seq,"replaces":[]}""") + lines).joinToString("\n").toByteArray()
        rig.server.objects["x/$name"] = Stored(CloudSeal.seal(rig.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, plain), emptyMap())
    }

    private fun session(wanted: Collection<String>): BucketCopyReader =
        when (val o = BucketCopies.open(repo, { link }, dest, wanted)) {
            is BucketCopies.Opened.Ready -> BucketCopyReader(dest, o.session)
            is BucketCopies.Opened.Refused -> throw AssertionError("refused: ${o.refusal}")
        }

    private fun stateOf(n: Long) = store.get(dest.target, n)?.state

    @Test
    fun aCopyWhoseBytesAreNotTheFilesIsFoundByTheReadBackAndNothingOfItGoesToTrash() {
        val (a, ea) = photo(1)
        val (b, eb) = photo(2)
        segment(1, listOf(ea, eb))
        // A bit flipped in photo 2's stored content, its head and its length as they were: only reading it back tells.
        val key = "o/" + id(2)
        val bytes = rig.server.objects.getValue(key).bytes.copyOf()
        val at = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL) + 100
        bytes[at] = (bytes[at].toInt() xor 1).toByte()
        rig.server.objects[key] = Stored(bytes, emptyMap())
        val check = session(listOf(a, b).map { it.record.destPath })
        try {
            assertEquals(CheckEnd.DONE, FreeUpChecker(store, lib, check, FreeUpRunning(), clock::now).check(listOf(a, b), CheckControl()).end)
        } finally {
            check.close()
        }
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
        assertEquals(FreeUpWhy.COPY_DIFFERENT, store.get(dest.target, 2)!!.why)
        // The check read each copy to its last byte.
        val length = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, 3_000)
        assertTrue(rig.server.requests.any { it.key == "o/" + id(1) && it.headers["range"]?.endsWith("-${length - 1}") == true })
        val move = session(store.of(dest.target).map { it.destPath })
        try {
            runBlocking { withTimeout(20_000) { FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }).move(requests, { false }) {} } }
        } finally {
            move.close()
        }
        assertEquals(listOf(listOf(1L)), requests.trashCalls)
        assertTrue(lib.trashed(2) != true)
    }

    /** Photo [n]'s object written again with one byte of its content flipped: the same length, its head and its entry as they were. */
    private fun rewrite(n: Long) {
        val key = "o/" + id(n)
        val bytes = rig.server.objects.getValue(key).bytes.copyOf()
        val at = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL) + 100
        bytes[at] = (bytes[at].toInt() xor 1).toByte()
        rig.server.objects[key] = Stored(bytes, emptyMap())
    }

    /** The check of [items] in its own session, then the move in another, as the service runs them; [between] runs in between. */
    private fun checkThenMove(items: List<FreeUpCandidate>, between: () -> Unit): MoveResult {
        val check = session(items.map { it.record.destPath })
        try {
            assertEquals(CheckEnd.DONE, FreeUpChecker(store, lib, check, FreeUpRunning(), clock::now).check(items, CheckControl()).end)
        } finally {
            check.close()
        }
        between()
        val move = session(store.of(dest.target).map { it.destPath })
        return try {
            runBlocking { withTimeout(20_000) { FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }).move(requests, { false }) {} } }
        } finally {
            move.close()
        }
    }

    @Test
    fun aCopyWrittenAgainWithOtherBytesOfTheSameLengthAfterItsReadBackKeepsThePhoto() {
        val (a, ea) = photo(1)
        val (b, eb) = photo(2)
        segment(1, listOf(ea, eb))
        checkThenMove(listOf(a, b)) {
            // The tag each read-back was answered with is kept in the list, for the move's session.
            assertTrue(store.get(dest.target, 1)!!.copyTag.isNotEmpty() && store.get(dest.target, 2)!!.copyTag.isNotEmpty())
            rewrite(2)
        }
        assertEquals(listOf(listOf(1L)), requests.trashCalls)
        assertTrue(lib.trashed(2) != true)
        assertEquals(FreeUpState.NO_MATCH to FreeUpWhy.COPY_DIFFERENT, store.get(dest.target, 2)!!.let { it.state to it.why })
    }

    @Test
    fun withAProviderThatGivesNoTagTheMoveLooksAtTheLengthAndTheListAlone() {
        rig.server.readsWithoutEtag = true
        val (a, ea) = photo(1)
        segment(1, listOf(ea))
        // A record with no tag (this provider's, or one kept before tags were) still moves: what the read-back proved, and the length now.
        checkThenMove(listOf(a)) {
            assertEquals("", store.get(dest.target, 1)!!.copyTag)
            rewrite(1)
        }
        assertEquals(listOf(listOf(1L)), requests.trashCalls)
    }

    @Test
    fun aCheckVerifiesWhatTheBucketProvesAndTheMoveOffersBackACopyErasedMeanwhile() {
        val (a, ea) = photo(1)
        val (b, eb) = photo(2)
        val (c, ec) = photo(3)
        val (d, ed) = photo(4, bucketBytes = FakeLibrary.bytesOf(4, 3_000).also { it[7] = (it[7] + 1).toByte() }) // other bytes, same size
        val (e, ee) = photo(5, hash = false) // found again after a lost ledger
        segment(1, listOf(ea, eb, ec, ed, ee))
        val all = listOf(a, b, c, d, e)

        // The check: its own session, the whole index read now.
        val check = session(all.map { it.record.destPath })
        try {
            assertEquals(CheckEnd.DONE, FreeUpChecker(store, lib, check, FreeUpRunning(), clock::now).check(all, CheckControl()).end)
        } finally {
            check.close()
        }
        assertEquals(listOf(FreeUpState.VERIFIED, FreeUpState.VERIFIED, FreeUpState.VERIFIED), (1L..3L).map(::stateOf))
        assertEquals(FreeUpWhy.COPY_DIFFERENT, store.get(dest.target, 4)!!.why)
        assertEquals(FreeUpWhy.NO_CHECKSUM, store.get(dest.target, 5)!!.why)
        // Back up again is not a bucket's (the emulator showed it in the kept list): an unchanged file's object has the same name.
        assertEquals(0, FreeUpCounts.summary(store.all(), dest, clock.t).backUpAgain)

        // The move: a session of its own, as the service opens it; another device erases photo 2's copy while the dialog is up.
        val move = session(store.of(dest.target).map { it.destPath })
        requests.onAsk = { rig.server.objects.remove("o/" + id(2)) }
        val r = try {
            runBlocking { withTimeout(20_000) { FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }).move(requests, { false }) {} } }
        } finally {
            move.close()
        }
        assertEquals(MoveEnd.DONE, r.end)
        assertEquals(listOf(listOf(1L, 2L, 3L)), requests.trashCalls)
        assertEquals(1, r.copyGone)
        assertEquals(listOf(r.goneBatch), FreeUpCounts.summary(store.all(), dest, clock.t).goneBatches)
        assertTrue(lib.trashed(4) != true && lib.trashed(5) != true)

        // Put them back for the gone one takes only it out of Trash.
        val back = runBlocking { FreeUpMover(store, lib, NoCopies(dest), FreeUpRunning(), clock::now).putBack(requests, r.goneBatch) }
        assertEquals(1, back.back)
        assertEquals(listOf(listOf(2L)), requests.restoreCalls)
        assertTrue(lib.trashed(1) == true && lib.trashed(3) == true)
        assertFalse(lib.trashed(2) == true)

        // Nothing but reads ever reached the bucket.
        assertTrue(rig.server.requests.map { it.method }.toSet().toString(), rig.server.requests.all { it.method == "GET" || it.method == "HEAD" })
    }

    @Test
    fun aCheckBeforeTheNextBatchSeesADeletionInTheNewSegmentsAndAHeadThatIsGone() {
        val (a, ea) = photo(1)
        val (b, eb) = photo(2)
        segment(1, listOf(ea, eb))
        val check = session(listOf(a, b).map { it.record.destPath })
        try {
            FreeUpChecker(store, lib, check, FreeUpRunning(), clock::now).check(listOf(a, b), CheckControl())
        } finally {
            check.close()
        }
        val move = session(store.of(dest.target).map { it.destPath })
        // After the move's session read the index: photo 1's object goes, photo 2's entry is written again with another hash.
        rig.server.objects.remove("o/" + id(1))
        segment(2, listOf(eb.copy(atMs = eb.atMs + 1, sha256 = "f".repeat(64))))
        try {
            runBlocking { withTimeout(20_000) { FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }).move(requests, { false }) {} } }
        } finally {
            move.close()
        }
        assertTrue("nothing is asked for", requests.trashCalls.isEmpty())
        assertTrue(lib.trashed(1) != true && lib.trashed(2) != true)
    }

    @Test
    fun guard4_aReadOfTheListThatFailsDuringOneBatchLetsNoLaterBatchMoveAgainstTheOldList() {
        val (a, ea) = photo(1)
        val (b, eb) = photo(2)
        segment(1, listOf(ea, eb))
        val check = session(listOf(a, b).map { it.record.destPath })
        try {
            FreeUpChecker(store, lib, check, FreeUpRunning(), clock::now).check(listOf(a, b), CheckControl())
        } finally {
            check.close()
        }
        assertEquals(listOf(FreeUpState.VERIFIED, FreeUpState.VERIFIED), (1L..2L).map(::stateOf))
        val move = session(store.of(dest.target).map { it.destPath })
        // After the move's session read the list: another device deletes both (lines of a newer format), and every read of that
        // segment fails during the first batch; from the second batch on the bucket answers again.
        segmentOf(2, (1L..2L).map { """{"v":2,"k":"del","id":"${id(it)}","at":1,"pa":2}""" })
        val failing = AtomicBoolean(true)
        rig.server.inject(times = 1000, fault = FakeS3Server.Fault.Status(500, "InternalError")) { failing.get() && it.method == "GET" && it.key == "x/" + "%032x".format(2) }
        var batches = 0
        try {
            runBlocking {
                withTimeout(60_000) {
                    FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, batchSize = 1, current = {
                        if (++batches >= 2) failing.set(false)
                        dest to null
                    }).move(requests, { false }) {}
                }
            }
        } finally {
            move.close()
        }
        assertEquals("both batches ran", 2, batches)
        assertTrue("nothing is asked for", requests.trashCalls.isEmpty())
        assertTrue(lib.trashed(1) != true && lib.trashed(2) != true)
    }

    @Test
    fun lookAgainPassesTheBucketsRefusalOnAsItIsAndLooksOverARealSession() {
        val (a, ea) = photo(1)
        segment(1, listOf(ea))
        val check = session(listOf(a.record.destPath))
        try {
            FreeUpChecker(store, lib, check, FreeUpRunning(), clock::now).check(listOf(a), CheckControl())
        } finally {
            check.close()
        }
        // Moved while the Wi-Fi went during Android's dialog: no look after it yet.
        val move = session(store.of(dest.target).map { it.destPath })
        requests.onAsk = { link = Link.METERED }
        try {
            runBlocking { withTimeout(20_000) { FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }).move(requests, { false }) {} } }
        } finally {
            move.close()
        }
        link = Link.UNMETERED
        assertEquals(listOf(1L), AfterMoveLook.pending(store.all()).map { it.mediaId })
        val paths = setOf(a.record.destPath)
        val open = { d: FreeUpDestination, p: Set<String> -> BucketCopies.open(repo, { link }, d, p) }
        assertEquals(LookAgain(refusal = FreeUpRefusal.BUCKET_OFFLINE), AfterMoveLook.lookOnce(store, dest, paths, unmetered = false, FreeUpRunning(), open))
        val held = FreeUpRunning().also { assertTrue(it.tryEnter()) }
        assertEquals(LookAgain(busy = true), AfterMoveLook.lookOnce(store, dest, paths, unmetered = true, held, open))
        // A line of a newer format in the list (another device's deletion): the session refuses, and that refusal is what is said.
        segmentOf(2, listOf("""{"v":2,"k":"del","id":"${id(9)}","at":1,"pa":2}"""))
        val running = FreeUpRunning()
        assertEquals(LookAgain(refusal = FreeUpRefusal.BUCKET_LIST_DAMAGED), AfterMoveLook.lookOnce(store, dest, paths, unmetered = true, running, open))
        assertTrue("let go after a refusal", running.tryEnter())
        running.exit()
        assertFalse(store.get(dest.target, 1)!!.lookedAfter)
        // The list whole again: the look is made, and its copy is there.
        rig.server.objects.remove("x/" + "%032x".format(2))
        assertEquals(LookAgain(AfterLookCount(there = 1)), AfterMoveLook.lookOnce(store, dest, paths, unmetered = true, running, open))
        assertTrue(store.get(dest.target, 1)!!.lookedAfter)
        assertTrue(rig.server.requests.all { it.method == "GET" || it.method == "HEAD" })
    }

    @Test
    fun guard1_aSessionOfAnotherRepositoryIsNotCheckedAndRefusalsMapToTheirWords() {
        segment(1, emptyList())
        val other = dest.copy(stamp = FreeUpRules.BUCKET_STAMP + "cd".repeat(32))
        assertEquals(FreeUpRefusal.CLOUD_DESTINATION, (BucketCopies.open(repo, { link }, other, emptyList()) as BucketCopies.Opened.Refused).refusal)
        assertEquals(FreeUpRefusal.CLOUD_DESTINATION, (BucketCopies.open(repo, { link }, dest.copy(target = "cloud:elsewhere/b/"), emptyList()) as BucketCopies.Opened.Refused).refusal)
        assertFalse(BucketCopies.isBucketOf(dest, dest.target, ""))
        assertFalse(BucketCopies.isBucketOf(FakeCopies.DEST, FakeCopies.DEST.target, FakeCopies.DEST.stamp.removePrefix(FreeUpRules.BUCKET_STAMP)))
        link = Link.METERED
        assertEquals(FreeUpRefusal.BUCKET_OFFLINE, (BucketCopies.open(repo, { link }, dest, emptyList()) as BucketCopies.Opened.Refused).refusal)
        val words = mapOf(
            CloudWhy.NOT_ALLOWED to FreeUpRefusal.BUCKET_NO_CONSENT,
            CloudWhy.WRONG_KEY to FreeUpRefusal.BUCKET_WRONG_KEY,
            CloudWhy.NEWER_FORMAT to FreeUpRefusal.BUCKET_NEWER_FORMAT,
            CloudWhy.WRONG_CODE to FreeUpRefusal.BUCKET_OTHER_BACKUP,
        )
        for ((why, refusal) in words) assertEquals(refusal, BucketCopies.refusalOf(CopyCheckWhy.REFUSED, why))
        assertEquals(FreeUpRefusal.BUCKET_LIST_DAMAGED, BucketCopies.refusalOf(CopyCheckWhy.LIST_DAMAGED, null))
        assertEquals(FreeUpRefusal.BUCKET_REPOSITORY_DAMAGED, BucketCopies.refusalOf(CopyCheckWhy.REPOSITORY_DAMAGED, null))
    }

    @Test
    fun guard4_aDamagedListPausesTheCheckBeforeAnyPhotoIsLookedAt() {
        val (a, ea) = photo(1)
        segment(1, listOf(ea))
        segment(3, listOf(ea)) // a gap: segment 2 is not there
        val opened = BucketCopies.open(repo, { link }, dest, listOf(a.record.destPath))
        assertEquals(FreeUpRefusal.BUCKET_LIST_DAMAGED, (opened as BucketCopies.Opened.Refused).refusal)
    }
}
