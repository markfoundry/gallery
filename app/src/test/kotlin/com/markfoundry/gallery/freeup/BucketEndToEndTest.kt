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
import com.markfoundry.sealedbucket.backup.cloud.library.CopyReadBack
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalKit
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.EngineLoopback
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
    private val place by lazy { Destination("s3.freeup.example", rig.server.bucket, rig.prefix, rig.server.region) }
    private val doors = BucketDoors { to, access -> BucketGateway(LoopbackNet.bucketPolicy(to.host, to.bucket, rig.server.port), LoopbackNet.transport(), consent, access, to.region) }
    @Volatile private var link = Link.UNMETERED

    private val clock = FakeClock()
    private val lib = FakeLibrary(clock)
    private val requests = FakeRequests(lib)
    private val store by lazy { storeIn(tmp.newFolder("store")) }

    /** The object ids being deleted from the cloud, as the reader is told (none in these tests: the list in the cloud is what they are about). */
    private val leaving: Set<String>? = emptySet()

    private val repo by lazy {
        val access = rig.server.credentials
        CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save(access.keyId, access.secret, rig.code, rig.master, place.targetId)
        Repository(Host(keep, tmp.newFolder(), wrap, doors, consent, transports = { EngineLoopback(rig.server.port) })) { place }
    }
    private val dest by lazy {
        val config = BackupConfig().withCloud(place.targetId, "Holiday bucket")
        FreeUpRules.destinationOf(config, bucket = BucketPlace(repo.stamp(), null)).first!!
    }

    @After
    fun stop() = rig.close()

    private fun id(n: Long) = "%064x".format(n)

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /**
     * Photo [n] on the phone ([size] bytes), its original in the bucket as a backup writes it ([bucketBytes]: what was uploaded), and its
     * entry, with the uploaded bytes' hash ([entrySha]: another one, as a backup that hashed one thing and sent another would record).
     */
    private fun photo(n: Long, bucketBytes: ByteArray? = null, hash: Boolean = true, size: Int = 3_000, entrySha: String? = null): Pair<FreeUpCandidate, CloudEntry> {
        val bytes = FakeLibrary.bytesOf(n, size)
        val item = lib.add(n, bytes)
        val uploaded = bucketBytes ?: bytes
        rig.server.objects["o/" + id(n)] = Stored(OriginalKit.seal(rig.master, id(n), uploaded), emptyMap())
        val entry = OriginalKit.entry(id(n), uploaded.size.toLong()).copy(sha256 = entrySha ?: if (hash) sha(uploaded) else null)
        return candidate(item, destPath = "o/" + id(n)) to entry
    }

    private fun segment(seq: Int, entries: List<CloudEntry>) = segmentOf(seq, entries.map { it.toJson() })

    /** Segment [seq] with [lines] as they are (the header first), sealed as a backup seals it. */
    private fun segmentOf(seq: Int, lines: List<String>) {
        val name = "%032x".format(seq)
        val plain = (listOf("""{"seg":1,"seq":$seq,"replaces":[]}""") + lines).joinToString("\n").toByteArray()
        rig.server.objects["x/$name"] = Stored(CloudSeal.seal(rig.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, plain), emptyMap())
    }

    private fun session(wanted: Collection<String>, inFull: Boolean = false, wholeUpTo: Long = CopyReadBack.WHOLE_UP_TO): BucketCopyReader =
        when (val o = BucketCopies.open(repo, { link }, dest, wanted, inFull, wholeUpTo)) {
            is BucketCopies.Opened.Ready -> BucketCopyReader(dest, o.session) { leaving }
            is BucketCopies.Opened.Refused -> throw AssertionError("refused: ${o.refusal}")
        }

    private fun stateOf(n: Long) = store.get(dest.target, n)?.state

    // ------------------------------------------------------------------------------------------------ the Quick check

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

    /** [c] with the record its upload left on the ledger row: the hash of the bytes sealed, and the bucket's tag of the object as it is now. */
    private fun uploaded(c: FreeUpCandidate): FreeUpCandidate =
        c.copy(record = c.record.copy(sha256 = sha(lib.bytes(c.item.id)), copyTag = md5(rig.server.objects.getValue(c.record.destPath).bytes)))

    private fun quickCheck(reader: BucketCopyReader, pick: (Int) -> Int = { 0 }, dropped: () -> Unit = {}) =
        FreeUpChecker(store, lib, reader, FreeUpRunning(), clock::now, inFull = false, quick = QuickCheck(reader, pick = pick, dropped = { dropped() }))

    private fun gets(n: Long) = rig.server.requests("GET", "o/" + id(n)).size

    private fun heads(n: Long) = rig.server.requests("HEAD", "o/" + id(n)).size

    @Test
    fun theQuickCheckTakesACopyOnTheCloudsWordWithNoBodyReadAndReadsOneBackThenTheMoveLooksAgainTheSameWay() {
        val made = (1L..3L).map { photo(it) }
        segment(1, made.map { it.second })
        val all = made.map { uploaded(it.first) }
        val check = session(all.map { it.record.destPath })
        try {
            val r = quickCheck(check).check(all, CheckControl())
            assertEquals(CheckEnd.DONE, r.end)
            assertEquals(3, r.verified)
            assertEquals(2, r.quick)
        } finally {
            check.close()
        }
        // Photo 1 was read back whole; of 2 and 3 the bucket was asked with a HEAD only, never for a byte of them.
        assertEquals(ReadLevel.WHOLE, store.get(dest.target, 1)!!.readLevel)
        assertTrue(gets(1) > 0)
        for (n in 2L..3L) {
            assertEquals(ReadLevel.QUICK, store.get(dest.target, n)!!.readLevel)
            assertEquals(all[n.toInt() - 1].record.copyTag, store.get(dest.target, n)!!.copyTag)
            assertEquals(0, gets(n))
            assertEquals(1, heads(n))
        }
        val plan = FreeUpRules.movePlan(FreeUpOptions(method = CheckMethod.QUICK), all)
        val move = session(store.of(dest.target).map { it.destPath })
        try {
            val r = runBlocking {
                withTimeout(20_000) {
                    FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }, inFull = false, proofs = plan.proofs)
                        .move(requests, { false }) {}
                }
            }
            assertEquals(3, r.moved)
        } finally {
            move.close()
        }
        assertEquals(listOf(listOf(1L, 2L, 3L)), requests.trashCalls)
        // The move asked again by HEAD (before the request, right before the dialog, after it): still no body of 2 or 3.
        for (n in 2L..3L) {
            assertEquals(0, gets(n))
            assertEquals(4, heads(n))
        }
        assertTrue(rig.server.requests.none { it.method in setOf("PUT", "POST", "DELETE") })
    }

    @Test
    fun aCopyWrittenAgainGoneOrOnTheLostListIsNeverPassedByTheQuickCheck() {
        val made = (1L..4L).map { photo(it) }
        segment(1, made.map { it.second })
        val all = made.map { uploaded(it.first) }
        // 1: the object written again with other bytes of the same length (another tag). 2: erased. 3: on the lost list. 4: as uploaded.
        rig.server.objects["o/" + id(1)] = Stored(OriginalKit.seal(rig.master, id(1), FakeLibrary.bytesOf(91, 3_000)), emptyMap())
        rig.server.objects.remove("o/" + id(2))
        com.markfoundry.sealedbucket.backup.cloud.CloudState(File(keep, "cloud-state.json"), rig.keys.stamp(place.targetId)).setReconciled(1, 2, listOf(id(3)), 0)
        var dropped = 0
        val check = session(all.map { it.record.destPath })
        try {
            val r = quickCheck(check) { dropped++ }.check(all, CheckControl())
            assertEquals(CheckEnd.DONE, r.end)
            assertEquals(0, r.quick)
        } finally {
            check.close()
        }
        assertEquals(FreeUpWhy.COPY_DIFFERENT, store.get(dest.target, 1)!!.why)
        assertEquals(FreeUpWhy.COPY_MISSING, store.get(dest.target, 2)!!.why)
        assertEquals(FreeUpWhy.COPY_MISSING, store.get(dest.target, 3)!!.why)
        // The one that passed was alone, so it was the one read back.
        assertEquals(ReadLevel.WHOLE, store.get(dest.target, 4)!!.readLevel)
        assertTrue(store.all().none { it.readLevel == ReadLevel.QUICK })
        assertEquals(0, dropped)
    }

    @Test
    fun anObjectInAnArchiveClassOrWithAWeakTagIsNeverPassedByTheQuickCheck() {
        val made = (1L..6L).map { photo(it) }
        segment(1, made.map { it.second })
        val all = made.map { uploaded(it.first) }
        fun bytesOf(n: Long) = rig.server.objects.getValue("o/" + id(n)).bytes
        // 1: moved to an archive by a lifecycle rule (its length and tag as they were). 2: an archive tier of another kind. 3: being
        // restored from one. 4: answered with a weak tag. 5: said to be in the standard class. 6: no class said (the standard one).
        rig.server.objects["o/" + id(1)] = Stored(bytesOf(1), mapOf("x-amz-storage-class" to "GLACIER"))
        rig.server.objects["o/" + id(2)] = Stored(bytesOf(2), mapOf("x-amz-archive-status" to "DEEP_ARCHIVE_ACCESS"))
        rig.server.objects["o/" + id(3)] = Stored(bytesOf(3), mapOf("x-amz-storage-class" to "DEEP_ARCHIVE", "x-amz-restore" to "ongoing-request=\"true\""))
        rig.server.objects["o/" + id(4)] = Stored(bytesOf(4), emptyMap(), "W/\"" + md5(bytesOf(4)) + "\"")
        rig.server.objects["o/" + id(5)] = Stored(bytesOf(5), mapOf("x-amz-storage-class" to "STANDARD"))
        val check = session(all.map { it.record.destPath })
        try {
            val r = quickCheck(check, pick = { 0 }).check(all, CheckControl())
            assertEquals(CheckEnd.DONE, r.end)
            assertEquals(1, r.quick)
        } finally {
            check.close()
        }
        // Only 5 and 6 passed (5 was the one read back). The other four were read back in full: here the fake cloud still answers reads.
        assertEquals(ReadLevel.QUICK, store.get(dest.target, 6)!!.readLevel)
        assertEquals(0, gets(6))
        for (n in 1L..5L) {
            assertEquals("photo $n", ReadLevel.WHOLE, store.get(dest.target, n)!!.readLevel)
            assertTrue(gets(n) > 0)
        }
    }

    @Test
    fun withACloudThatGivesNoTagOnReadsTheQuickCheckReadsEveryCopyBack() {
        val made = (1L..3L).map { photo(it) }
        segment(1, made.map { it.second })
        val all = made.map { uploaded(it.first) }
        rig.server.readsWithoutEtag = true
        val check = session(all.map { it.record.destPath })
        try {
            val r = quickCheck(check).check(all, CheckControl())
            assertEquals(3, r.verified)
            assertEquals(0, r.quick)
        } finally {
            check.close()
        }
        for (n in 1L..3L) {
            assertEquals(ReadLevel.WHOLE, store.get(dest.target, n)!!.readLevel)
            assertTrue(gets(n) > 0)
        }
    }

    @Test
    fun aCopyDamagedBehindAnUnchangedTagStopsTheQuickCheckWhenItIsTheOneReadBack() {
        val made = (1L..4L).map { photo(it) }
        segment(1, made.map { it.second })
        val all = made.map { uploaded(it.first) }
        // Photo 3's stored bytes changed while the bucket still answers the tag and the length of the upload: only a read-back tells.
        val key = "o/" + id(3)
        val was = rig.server.objects.getValue(key).bytes
        val bytes = was.copyOf()
        val at = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL) + 100
        bytes[at] = (bytes[at].toInt() xor 1).toByte()
        rig.server.objects[key] = Stored(bytes, emptyMap(), "\"" + md5(was) + "\"")
        var dropped = 0
        val check = session(all.map { it.record.destPath })
        try {
            val r = quickCheck(check, pick = { 2 }) { dropped++ }.check(all, CheckControl())
            assertEquals(CheckEnd.DONE, r.end)
            assertTrue(r.quickDropped)
            assertEquals(0, r.quick)
        } finally {
            check.close()
        }
        assertEquals(1, dropped)
        assertEquals(FreeUpWhy.COPY_DIFFERENT, store.get(dest.target, 3)!!.why)
        for (n in listOf(1L, 2L, 4L)) {
            assertEquals(ReadLevel.WHOLE, store.get(dest.target, n)!!.readLevel)
            assertTrue(gets(n) > 0)
        }
    }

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
            assertEquals(CheckEnd.DONE, FreeUpChecker(store, lib, check, FreeUpRunning(), clock::now, inFull = false).check(listOf(a, b), CheckControl()).end)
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
            runBlocking { withTimeout(20_000) { FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }, inFull = false).move(requests, { false }) {} } }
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
            assertEquals(CheckEnd.DONE, FreeUpChecker(store, lib, check, FreeUpRunning(), clock::now, inFull = false).check(items, CheckControl()).end)
        } finally {
            check.close()
        }
        between()
        val move = session(store.of(dest.target).map { it.destPath })
        return try {
            runBlocking { withTimeout(20_000) { FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }, inFull = false).move(requests, { false }) {} } }
        } finally {
            move.close()
        }
    }

    private val mib = 1 shl 20

    /** The check of [items] with Check videos in full as [inFull], anything over 1 MiB spot-checked when it is off. */
    private fun checkWith(items: List<FreeUpCandidate>, inFull: Boolean): CheckResult {
        val s = session(items.map { it.record.destPath }, inFull, wholeUpTo = mib.toLong())
        return try {
            FreeUpChecker(store, lib, s, FreeUpRunning(), clock::now, inFull = inFull).check(items, CheckControl())
        } finally {
            s.close()
        }
    }

    private fun moveWith(inFull: Boolean): MoveResult {
        val s = session(store.of(dest.target).map { it.destPath })
        return try {
            runBlocking { withTimeout(20_000) { FreeUpMover(store, lib, s, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }, inFull = inFull).move(requests, { false }) {} } }
        } finally {
            s.close()
        }
    }

    /** The bytes of photo [n]'s object asked for so far, over every ranged read. */
    private fun bytesAsked(n: Long) = rig.server.requests.filter { it.method == "GET" && it.key == "o/" + id(n) }.mapNotNull { it.headers["range"] }
        .sumOf { r -> r.removePrefix("bytes=").split('-').let { it[1].toLong() - it[0].toLong() + 1 } }

    @Test
    fun turningOnCheckVideosInFullReadsASpotCheckedCopyAgainWholeBeforeItCanMove() {
        val (a, ea) = photo(1, size = 3 * mib)
        segment(1, listOf(ea))
        val length = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, 3L * mib)
        // Off: its head, first and last chunk, and the record says it was spot-checked.
        assertEquals(CheckEnd.DONE, checkWith(listOf(a), inFull = false).end)
        val spot = store.get(dest.target, 1)!!
        assertEquals(FreeUpState.VERIFIED to ReadLevel.SPOT, spot.state to spot.readLevel)
        val spotBytes = bytesAsked(1)
        assertEquals(CopyReadBack(mib.toLong()).bytesFor(3L * mib), spotBytes)
        assertTrue(spotBytes < length)
        // On: not a check any more, for the offer, the Move button and the move alike.
        assertTrue(FreeUpRules.isValid(spot, dest, clock.t, inFull = false) && !FreeUpRules.isValid(spot, dest, clock.t, inFull = true))
        assertEquals(1 to 1, FreeUpCounts.summary(store.all(), dest, clock.t, inFull = false).let { it.verified to it.verifiedSpot })
        assertEquals(0, FreeUpCounts.summary(store.all(), dest, clock.t, inFull = true).verified)
        assertEquals(MoveEnd.NOTHING_TO_MOVE, moveWith(inFull = true).end)
        assertTrue(requests.trashCalls.isEmpty())
        // Check again with it on: read whole this time, to its last byte, and only then it moves.
        assertEquals(CheckEnd.DONE, checkWith(listOf(a), inFull = true).end)
        assertEquals(FreeUpState.VERIFIED to ReadLevel.WHOLE, store.get(dest.target, 1)!!.let { it.state to it.readLevel })
        assertEquals(length, bytesAsked(1) - spotBytes)
        assertEquals(1 to 0, FreeUpCounts.summary(store.all(), dest, clock.t, inFull = true).let { it.verified to it.verifiedSpot })
        moveWith(inFull = true)
        assertEquals(listOf(listOf(1L)), requests.trashCalls)
    }

    @Test
    fun aSpotCheckedCopyWhoseFirstPartIsNotThePhonesKeepsThePhotoThoughTheChecksumMatches() {
        val phone = FakeLibrary.bytesOf(1, 3 * mib)
        val uploaded = phone.copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() }
        // The backup recorded the phone file's checksum but sent other bytes in the first part, sealed right: only that part's bytes tell.
        val (a, ea) = photo(1, bucketBytes = uploaded, size = 3 * mib, entrySha = sha(phone))
        val (b, eb) = photo(2, size = 3 * mib)
        segment(1, listOf(ea, eb))
        assertEquals(CheckEnd.DONE, checkWith(listOf(a, b), inFull = false).end)
        assertEquals(FreeUpState.NO_MATCH to FreeUpWhy.COPY_DIFFERENT, store.get(dest.target, 1)!!.let { it.state to it.why })
        assertEquals(FreeUpState.VERIFIED to ReadLevel.SPOT, store.get(dest.target, 2)!!.let { it.state to it.readLevel })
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
            assertEquals(CheckEnd.DONE, FreeUpChecker(store, lib, check, FreeUpRunning(), clock::now, inFull = false).check(all, CheckControl()).end)
        } finally {
            check.close()
        }
        assertEquals(listOf(FreeUpState.VERIFIED, FreeUpState.VERIFIED, FreeUpState.VERIFIED), (1L..3L).map(::stateOf))
        assertEquals(FreeUpWhy.COPY_DIFFERENT, store.get(dest.target, 4)!!.why)
        assertEquals(FreeUpWhy.NO_CHECKSUM, store.get(dest.target, 5)!!.why)
        // Back up again is not a bucket's (the emulator showed it in the kept list): an unchanged file's object has the same name.
        assertEquals(0, FreeUpCounts.summary(store.all(), dest, clock.t, inFull = false).backUpAgain)

        // The move: a session of its own, as the service opens it; another device erases photo 2's copy while the dialog is up.
        val move = session(store.of(dest.target).map { it.destPath })
        requests.onAsk = { rig.server.objects.remove("o/" + id(2)) }
        val r = try {
            runBlocking { withTimeout(20_000) { FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }, inFull = false).move(requests, { false }) {} } }
        } finally {
            move.close()
        }
        assertEquals(MoveEnd.DONE, r.end)
        assertEquals(listOf(listOf(1L, 2L, 3L)), requests.trashCalls)
        assertEquals(1, r.copyGone)
        assertEquals(listOf(r.goneBatch), FreeUpCounts.summary(store.all(), dest, clock.t, inFull = false).goneBatches)
        assertTrue(lib.trashed(4) != true && lib.trashed(5) != true)

        // Put them back for the gone one takes only it out of Trash.
        val back = runBlocking { FreeUpMover(store, lib, NoCopies(dest), FreeUpRunning(), clock::now, inFull = false).putBack(requests, r.goneBatch) }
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
            FreeUpChecker(store, lib, check, FreeUpRunning(), clock::now, inFull = false).check(listOf(a, b), CheckControl())
        } finally {
            check.close()
        }
        val move = session(store.of(dest.target).map { it.destPath })
        // After the move's session read the index: photo 1's object goes, photo 2's entry is written again with another hash.
        rig.server.objects.remove("o/" + id(1))
        segment(2, listOf(eb.copy(atMs = eb.atMs + 1, sha256 = "f".repeat(64))))
        try {
            runBlocking { withTimeout(20_000) { FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }, inFull = false).move(requests, { false }) {} } }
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
            FreeUpChecker(store, lib, check, FreeUpRunning(), clock::now, inFull = false).check(listOf(a, b), CheckControl())
        } finally {
            check.close()
        }
        assertEquals(listOf(FreeUpState.VERIFIED, FreeUpState.VERIFIED), (1L..2L).map(::stateOf))
        val move = session(store.of(dest.target).map { it.destPath })
        // After the move's session read the list: another device deletes both (lines of a newer format), and every read of that
        // segment fails during the first batch; from the second batch on the bucket answers again.
        segmentOf(2, (1L..2L).map { """{"v":3,"k":"del","id":"${id(it)}","at":1,"pa":2}""" })
        val failing = AtomicBoolean(true)
        rig.server.inject(times = 1000, fault = FakeS3Server.Fault.Status(500, "InternalError")) { failing.get() && it.method == "GET" && it.key == "x/" + "%032x".format(2) }
        var batches = 0
        try {
            runBlocking {
                withTimeout(60_000) {
                    FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, batchSize = 1, current = {
                        if (++batches >= 2) failing.set(false)
                        dest to null
                    }, inFull = false).move(requests, { false }) {}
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
            FreeUpChecker(store, lib, check, FreeUpRunning(), clock::now, inFull = false).check(listOf(a), CheckControl())
        } finally {
            check.close()
        }
        // Moved while the Wi-Fi went during Android's dialog: no look after it yet.
        val move = session(store.of(dest.target).map { it.destPath })
        requests.onAsk = { link = Link.METERED }
        try {
            runBlocking { withTimeout(20_000) { FreeUpMover(store, lib, move, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, current = { dest to null }, inFull = false).move(requests, { false }) {} } }
        } finally {
            move.close()
        }
        link = Link.UNMETERED
        assertEquals(listOf(1L), AfterMoveLook.pending(store.all()).map { it.mediaId })
        val paths = setOf(a.record.destPath)
        val open = { d: FreeUpDestination, p: Set<String> -> BucketCopies.open(repo, { link }, d, p, inFull = false) }
        assertEquals(LookAgain(refusal = FreeUpRefusal.BUCKET_OFFLINE), AfterMoveLook.lookOnce(store, dest, paths, unmetered = false, FreeUpRunning(), { leaving }, open))
        val held = FreeUpRunning().also { assertTrue(it.tryEnter()) }
        assertEquals(LookAgain(busy = true), AfterMoveLook.lookOnce(store, dest, paths, unmetered = true, held, { leaving }, open))
        // A line of a newer format in the list (another device's deletion): the session refuses, and that refusal is what is said.
        segmentOf(2, listOf("""{"v":3,"k":"del","id":"${id(9)}","at":1,"pa":2}"""))
        val running = FreeUpRunning()
        assertEquals(LookAgain(refusal = FreeUpRefusal.BUCKET_LIST_DAMAGED), AfterMoveLook.lookOnce(store, dest, paths, unmetered = true, running, { leaving }, open))
        assertTrue("let go after a refusal", running.tryEnter())
        running.exit()
        assertFalse(store.get(dest.target, 1)!!.lookedAfter)
        // The list whole again: the look is made, and its copy is there.
        rig.server.objects.remove("x/" + "%032x".format(2))
        assertEquals(LookAgain(AfterLookCount(there = 1)), AfterMoveLook.lookOnce(store, dest, paths, unmetered = true, running, { leaving }, open))
        assertTrue(store.get(dest.target, 1)!!.lookedAfter)
        assertTrue(rig.server.requests.all { it.method == "GET" || it.method == "HEAD" })
    }

    @Test
    fun guard1_aSessionOfAnotherRepositoryIsNotCheckedAndRefusalsMapToTheirWords() {
        segment(1, emptyList())
        val other = dest.copy(stamp = FreeUpRules.BUCKET_STAMP + "cd".repeat(32))
        assertEquals(FreeUpRefusal.CLOUD_DESTINATION, (BucketCopies.open(repo, { link }, other, emptyList(), inFull = false) as BucketCopies.Opened.Refused).refusal)
        assertEquals(FreeUpRefusal.CLOUD_DESTINATION, (BucketCopies.open(repo, { link }, dest.copy(target = "cloud:elsewhere/b/"), emptyList(), inFull = false) as BucketCopies.Opened.Refused).refusal)
        assertFalse(BucketCopies.isBucketOf(dest, dest.target, ""))
        assertFalse(BucketCopies.isBucketOf(FakeCopies.DEST, FakeCopies.DEST.target, FakeCopies.DEST.stamp.removePrefix(FreeUpRules.BUCKET_STAMP)))
        link = Link.METERED
        assertEquals(FreeUpRefusal.BUCKET_OFFLINE, (BucketCopies.open(repo, { link }, dest, emptyList(), inFull = false) as BucketCopies.Opened.Refused).refusal)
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
        val opened = BucketCopies.open(repo, { link }, dest, listOf(a.record.destPath), inFull = false)
        assertEquals(FreeUpRefusal.BUCKET_LIST_DAMAGED, (opened as BucketCopies.Opened.Refused).refusal)
    }
}
