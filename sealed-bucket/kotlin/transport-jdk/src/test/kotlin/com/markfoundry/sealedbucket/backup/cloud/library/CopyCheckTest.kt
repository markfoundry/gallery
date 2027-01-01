package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.BucketDoors
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudIndex
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudSeal
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.CloudState
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.backup.cloud.FakeDeviceWrap
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.Repository
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import com.markfoundry.sealedbucket.net.LoopbackNet
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Free up space for the bucket, the package's half (docs/CLOUD_DELETE.md sections 11 and 12.1): a whole copy is proved only by a live entry with the
 * file's hash and size in an index read whole now, and the object's head read now. Every guard has a case that keeps the photo when it fails.
 */
class CopyCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val keep by lazy { tmp.newFolder("keep") }
    private val wrap = FakeDeviceWrap()
    private val consent = BucketConsent { _, _ -> true }
    private val place by lazy { Destination("127.0.0.1", rig.server.bucket, rig.prefix, rig.server.region) }
    private val scopes = CopyOnWriteArrayList<CoroutineScope>()
    @Volatile private var link = Link.UNMETERED

    @After
    fun stop() {
        for (s in scopes) s.cancel()
        rig.close()
    }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }

    private val doors = BucketDoors { to, access -> BucketGateway(LoopbackNet.bucketPolicy(to.host, to.bucket, rig.server.port), LoopbackNet.transport(), consent, access, to.region) }

    private fun repository(): Repository {
        val access = rig.server.credentials
        CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save(access.keyId, access.secret, rig.code, rig.master, place.targetId)
        return Repository(Host(keep, tmp.newFolder(), wrap, doors, consent)) { place }
    }

    private fun open(wanted: Collection<String>? = null): CopyCheck.Open = CopyCheck.of(repository(), scope(), { link }, wanted)

    private fun ready(wanted: Collection<String>? = null): CopyCheck = (open(wanted) as CopyCheck.Open.Ready).check

    private fun id(n: Int) = "%064x".format(n)

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** A file's original as a backup writes it, under `o/<id(n)>`, and its index entry (not in a segment yet). */
    private fun original(n: Int, size: Int = 3000, hash: Boolean = true): Pair<ByteArray, CloudEntry> {
        val plain = Random(n).nextBytes(size)
        rig.server.objects["o/" + id(n)] = Stored(OriginalKit.seal(rig.master, id(n), plain), emptyMap())
        return plain to OriginalKit.entry(id(n), size.toLong()).copy(sha256 = if (hash) sha(plain) else null)
    }

    /** Segment number [seq], holding [lines] (the header first), sealed as a backup seals it. */
    private fun segment(seq: Int, lines: List<String>) {
        val name = "%032x".format(seq)
        val plain = (listOf("""{"seg":1,"seq":$seq,"replaces":[]}""") + lines).joinToString("\n").toByteArray()
        rig.server.objects["x/$name"] = Stored(CloudSeal.seal(rig.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, plain), emptyMap())
    }

    private fun segment(seq: Int, vararg entries: CloudEntry) = segment(seq, entries.map { it.toJson() })

    @Test
    fun aWholeCopyIsTheEntrysHashAndSize() {
        val (plain, e) = original(1)
        segment(1, e)
        val check = ready()
        assertEquals(BucketCopy.Whole(plain.size.toLong(), sha(plain)), check.verify("o/" + id(1), plain.size.toLong()))
        assertTrue("nothing but reads", rig.server.requests.all { it.method == "GET" || it.method == "HEAD" })
    }

    private fun cannot(wanted: Collection<String>? = null): CopyCheck.Open.Cannot = open(wanted) as CopyCheck.Open.Cannot

    // ---- Guard 5's read-back: the content read now, every chunk opened, its bytes' hash the entry's ----

    private val chunk = CloudChunks.CHUNK

    private fun backed(readBack: CopyReadBack): CopyCheck = (CopyCheck.of(repository(), scope(), { link }, null, readBack = readBack) as CopyCheck.Open.Ready).check

    /** The stored object of photo [n], changed by [edit]. */
    private fun stored(n: Int, edit: (ByteArray) -> ByteArray) {
        val key = path(n)
        rig.server.objects[key] = Stored(edit(rig.server.objects.getValue(key).bytes.copyOf()), emptyMap())
    }

    /** Where chunk [i] of an original starts in its object. */
    private fun at(i: Long) = CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, i).toInt()

    /** The byte ranges the bucket was asked for of photo [n], in order. */
    private fun ranges(n: Int) = rig.server.requests.filter { it.method == "GET" && it.key == path(n) }.mapNotNull { it.headers["range"] }

    @Test
    fun aCopyIsReadBackWholeAndItsHashIsTheBytesRead() {
        val (plain, e) = original(1, size = 2 * chunk + 5)
        segment(1, e)
        assertEquals(BucketCopy.Whole(plain.size.toLong(), sha(plain)), ready().verify(path(1), plain.size.toLong()))
        // The head, then every chunk to the object's last byte.
        val last = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, plain.size.toLong()) - 1
        assertTrue(ranges(1).toString(), ranges(1).any { it.endsWith("-$last") })
        assertTrue("nothing but reads", rig.server.requests.all { it.method == "GET" || it.method == "HEAD" })
    }

    @Test
    fun aByteFlippedInTheMiddleOfAChunkOrInTheLastChunkKeepsThePhoto() {
        val (plain, e) = original(1, size = 2 * chunk + 5)
        val (plain2, e2) = original(2, size = 2 * chunk + 5)
        segment(1, e, e2)
        stored(1) { it.also { b -> b[at(1) + chunk / 2] = (b[at(1) + chunk / 2].toInt() xor 1).toByte() } }
        stored(2) { it.also { b -> b[b.size - 20] = (b[b.size - 20].toInt() xor 0x40).toByte() } }
        val check = ready()
        assertEquals(BucketCopy.NotSame, check.verify(path(1), plain.size.toLong()))
        assertEquals(BucketCopy.NotSame, check.verify(path(2), plain2.size.toLong()))
    }

    @Test
    fun anObjectOfOtherBytesOfTheSameLengthSealedRightKeepsThePhoto() {
        // A stale or wrong object under the same id and key, every tag good: only the hash of what is read tells it from the file.
        val (plain, e) = original(1, size = chunk + 7)
        segment(1, e)
        rig.server.objects[path(1)] = Stored(OriginalKit.seal(rig.master, id(1), Random(99).nextBytes(plain.size)), emptyMap())
        assertEquals(BucketCopy.NotSame, ready().verify(path(1), plain.size.toLong()))
    }

    @Test
    fun chunksOfAnotherKeyBehindTheRightHeadKeepThePhoto() {
        val (plain, e) = original(1, size = chunk + 7)
        segment(1, e)
        val other = OriginalKit.seal(CloudRepo.newMaster(), id(1), plain)
        stored(1) { b -> b.copyOf(CloudChunks.HEAD) + other.copyOfRange(CloudChunks.HEAD, other.size) }
        assertEquals(BucketCopy.NotSame, ready().verify(path(1), plain.size.toLong()))
    }

    @Test
    fun anObjectCutShortARangeAnsweredWholeOrAWholeObjectOfAnotherKeyKeepsThePhoto() {
        val (plain, e) = original(1, size = chunk + 7)
        val (plain2, e2) = original(2, size = chunk + 7)
        val (plain3, e3) = original(3, size = chunk + 7)
        segment(1, e, e2, e3)
        stored(1) { it.copyOf(it.size - 1) }
        rig.server.objects[path(3)] = Stored(OriginalKit.seal(CloudRepo.newMaster(), id(3), plain3), emptyMap())
        val check = ready()
        assertEquals(BucketCopy.NotSame, check.verify(path(1), plain.size.toLong()))
        assertEquals(BucketCopy.NotSame, check.verify(path(3), plain3.size.toLong()))
        rig.server.ignoresRange = true
        assertEquals(BucketCopy.NotChecked, check.verify(path(2), plain2.size.toLong()))
    }

    @Test
    fun aWholeObjectAnsweredForAWindowAfterAGoodHeadIsNotChecked() {
        val (plain, e) = original(1, size = 2 * chunk + 7)
        segment(1, e)
        val check = ready()
        // The head's range is honoured; the first window is answered 200 with the whole object (a stale cache, say).
        val window = "bytes=${at(0)}-"
        rig.server.onRequest = { seen -> if (seen.method == "GET" && seen.key == path(1) && seen.headers["range"]?.startsWith(window) == true) rig.server.ignoresRange = true }
        assertEquals(BucketCopy.NotChecked, check.verify(path(1), plain.size.toLong()))
        assertNull(check.readBackOf(path(1)))
        assertTrue(rig.server.requests.count { it.method == "GET" && it.key == path(1) } >= 2)
    }

    @Test
    fun leavingTheUnmeteredNetworkDuringTheReadBackVouchesForNothing() {
        val (plain, e) = original(1, size = chunk + 7)
        segment(1, e)
        val check = ready()
        // Off Wi-Fi once the head was read: no chunk is asked for, and the copy is not checked.
        rig.server.onRequest = { if (it.key == path(1) && it.headers["range"] == "bytes=0-${CloudChunks.HEAD - 1}") link = Link.METERED }
        assertEquals(BucketCopy.NotChecked, check.verify(path(1), plain.size.toLong()))
        assertEquals(1, ranges(1).size)
    }

    @Test
    fun aStopDuringTheReadBackEndsItBeforeTheNextWindow() {
        // Nine chunks: two windows of the read-back. Stop is pressed once the first is asked for.
        val (plain, e) = original(1, size = 9 * chunk)
        segment(1, e)
        val check = ready()
        val stopped = AtomicBoolean(false)
        rig.server.onRequest = { if (it.key == path(1) && it.headers["range"]?.startsWith("bytes=${at(0)}-") == true) stopped.set(true) }
        assertEquals(BucketCopy.NotChecked, check.verify(path(1), plain.size.toLong()) { stopped.get() })
        assertEquals(listOf("bytes=0-${CloudChunks.HEAD - 1}"), ranges(1).take(1))
        assertEquals(2, ranges(1).size)
    }

    @Test
    fun anEmptyFileIsReadBackToo() {
        val (plain, e) = original(1, size = 0)
        segment(1, e)
        assertEquals(BucketCopy.Whole(0, sha(plain)), ready().verify(path(1), 0))
        assertEquals(2, ranges(1).size)
    }

    @Test
    fun aVideoOverTheLimitIsSpotCheckedByItsFirstAndLastChunkAndReadWholeWhenAsked() {
        val limit = 2L * chunk
        // At the limit: read whole. One byte over: the head, the first chunk and the last only.
        val (atLimit, e1) = original(1, size = limit.toInt())
        val (over, e2) = original(2, size = 3 * chunk + 1)
        segment(1, e1, e2)
        val spot = backed(CopyReadBack(wholeUpTo = limit))
        assertEquals(BucketCopy.Whole(atLimit.size.toLong(), sha(atLimit)), spot.verify(path(1), limit))
        assertEquals(2, ranges(1).size)
        assertEquals(BucketCopy.Whole(over.size.toLong(), sha(over)), spot.verify(path(2), over.size.toLong()))
        val n = CloudFormat.chunkCount(over.size.toLong(), chunk)
        val end = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, over.size.toLong()) - 1
        assertEquals(
            listOf("bytes=0-${CloudChunks.HEAD - 1}", "bytes=${at(0)}-${at(1) - 1}", "bytes=${at(n - 1)}-$end"),
            ranges(2),
        )
        // What the screens say will be downloaded is what was asked for.
        fun asked(n: Int) = ranges(n).sumOf { r -> r.removePrefix("bytes=").split('-').let { it[1].toLong() - it[0].toLong() + 1 } }
        assertEquals(asked(2), CopyReadBack(wholeUpTo = limit).bytesFor(over.size.toLong()))
        assertEquals(asked(1), CopyReadBack(wholeUpTo = limit).bytesFor(limit))
        assertTrue(CopyReadBack(wholeUpTo = limit).spotChecks(limit + 1) && !CopyReadBack(wholeUpTo = limit).spotChecks(limit))
        assertFalse(CopyReadBack(wholeUpTo = limit, inFull = true).spotChecks(limit + 1))
        // A flip in a middle chunk is not seen by a spot check (its honest limit), and is with the videos read in full.
        stored(2) { it.also { b -> b[at(1) + 3] = (b[at(1) + 3].toInt() xor 1).toByte() } }
        assertEquals(BucketCopy.Whole(over.size.toLong(), sha(over)), spot.verify(path(2), over.size.toLong()))
        assertEquals(BucketCopy.NotSame, backed(CopyReadBack(wholeUpTo = limit, inFull = true)).verify(path(2), over.size.toLong()))
        // A flip in the last chunk (its one content byte and its tag) is seen by both.
        stored(2) { it.also { b -> b[b.size - 17] = (b[b.size - 17].toInt() xor 1).toByte() } }
        assertEquals(BucketCopy.NotSame, spot.verify(path(2), over.size.toLong()))
    }

    private fun path(n: Int) = "o/" + id(n)

    // ---- Guard 3: the live entry, with a hash, not rebuilt, of the file's size ----

    @Test
    fun anEntryWithoutAHashKeepsThePhoto() {
        val (plain, e) = original(1, hash = false)
        segment(1, e)
        assertEquals(BucketCopy.NoHash, ready().verify(path(1), plain.size.toLong()))
    }

    @Test
    fun aRebuiltEntryKeepsThePhotoEvenWithAHash() {
        val (plain, e) = original(1)
        segment(1, e.copy(rebuilt = true))
        assertEquals(BucketCopy.NoHash, ready().verify(path(1), plain.size.toLong()))
    }

    @Test
    fun anEntryOfAnotherSizeKeepsThePhoto() {
        val (plain, e) = original(1)
        segment(1, e)
        assertEquals(BucketCopy.OtherSize(plain.size.toLong()), ready().verify(path(1), plain.size + 1L))
    }

    @Test
    fun noEntryIsMissingEvenWhenTheObjectIsThere() {
        val (plain, _) = original(1)
        val (_, other) = original(2)
        segment(1, other)
        assertEquals(BucketCopy.Missing, ready().verify(path(1), plain.size.toLong()))
    }

    @Test
    fun theHashIsTheMergedEntrysAsVersionOneMergesIt() {
        val (plain, e) = original(1)
        // A later full entry without a hash (found again after a lost ledger) keeps the earlier one's hash; a rebuilt one never wins.
        segment(1, e.copy(atMs = 10))
        segment(2, e.copy(atMs = 20, sha256 = null), e.copy(atMs = 30, sha256 = null, rebuilt = true))
        assertEquals(BucketCopy.Whole(plain.size.toLong(), sha(plain)), ready().verify(path(1), plain.size.toLong()))
    }

    // ---- Guard 4: the index read whole from the bucket, undamaged, under a marker this app accepts and a key object that opens ----

    @Test
    fun aLineOfANewerFormatPausesTheCheck() {
        val (_, e) = original(1)
        // A deletion as a later format writes it is a newer line to this reader: it may say that this very photo was deleted.
        segment(1, listOf(e.toJson(), """{"v":3,"k":"del","id":"${id(1)}","at":1,"pa":2}"""))
        assertEquals(CopyCheckWhy.LIST_DAMAGED, cannot().why)
    }

    private fun tombstone(n: Int, at: Long, pa: Long = Long.MAX_VALUE) = """{"v":2,"k":"del","id":"${id(n)}","at":$at,"pa":$pa}"""

    @Test
    fun aTombstoneDoesNotPauseTheCheckAndADeletedPhotoHasNoCopyToVouchFor() {
        val (a, ea) = original(1)
        val (b, eb) = original(2)
        val (c, ec) = original(3)
        segment(1, ea.copy(atMs = 10), eb.copy(atMs = 10), ec.copy(atMs = 10))
        // Photo 1 was deleted from the backup (held: its object is still there, and still opens); for photo 3 the tie goes to the entry.
        segment(2, listOf(tombstone(1, at = 11), tombstone(3, at = 10)))
        val check = ready()
        assertEquals("deleted: nothing vouches for it, so the photo stays on the phone", BucketCopy.Missing, check.verify(path(1), a.size.toLong()))
        assertEquals(BucketCopy.Whole(b.size.toLong(), sha(b)), check.verify(path(2), b.size.toLong()))
        assertEquals(BucketCopy.Whole(c.size.toLong(), sha(c)), check.verify(path(3), c.size.toLong()))
        assertEquals("its object is not even read", 0, rig.server.requests("GET", path(1)).size)
    }

    @Test
    fun aDeletionWrittenSinceTheCheckKeepsThatPhotoAndNoOther() {
        val (a, ea) = original(1)
        val (b, eb) = original(2)
        segment(1, ea.copy(atMs = 10), eb.copy(atMs = 10))
        val check = ready()
        val expected = mapOf(path(1) to whole(a), path(2) to whole(b))
        assertEquals(expected.mapValues { BucketLook.THERE }, check.look(expected))
        // While the dialog was up, another device deleted photo 1. The object is held, so every HEAD still answers.
        segment(2, listOf(tombstone(1, at = 11)))
        assertEquals(mapOf(path(1) to BucketLook.MISSING, path(2) to BucketLook.THERE), check.look(expected))
        assertEquals(mapOf(path(1) to BucketLook.MISSING, path(2) to BucketLook.THERE), check.lookAfter(expected))
    }

    @Test
    fun aBadLinePausesTheCheck() {
        val (_, e) = original(1)
        segment(1, listOf(e.toJson(), """{"id":"not a file"}"""))
        assertEquals(CopyCheckWhy.LIST_DAMAGED, cannot().why)
    }

    @Test
    fun aGapPausesTheCheck() {
        val (_, e) = original(1)
        segment(1, e)
        segment(3, original(3).second)
        assertEquals(CopyCheckWhy.LIST_DAMAGED, cannot().why)
    }

    @Test
    fun aSegmentThatDoesNotOpenPausesTheCheck() {
        val (_, e) = original(1)
        segment(1, e)
        rig.server.objects["x/" + "%032x".format(2)] = Stored(ByteArray(200) { 7 }, emptyMap())
        assertEquals(CopyCheckWhy.LIST_DAMAGED, cannot().why)
    }

    @Test
    fun aListingThatNeverEndsPausesTheCheck() {
        segment(1, original(1).second)
        rig.server.listGoesRound = true
        rig.server.listPageSize = 1
        segment(2, original(2).second)
        assertEquals(CopyCheckWhy.LIST_DAMAGED, cannot().why)
    }

    @Test
    fun aListingThatSaysMoreFollowAndGivesNoTokenPausesTheCheck() {
        segment(1, original(1).second)
        segment(2, original(2).second)
        // One name a page and no token for the next: the first segment alone reads as a list with no gap.
        rig.server.listPageSize = 1
        rig.server.listDropsToken = true
        assertEquals(CopyCheckWhy.LIST_DAMAGED, cannot().why)
    }

    @Test
    fun everySegmentIsFetchedFromTheBucketAtEveryCheck() {
        val (plain, e) = original(1)
        segment(1, e)
        segment(2, original(2).second)
        ready().close()
        val before = rig.server.requests.count { it.method == "GET" && it.key.startsWith("x/") }
        assertEquals(2, before)
        // The segment that named the file is gone: a check that read a saved copy would still find it.
        rig.server.objects.remove("x/" + "%032x".format(1))
        rig.server.objects.remove("x/" + "%032x".format(2))
        segment(2, original(2).second)
        segment(1, original(3).second)
        assertEquals(BucketCopy.Missing, ready().verify(path(1), plain.size.toLong()))
        assertEquals(4, rig.server.requests.count { it.method == "GET" && it.key.startsWith("x/") })
    }

    @Test
    fun aMarkerOfANewerFormatRefuses() {
        segment(1, original(1).second)
        rig.server.objects["repo.json"] = Stored("""{"gcb":3,"check":"x"}""".toByteArray(), emptyMap())
        val c = cannot()
        assertEquals(CopyCheckWhy.REFUSED, c.why)
        assertEquals(CloudWhy.NEWER_FORMAT, c.refused)
    }

    @Test
    fun aMarkerOfFormatTwoIsThisBackupsAndTheCheckGoesOn() {
        val (plain, e) = original(1)
        segment(1, e)
        rig.server.objects["repo.json"] = Stored("""{"gcb":2,"check":"${CloudRepo.check(rig.code)}","r":5}""".toByteArray(), emptyMap())
        assertEquals(BucketCopy.Whole(plain.size.toLong(), sha(plain)), ready().verify("o/" + id(1), plain.size.toLong()))
        assertTrue("nothing but reads", rig.server.requests.all { it.method == "GET" || it.method == "HEAD" })
    }

    @Test
    fun aMissingOrDamagedMarkerPausesTheCheck() {
        segment(1, original(1).second)
        rig.server.objects.remove("repo.json")
        assertEquals(CopyCheckWhy.REPOSITORY_DAMAGED, cannot().why)
        rig.server.objects["repo.json"] = Stored("""{"gcb":"1"}""".toByteArray(), emptyMap())
        assertEquals(CopyCheckWhy.REPOSITORY_DAMAGED, cannot().why)
    }

    @Test
    fun aMissingKeyObjectPausesTheCheck() {
        segment(1, original(1).second)
        rig.server.objects.remove("k")
        assertEquals(CopyCheckWhy.REPOSITORY_DAMAGED, cannot().why)
    }

    @Test
    fun aKeyObjectOfAnotherBackupRefuses() {
        segment(1, original(1).second)
        val other = CloudCode.generate()
        rig.server.objects["k"] = Stored(CloudRepo.wrapMaster(other, CloudRepo.newMaster()), emptyMap())
        rig.server.objects["repo.json"] = Stored(CloudRepo.repoJson(other), emptyMap())
        val c = cannot()
        assertEquals(CopyCheckWhy.REFUSED, c.why)
        assertEquals(CloudWhy.WRONG_CODE, c.refused)
    }

    @Test
    fun onlyAnUnmeteredNetwork() {
        segment(1, original(1).second)
        link = Link.METERED
        assertEquals(CopyCheckWhy.METERED, cannot().why)
        link = Link.NONE
        assertEquals(CopyCheckWhy.OFFLINE, cannot().why)
        assertTrue("nothing asked of the bucket", rig.server.requests.isEmpty())
    }

    @Test
    fun aNetworkThatGoesMeteredMidCheckChecksNothingMore() {
        val (plain, e) = original(1)
        segment(1, e)
        val check = ready()
        link = Link.METERED
        assertEquals(BucketCopy.NotChecked, check.verify(path(1), plain.size.toLong()))
    }

    // ---- Guard 5: the first 2,088 bytes read now ----

    @Test
    fun aRangeAnsweredWithTheWholeObjectIsNotChecked() {
        val (plain, e) = original(1)
        segment(1, e)
        val check = ready()
        rig.server.ignoresRange = true
        assertEquals(BucketCopy.NotChecked, check.verify(path(1), plain.size.toLong()))
    }

    @Test
    fun anObjectOfAnotherLengthIsNotTheSame() {
        val (plain, e) = original(1)
        segment(1, e)
        val check = ready()
        rig.server.contentRangeTotalShift = 1
        assertEquals(BucketCopy.NotSame, check.verify(path(1), plain.size.toLong()))
    }

    @Test
    fun aBlockOfAnotherIdIsNotTheSame() {
        val (plain, e) = original(1)
        segment(1, e)
        // Another file's object under this name, of the same length: its block names its own id.
        val other = Random(9).nextBytes(plain.size)
        rig.server.objects[path(1)] = Stored(OriginalKit.seal(rig.master, id(2), other), emptyMap())
        assertEquals(BucketCopy.NotSame, ready().verify(path(1), plain.size.toLong()))
    }

    @Test
    fun aBlockOfAnotherKeyIsNotTheSame() {
        val (plain, e) = original(1)
        segment(1, e)
        rig.server.objects[path(1)] = Stored(OriginalKit.seal(CloudRepo.newMaster(), id(1), plain), emptyMap())
        assertEquals(BucketCopy.NotSame, ready().verify(path(1), plain.size.toLong()))
    }

    @Test
    fun anObjectThatIsGoneIsMissing() {
        val (plain, e) = original(1)
        segment(1, e)
        rig.server.objects.remove(path(1))
        assertEquals(BucketCopy.Missing, ready().verify(path(1), plain.size.toLong()))
    }

    @Test
    fun theHeadIsReadForEveryVerify() {
        val (plain, e) = original(1)
        segment(1, e)
        val check = ready()
        check.verify(path(1), plain.size.toLong())
        check.verify(path(1), plain.size.toLong())
        assertEquals(2, rig.server.requests.count { it.method == "GET" && it.key == path(1) && it.headers["range"] == "bytes=0-2087" })
    }

    // ---- Guard 6: not lost, and the looks before and after a move ----

    @Test
    fun anObjectTheLastBackupCheckFoundMissingKeepsThePhoto() {
        val (plain, e) = original(1)
        segment(1, e)
        val stamp = rig.keys.stamp(place.targetId)
        CloudState(File(keep, "cloud-state.json"), stamp).setReconciled(1, 2, listOf(id(1)), 0)
        assertEquals(BucketCopy.Missing, ready().verify(path(1), plain.size.toLong()))
    }

    private fun whole(plain: ByteArray) = BucketCopy.Whole(plain.size.toLong(), sha(plain))

    @Test
    fun aLookHeadsEachObjectWithItsExactLength() {
        val (a, ea) = original(1)
        val (b, eb) = original(2)
        val (c, ec) = original(3)
        segment(1, ea, eb, ec)
        val check = ready()
        rig.server.objects.remove(path(2))
        rig.server.objects[path(3)] = Stored(rig.server.objects.getValue(path(3)).bytes + byteArrayOf(0), emptyMap())
        val looks = check.look(mapOf(path(1) to whole(a), path(2) to whole(b), path(3) to whole(c)))
        assertEquals(mapOf(path(1) to BucketLook.THERE, path(2) to BucketLook.MISSING, path(3) to BucketLook.OTHER_SIZE), looks)
        assertEquals(3, rig.server.requests.count { it.method == "HEAD" })
    }

    @Test
    fun aStrictLookTakesOnlyAStandardObjectUnderTheVeryChecksumTagItWasGiven() {
        val made = (1..7).map { original(it) }
        segment(1, *made.map { it.second }.toTypedArray())
        fun bytesOf(n: Int) = rig.server.objects.getValue(path(n)).bytes
        fun md5(n: Int) = java.security.MessageDigest.getInstance("MD5").digest(bytesOf(n)).joinToString("") { "%02x".format(it) }
        val tags = (1..7).associate { path(it) to md5(it) }
        // 2: in an archive class. 3: an archive state. 4: a weak tag on the HEAD. 5: a tag that is no checksum. 6: no tag given. 7: another tag given.
        rig.server.objects[path(2)] = Stored(bytesOf(2), mapOf("x-amz-storage-class" to "GLACIER"))
        rig.server.objects[path(3)] = Stored(bytesOf(3), mapOf("x-amz-restore" to "ongoing-request=\"false\""))
        rig.server.objects[path(4)] = Stored(bytesOf(4), emptyMap(), "W/\"" + md5(4) + "\"")
        rig.server.objects[path(5)] = Stored(bytesOf(5), emptyMap(), "\"opaque-version-17\"")
        val expected = (1..7).associate { path(it) to whole(made[it - 1].first) }
        val given = tags - path(6) + (path(5) to "opaque-version-17") + (path(7) to md5(1))
        val check = ready()
        assertEquals(
            mapOf(
                path(1) to BucketLook.THERE, path(2) to BucketLook.NOT_CHECKED, path(3) to BucketLook.NOT_CHECKED, path(4) to BucketLook.NOT_CHECKED,
                path(5) to BucketLook.NOT_CHECKED, path(6) to BucketLook.NOT_CHECKED, path(7) to BucketLook.OTHER_SIZE,
            ),
            check.look(expected, given, strict = true),
        )
        // The look before a move of copies that were read back is as it was: no class is asked for, a weak or opaque tag is compared as
        // it is, and a copy with no tag kept goes by its length.
        val plain = check.look(expected, given)
        for (n in listOf(1, 2, 3, 4, 5, 6)) assertEquals("object $n", BucketLook.THERE, plain[path(n)])
        assertTrue(CopyCheck.isChecksumTag(md5(1)) && CopyCheck.isChecksumTag(md5(1) + "-3"))
        for (other in listOf("", "abc", md5(1) + "-0", md5(1) + "-", "W/" + md5(1), md5(1).dropLast(1))) assertFalse(other, CopyCheck.isChecksumTag(other))
    }

    @Test
    fun aDeletionWrittenSinceTheCheckKeepsEveryPhoto() {
        val (a, ea) = original(1)
        segment(1, ea)
        val check = ready()
        segment(2, listOf("""{"v":3,"k":"del","id":"${id(1)}","at":1,"pa":2}"""))
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.look(mapOf(path(1) to whole(a))))
        // And it stays so for the rest of the check.
        segment(2, listOf(original(5).second.toJson()))
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.look(mapOf(path(1) to whole(a))))
        assertEquals(BucketCopy.NotChecked, check.verify(path(1), a.size.toLong()))
    }

    @Test
    fun aLookReadsOnlyTheNewSegments() {
        val (a, ea) = original(1)
        segment(1, ea)
        val check = ready()
        segment(2, original(2).second)
        check.look(mapOf(path(1) to whole(a)))
        check.look(mapOf(path(1) to whole(a)))
        assertEquals(listOf("x/" + "%032x".format(1), "x/" + "%032x".format(2)), rig.server.requests.filter { it.method == "GET" && it.key.startsWith("x/") }.map { it.key })
    }

    @Test
    fun aSegmentGoneSinceTheCheckKeepsEveryPhoto() {
        val (a, ea) = original(1)
        segment(1, ea)
        segment(2, original(2).second)
        val check = ready()
        rig.server.objects.remove("x/" + "%032x".format(2))
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.look(mapOf(path(1) to whole(a))))
    }

    @Test
    fun anEntryWrittenAgainWithAnotherHashSinceTheCheckIsNotTheSame() {
        val (a, ea) = original(1)
        segment(1, ea.copy(atMs = 10))
        val check = ready()
        segment(2, ea.copy(atMs = 20, sha256 = "a".repeat(64)))
        assertEquals(mapOf(path(1) to BucketLook.OTHER_SIZE), check.look(mapOf(path(1) to whole(a))))
    }

    /** Photo [n]'s object with one byte of its chunk [i] flipped: other bytes of the same length, so another ETag. */
    private fun flipIn(n: Int, i: Long) = stored(n) { b -> b.also { it[at(i) + 10] = (it[at(i) + 10].toInt() xor 1).toByte() } }

    @Test
    fun anObjectWrittenAgainWithOtherBytesOfTheSameLengthSinceItsReadBackIsNotThere() {
        val (a, ea) = original(1)
        segment(1, ea)
        val check = ready()
        assertEquals(whole(a), check.verify(path(1), a.size.toLong()))
        val tag = check.tagOf(path(1))
        val md5 = MessageDigest.getInstance("MD5").digest(rig.server.objects.getValue(path(1)).bytes).joinToString("") { "%02x".format(it) }
        assertEquals("the ETag the read-back was answered with, without its quotes", md5, tag)
        // Between the read-back and the move: the entry as it was, the object of the same length, other bytes.
        flipIn(1, 0)
        val expected = mapOf(path(1) to whole(a))
        assertEquals(mapOf(path(1) to BucketLook.OTHER_SIZE), check.look(expected))
        // A move made later in a session of its own, with the ETag the check's caller kept: before and after.
        val later = ready()
        assertEquals(mapOf(path(1) to BucketLook.OTHER_SIZE), later.look(expected, mapOf(path(1) to tag!!)))
        assertEquals(mapOf(path(1) to BucketLook.OTHER_SIZE), later.lookAfter(expected, mapOf(path(1) to "\"$tag\"")))
        // With no ETag kept, the length alone is looked at, and the swap is not seen.
        assertEquals(mapOf(path(1) to BucketLook.THERE), later.look(expected))
    }

    @Test
    fun anUnchangedObjectIsThereByItsETagAndAHeadThatGivesNoneChecksNothing() {
        val (a, ea) = original(1)
        segment(1, ea)
        val tag = ready().let { it.verify(path(1), a.size.toLong()); it.tagOf(path(1))!! }
        val later = ready()
        val expected = mapOf(path(1) to whole(a))
        assertEquals(mapOf(path(1) to BucketLook.THERE), later.look(expected, mapOf(path(1) to "\"$tag\"")))
        assertEquals(mapOf(path(1) to BucketLook.THERE), later.lookAfter(expected, mapOf(path(1) to tag)))
        rig.server.readsWithoutEtag = true
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), later.look(expected, mapOf(path(1) to tag)))
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), later.lookAfter(expected, mapOf(path(1) to tag)))
    }

    @Test
    fun aProviderThatGivesNoETagIsLookedAtByTheLengthAlone() {
        rig.server.readsWithoutEtag = true
        val (a, ea) = original(1)
        segment(1, ea)
        val check = ready()
        assertEquals(whole(a), check.verify(path(1), a.size.toLong()))
        assertNull(check.tagOf(path(1)))
        flipIn(1, 0)
        assertEquals(mapOf(path(1) to BucketLook.THERE), check.look(mapOf(path(1) to whole(a))))
    }

    @Test
    fun whatTheReadBackReadIsKeptWholeOrTheSpotChecksPartsWithTheirPlainHashes() {
        val (plain, e) = original(1, size = 3 * chunk + 100)
        segment(1, e)
        val spot = backed(CopyReadBack(wholeUpTo = chunk.toLong()))
        assertEquals(whole(plain), spot.verify(path(1), plain.size.toLong()))
        val seen = spot.readBackOf(path(1))!!
        assertFalse(seen.whole)
        // The first chunk and the last (a short one), by content offset, each with the hash of its plain bytes: for the caller's own file.
        assertEquals(listOf(0L to chunk, 3L * chunk to 100), seen.parts.map { it.offset to it.length })
        assertEquals(listOf(sha(plain.copyOfRange(0, chunk)), sha(plain.copyOfRange(3 * chunk, plain.size))), seen.parts.map { it.sha256 })
        val full = backed(CopyReadBack(wholeUpTo = chunk.toLong(), inFull = true))
        full.verify(path(1), plain.size.toLong())
        assertTrue(full.readBackOf(path(1))!!.whole)
        assertTrue(full.readBackOf(path(1))!!.parts.isEmpty())
        // A copy not vouched for leaves nothing behind, not even an earlier read's.
        flipIn(1, 1)
        assertEquals(BucketCopy.NotSame, full.verify(path(1), plain.size.toLong()))
        assertNull(full.readBackOf(path(1)))
    }

    @Test
    fun anObjectWrittenAgainBetweenTheAnswersOfOneReadBackIsNotChecked() {
        val (plain, e) = original(1, size = 3 * chunk)
        segment(1, e)
        val check = backed(CopyReadBack(wholeUpTo = chunk.toLong()))
        // A middle chunk, which a spot check never reads, changes right before its last chunk is asked for: only the ETag tells.
        val last = "bytes=${at(2)}-"
        rig.server.onRequest = { seen -> if (seen.method == "GET" && seen.key == path(1) && seen.headers["range"]?.startsWith(last) == true) flipIn(1, 1) }
        assertEquals(BucketCopy.NotChecked, check.verify(path(1), plain.size.toLong()))
        assertNull(check.tagOf(path(1)))
        rig.server.onRequest = null
        assertEquals(whole(plain), check.verify(path(1), plain.size.toLong()))
        assertNotNull(check.tagOf(path(1)))
    }

    @Test
    fun onlyTheWantedEntriesAreKeptButEverySegmentIsRead() {
        val (a, ea) = original(1)
        val (b, eb) = original(2)
        segment(1, ea, eb)
        val check = ready(wanted = listOf(path(1)))
        assertEquals(whole(a), check.verify(path(1), a.size.toLong()))
        assertEquals(BucketCopy.NotChecked, check.verify(path(2), b.size.toLong()))
    }

    @Test
    fun nothingIsEverWritten() {
        val (a, ea) = original(1)
        segment(1, ea)
        val check = ready()
        check.verify(path(1), a.size.toLong())
        segment(2, original(2).second)
        check.look(mapOf(path(1) to whole(a)))
        check.lookAfter(mapOf(path(1) to whole(a)))
        CopyCheck.refusalOf(repository(), scope(), { link })
        check.close()
        assertFalse(rig.server.requests.isEmpty())
        assertEquals(emptyList<String>(), rig.server.requests.filter { it.method != "GET" && it.method != "HEAD" }.map { it.toString() })
    }

    @Test
    fun aClosedCheckChecksNothing() {
        val (a, ea) = original(1)
        segment(1, ea)
        val check = ready()
        check.close()
        assertEquals(BucketCopy.NotChecked, check.verify(path(1), a.size.toLong()))
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.look(mapOf(path(1) to whole(a))))
    }

    // ---- The look after a move: never silent ----

    @Test
    fun theLookAfterAMoveHeadsEveryObjectEvenWhenTheListChangedAndSaysWhatTheHeadsProve() {
        val (a, ea) = original(1)
        val (b, eb) = original(2)
        val (c, ec) = original(3)
        segment(1, ea, eb, ec)
        val check = ready()
        // While the dialog was up: a deletion of another format in the list, one object erased, one of another length.
        segment(2, listOf("""{"v":3,"k":"del","id":"${id(9)}","at":1,"pa":2}"""))
        rig.server.objects.remove(path(2))
        rig.server.objects[path(3)] = Stored(rig.server.objects.getValue(path(3)).bytes + byteArrayOf(0), emptyMap())
        val expected = mapOf(path(1) to whole(a), path(2) to whole(b), path(3) to whole(c))
        // The look before a batch says nothing then; the look after says what each HEAD proves, and only the list can vouch for the first.
        val after = mapOf(path(1) to BucketLook.NOT_CHECKED, path(2) to BucketLook.MISSING, path(3) to BucketLook.OTHER_SIZE)
        assertEquals(after, check.lookAfter(expected))
        assertEquals(3, rig.server.requests.count { it.method == "HEAD" })
        assertEquals(expected.mapValues { BucketLook.NOT_CHECKED }, check.look(expected))
        // Spoiled for the rest of the check, and still every object is asked.
        assertEquals(after, check.lookAfter(expected))
        assertEquals(6, rig.server.requests.count { it.method == "HEAD" })
    }

    @Test
    fun aLookAfterWithTheListWholeIsTheLook() {
        val (a, ea) = original(1)
        val (b, eb) = original(2)
        segment(1, ea, eb)
        val check = ready(wanted = listOf(path(1), path(2)))
        rig.server.objects.remove(path(2))
        assertEquals(mapOf(path(1) to BucketLook.THERE, path(2) to BucketLook.MISSING), check.lookAfter(mapOf(path(1) to whole(a), path(2) to whole(b))))
        // An object the check did not keep the entry of: a HEAD can still prove it gone, never that it is there.
        val (x, _) = original(7)
        assertEquals(mapOf(path(7) to BucketLook.NOT_CHECKED), check.lookAfter(mapOf(path(7) to whole(x))))
        rig.server.objects.remove(path(7))
        assertEquals(mapOf(path(7) to BucketLook.MISSING), check.lookAfter(mapOf(path(7) to whole(x))))
    }

    @Test
    fun aLookAfterThatCannotBeMadeAsksNothingAndSaysNotChecked() {
        val (a, ea) = original(1)
        segment(1, ea)
        val check = ready()
        val heads = rig.server.requests.count { it.method == "HEAD" }
        link = Link.METERED
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.lookAfter(mapOf(path(1) to whole(a))))
        link = Link.UNMETERED
        check.close()
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.lookAfter(mapOf(path(1) to whole(a))))
        assertEquals(heads, rig.server.requests.count { it.method == "HEAD" })
    }

    // ---- A read of the new segments that fails part way (review round 3, P1) ----

    private fun segName(seq: Int) = "x/" + "%032x".format(seq)

    /** Another device's deletion of photo [n]: a line of a newer format, which this reader must never read past. */
    private fun deletionOf(n: Int) = """{"v":3,"k":"del","id":"${id(n)}","at":1,"pa":2}"""

    /** Every GET of [key] fails (whatever the retries) while the flag it gives back is set. */
    private fun failing(key: String): AtomicBoolean {
        val on = AtomicBoolean(true)
        rig.server.inject(times = 1000, fault = FakeS3Server.Fault.Status(500, "InternalError")) { on.get() && it.method == "GET" && it.key == key }
        return on
    }

    @Test
    fun aNewSegmentWhoseReadFailedDuringALookIsNeverTakenAsReadAfterwards() {
        val (a, ea) = original(1)
        segment(1, ea)
        val check = ready()
        // Written after the check's first read (as during a move): another device's deletion of photo 1. Its read fails.
        segment(2, listOf(deletionOf(1)))
        val on = failing(segName(2))
        val expected = mapOf(path(1) to whole(a))
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.look(expected))
        // The network is back: the same check never says the copy is there, before a batch or after it.
        on.set(false)
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.look(expected))
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.lookAfter(expected))
        // A new check reads the deletion and pauses.
        assertEquals(CopyCheckWhy.LIST_DAMAGED, cannot().why)
    }

    @Test
    fun aReadOfTheListThatFailedSpoilsTheRestOfTheCheckEvenWhenTheSegmentIsHarmless() {
        val (a, ea) = original(1)
        segment(1, ea)
        val check = ready()
        segment(2, original(5).second)
        val on = failing(segName(2))
        val expected = mapOf(path(1) to whole(a))
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.look(expected))
        // What the bucket held while the request failed is not known: nothing this check says vouches for a copy any more.
        on.set(false)
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.look(expected))
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.lookAfter(expected))
        // A HEAD still proves a copy gone.
        rig.server.objects.remove(path(1))
        assertEquals(mapOf(path(1) to BucketLook.MISSING), check.lookAfter(expected))
    }

    @Test
    fun aReadOfTheListThatFailedInTheLookAfterAMoveSpoilsTheRestOfTheCheckToo() {
        val (a, ea) = original(1)
        segment(1, ea)
        val check = ready()
        segment(2, original(5).second)
        val on = failing(segName(2))
        val expected = mapOf(path(1) to whole(a))
        // The look after the move is the first to read the new segment, and its request fails: its HEAD alone cannot vouch.
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.lookAfter(expected))
        on.set(false)
        // Spoiled from then on, whichever look comes next.
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.lookAfter(expected))
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.look(expected))
    }

    @Test
    fun aSegmentReadJustBeforeTheWiFiWentIsReadAgainWhenItIsBack() {
        val (a, ea) = original(1)
        segment(1, ea)
        val check = ready()
        // Segment 2 (the deletion) reads whole; the Wi-Fi goes before segment 3 is asked for.
        segment(2, listOf(deletionOf(1)))
        segment(3, original(5).second)
        val dropped = AtomicBoolean(false)
        rig.server.onRequest = { seen -> if (seen.method == "GET" && seen.key == segName(2) && dropped.compareAndSet(false, true)) link = Link.METERED }
        val expected = mapOf(path(1) to whole(a))
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.look(expected))
        assertTrue(dropped.get())
        assertTrue("segment 3 was not asked for", rig.server.requests("GET", segName(3)).isEmpty())
        // Back on Wi-Fi: nothing of the cut read was kept, so segment 2 is read again and its deletion seen.
        link = Link.UNMETERED
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.look(expected))
        assertEquals(2, rig.server.requests("GET", segName(2)).size)
        assertEquals(mapOf(path(1) to BucketLook.NOT_CHECKED), check.lookAfter(expected))
    }

    // ---- The probe before a check starts: the marker and the key object, no index ----

    @Test
    fun theProbeReadsNoSegmentAndSaysWhatTheCheckWould() {
        segment(1, original(1).second)
        assertEquals(null, CopyCheck.refusalOf(repository(), scope(), { link }))
        assertTrue("no segment fetched", rig.server.requests.none { it.key.startsWith("x/") })
        rig.server.objects.remove("k")
        assertEquals(CopyCheckWhy.REPOSITORY_DAMAGED, CopyCheck.refusalOf(repository(), scope(), { link })?.why)
        link = Link.METERED
        assertEquals(CopyCheckWhy.METERED, CopyCheck.refusalOf(repository(), scope(), { link })?.why)
        assertEquals(emptyList<String>(), rig.server.requests.filter { it.method != "GET" && it.method != "HEAD" }.map { it.toString() })
    }
}
