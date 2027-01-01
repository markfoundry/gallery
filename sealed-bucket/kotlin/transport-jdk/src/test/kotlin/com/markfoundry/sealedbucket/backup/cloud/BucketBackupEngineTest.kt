package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupControl
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.SimulatedKill
import com.markfoundry.sealedbucket.backup.SourceReader
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The real backup engine, the real target and gateway, against a bucket that checks every signature. */
class BucketBackupEngineTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val utc = ZoneId.of("UTC")

    @After
    fun stop() = rig.close()

    private fun engine(target: BucketBackupTarget, reader: SourceReader = phone) = BackupEngine(target, ledger, reader, BackupArrangement.BY_DATE, utc) { clock++ }

    private fun puts(prefix: String) = rig.server.requests("PUT", prefix).filterNot { it.has("uploadId") }

    // ------------------------------------------------------------------------------- what the ledger keeps of an upload

    private fun hexOf(algorithm: String, bytes: ByteArray) = CloudKeys.hex(java.security.MessageDigest.getInstance(algorithm).digest(bytes))

    private fun headTag(id: String) = rig.s3().head("o/$id")?.etag?.trim('"')

    @Test
    fun theLedgerRowOfAnUploadKeepsTheHashOfWhatWasSealedAndTheTagTheBucketGaveIt() {
        val a = phone.add(1, size = 3000)
        val empty = phone.add(2, size = 0)
        assertEquals(BackupEnd.Complete, engine(rig.target()).run(listOf(a, empty)).end)
        for (s in listOf(a, empty)) {
            val id = rig.idOf(s)
            val row = ledger.records(rig.target().id).getValue(s.key)
            // The hash is of the plain bytes the object really holds, and the tag is the bucket's own of the sealed bytes it stored.
            assertEquals(hexOf("SHA-256", rig.openOriginal(id)), row.sha256)
            assertEquals(hexOf("MD5", rig.objectBytes("o/$id")), row.copyTag)
            assertEquals(headTag(id), row.copyTag)
        }
    }

    @Test
    fun theHashKeptIsOfTheBytesThatWereSentNotOfTheFileAsItWasPlanned() {
        val a = phone.add(1, size = 5000)
        val planned = phone.content(1).copyOf()
        // The file's bytes are other ones by the time it is read for the upload (same size, same time).
        val other = ByteArray(5000) { (it * 7 + 3).toByte() }
        val reader = object : SourceReader {
            override fun open(source: com.markfoundry.sealedbucket.domain.BackupSource): InputStream = ByteArrayInputStream(other)
        }
        assertEquals(BackupEnd.Complete, engine(rig.target(), reader).run(listOf(a)).end)
        val row = ledger.records(rig.target().id).getValue(a.key)
        assertEquals(hexOf("SHA-256", other), row.sha256)
        assertFalse(hexOf("SHA-256", planned) == row.sha256)
        assertArrayEquals(other, rig.openOriginal(rig.idOf(a)))
    }

    @Test
    fun aBucketWhoseTagIsNotTheChecksumOfTheBytesSentKeepsNoHashAndNoTag() {
        // A bucket that encrypts with a key of its own: its ETag looks like an MD5 and is not one.
        rig.server.encryptionHeaders = mapOf("x-amz-server-side-encryption" to "aws:kms")
        val a = phone.add(1, size = 3000)
        assertEquals(BackupEnd.Complete, engine(rig.target()).run(listOf(a)).end)
        val row = ledger.records(rig.target().id).getValue(a.key)
        assertNull(row.sha256)
        assertNull(row.copyTag)
    }

    @Test
    fun aFileFoundAlreadyInTheBucketGetsARowWithNoHashAndNoTag() {
        val a = phone.add(1, size = 3000)
        assertEquals(BackupEnd.Complete, engine(rig.target()).run(listOf(a)).end)
        // The ledger is lost: the next run finds the object by its id and writes the row again, with nothing of an upload it did not make.
        val fresh = MemoryLedger()
        val r = BackupEngine(rig.target(), fresh, phone, BackupArrangement.BY_DATE, utc) { clock++ }.run(listOf(a))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(0, r.copied)
        val row = fresh.records(rig.target().id).getValue(a.key)
        assertEquals("o/" + rig.idOf(a), row.destPath)
        assertNull(row.sha256)
        assertNull(row.copyTag)
    }

    @Test
    fun aTryThatIsThrownAwayLeavesNoRecordForALaterRowOfTheSameFile() {
        val a = phone.add(1, size = 3000)
        val target = rig.target()
        target.preflight()
        fun upload(commit: Boolean) = target.startFile(a).also { f ->
            f.output.write(phone.content(1))
            f.finish()
            if (commit) f.commit(a.name, a.modifiedMs)
        }
        // An upload that committed left its record; a later try of the same file that is thrown away takes it with it, so a row written
        // for the file afterwards (found already there) keeps nothing of an upload that is not its own.
        upload(commit = true)
        upload(commit = false).discard()
        assertNull(target.storedAs(a))
        // And a committed upload's record is given once.
        upload(commit = true)
        assertEquals(hexOf("SHA-256", phone.content(1)), target.storedAs(a)?.sha256)
        assertNull(target.storedAs(a))
    }

    @Test
    fun anUploadInPartsKeepsItsTagOnlyWhenTheBucketsTagIsTheOneItsPartsMake() {
        val size = 9 * 1024 * 1024
        // S3's own form for parts (the MD5 of the parts' MD5s and their count): kept, and it is what a HEAD answers.
        rig.server.multipartEtagsOfParts = true
        val a = phone.add(1, name = "VID_1.mp4", size = size)
        assertEquals(BackupEnd.Complete, engine(rig.target()).run(listOf(a)).end)
        val row = ledger.records(rig.target().id).getValue(a.key)
        assertEquals(hexOf("SHA-256", phone.content(1)), row.sha256)
        assertTrue(row.copyTag.orEmpty().endsWith("-2"))
        assertEquals(headTag(rig.idOf(a)), row.copyTag)
        // A bucket with a tag of another form for parts (here the MD5 of the whole): none is kept, so nothing is taken on trust.
        rig.server.multipartEtagsOfParts = false
        val b = phone.add(2, name = "VID_2.mp4", size = size)
        assertEquals(BackupEnd.Complete, engine(rig.target()).run(listOf(b)).end)
        val other = ledger.records(rig.target().id).getValue(b.key)
        assertNull(other.sha256)
        assertNull(other.copyTag)
    }

    // ----------------------------------------------------------------------------------------------------- first run

    @Test
    fun aFirstRunEncryptsEveryFileAndItsThumbnailAndNothingNamesThem() {
        val a = phone.add(1, size = 3000)
        val b = phone.add(2, name = "VID_2.mp4", size = 70_000)
        val c = phone.add(3, size = 0)
        val r = engine(rig.target()).run(listOf(a, b, c))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(3, r.copied)
        for (s in listOf(a, b, c)) {
            val id = rig.idOf(s)
            assertArrayEquals("content of ${s.name}", phone.content(s.mediaId), rig.openOriginal(id))
            assertEquals(CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, s.sizeBytes), rig.objectBytes("o/$id").size.toLong())
            assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), rig.openThumb(id))
            val meta = rig.openMeta(id)
            assertEquals(s.name, meta.name)
            assertEquals(s.relativePath, meta.folder)
            assertEquals("image/jpeg", meta.mime)
            assertEquals(s.sizeBytes, meta.size)
            assertEquals(s.modifiedMs, meta.modifiedMs)
            assertTrue(meta.thumbnail)
            assertNull("the hash is not known when the first part is sent", meta.sha256)
        }
        // The index has every entry with the plaintext hash, in one segment.
        val entries = rig.indexEntries().associateBy { it.id }
        assertEquals(3, entries.size)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        assertEquals(CloudKeys.hex(digest.digest(phone.content(1))), entries.getValue(rig.idOf(a)).sha256)
        assertEquals(1, rig.segments().size)
        // Nothing in the bucket (a key or a byte) holds a name, a folder or a plain mime type: each looked for in full (9 bytes or more, which random
        // ciphertext spells about once in 10^17 runs; four bytes such as "IMG_" turned up in 75 KB of it about once in 18,000).
        val everything = rig.server.objects.entries.joinToString("\n") { it.key + String(it.value.bytes, Charsets.ISO_8859_1) }
        val keys = rig.server.objects.keys.joinToString("\n")
        val words = listOf(a, b, c).flatMap { listOf(it.name, it.relativePath) } + "image/jpeg"
        for (word in words) {
            assertTrue("$word", word.length >= 9)
            assertFalse("$word is in the bucket", word in everything)
        }
        // The short words are looked for in the names of the objects only.
        for (word in listOf("IMG_", "VID_", "DCIM", "Camera", "jpg", "mp4")) assertFalse("$word is in a name in the bucket", word in keys)
        // The ledger knows each by its object path only.
        assertEquals("o/" + rig.idOf(a), ledger.records(rig.target().id).getValue(a.key).destPath)
        assertTrue(rig.server.requests.all { it.signatureOk })
    }

    @Test
    fun everyRequestIsSignedWithTheRealHashAndSendsAnOctetStreamBody() {
        engine(rig.target()).run(listOf(phone.add(1, size = 500)))
        assertTrue(rig.server.requests.all { it.signatureOk })
        for (p in rig.server.requests.filter { it.method == "PUT" }) assertEquals("application/octet-stream", p.headers["content-type"])
        val names = rig.server.requests.flatMap { it.headers.keys }.toSet()
        for (bad in listOf("cookie", "referer", "origin")) assertFalse(bad, bad in names)
        // The keyed tag is the only metadata, and it is not a hash of the file.
        val tag = rig.server.objects.getValue("o/" + rig.idOf(phone.add(1, size = 500))).meta
        assertEquals(setOf("x-amz-meta-gcb-m"), tag.keys)
    }

    @Test
    fun aSecondRunWritesNothingAndANewFileGoesAlone() {
        val a = phone.add(1)
        val target = rig.target()
        engine(target).run(listOf(a))
        val before = rig.server.requests.size
        val again = engine(rig.target()).run(listOf(a))
        assertEquals(0, again.copied)
        assertEquals(0, again.alreadyThere)
        assertEquals("a rerun has nothing to preflight", before, rig.server.requests.size)
        val b = phone.add(2)
        val third = engine(rig.target()).run(listOf(a, b))
        assertEquals(1, third.copied)
        assertEquals(2, rig.objectKeys().size)
    }

    // ----------------------------------------------------------------------------------------------------- lost ledger

    @Test
    fun aLostLedgerFindsEveryFileByItsIdAndUploadsNothingTwice() {
        val sources = (1L..4L).map { phone.add(it, size = 1000 + it.toInt()) }
        engine(rig.target()).run(sources)
        val segmentsBefore = rig.segments()
        val objectPuts = puts("o/").size
        val fresh = MemoryLedger()
        val r = BackupEngine(rig.target(), fresh, phone, BackupArrangement.BY_DATE, utc) { clock++ }.run(sources)
        assertEquals(0, r.copied)
        assertEquals(4, r.alreadyThere)
        assertEquals(objectPuts, puts("o/").size)
        // One listing answered for all four: no HEAD of an object was needed.
        assertEquals(0, rig.server.requests("HEAD", "o/").size - 4)
        assertEquals("the index already had them: no new segment", segmentsBefore, rig.segments())
        assertEquals(4, fresh.records(rig.target().id).size)
    }

    @Test
    fun aLostLedgerWithSomeRowsLooksForEachNewFileWithAHead() {
        val a = phone.add(1)
        engine(rig.target()).run(listOf(a))
        val b = phone.add(2)
        // The ledger has a row for a: b is looked for by its id with a HEAD and, being absent, uploaded.
        val heads = rig.server.requests("HEAD", "o/").size
        val r = engine(rig.target()).run(listOf(a, b))
        assertEquals(1, r.copied)
        assertEquals(heads + 1, rig.server.requests("HEAD", "o/").size - 1)
    }

    @Test
    fun anObjectOfTheWrongLengthIsNotTakenForTheCopy() {
        val a = phone.add(1, size = 2000)
        rig.server.objects["o/" + rig.idOf(a)] = FakeS3Server.Stored(ByteArray(10), mapOf("x-amz-meta-gcb-m" to rig.keys.tag(CloudKeys.fromHex(rig.idOf(a))!!, a.sizeBytes, a.modifiedMs)))
        val r = BackupEngine(rig.target(), MemoryLedger(), phone, BackupArrangement.BY_DATE, utc) { clock++ }.run(listOf(a))
        assertEquals(1, r.copied)
        assertArrayEquals(phone.content(1), rig.openOriginal(rig.idOf(a)))
    }

    @Test
    fun anObjectOfTheRightLengthWithOurOwnTagButNoOpeningBlockIsNotTakenForTheCopy() {
        val a = phone.add(1, size = 2000)
        // The tag is ours and the length is right: only the block that opens (section 7) can make it the copy, and these bytes are not one.
        rig.server.objects["o/" + rig.idOf(a)] = FakeS3Server.Stored(
            ByteArray(CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, 2000).toInt()),
            mapOf("x-amz-meta-gcb-m" to rig.keys.tag(CloudKeys.fromHex(rig.idOf(a))!!, a.sizeBytes, a.modifiedMs)),
        )
        // One row exists (another file), so each id is asked with a HEAD instead of one listing.
        val other = phone.add(2)
        val ledger2 = MemoryLedger()
        BackupEngine(rig.target(), ledger2, phone, BackupArrangement.BY_DATE, utc) { clock++ }.run(listOf(other))
        val r = BackupEngine(rig.target(), ledger2, phone, BackupArrangement.BY_DATE, utc) { clock++ }.run(listOf(other, a))
        assertEquals(1, r.copied)
        assertEquals(0, r.alreadyThere)
        assertArrayEquals(phone.content(1), rig.openOriginal(rig.idOf(a)))
    }

    @Test
    fun aStoredObjectOfTheWrongLengthFailsTheFileAndNothingIsRecordedForIt() {
        val a = phone.add(1, size = 400)
        rig.server.inject(times = 100, fault = Fault.Status(200, declaredLength = 7)) { it.method == "HEAD" && it.key.startsWith("o/") }
        val r = engine(rig.target()).run(listOf(a))
        assertEquals(1, r.failed)
        assertEquals(0, r.copied)
        assertTrue(ledger.records(rig.target().id).isEmpty())
    }

    @Test
    fun aChangedFileGetsAnObjectOfItsOwnNextToTheOldOne() {
        val a = phone.add(1, modifiedMs = 1_700_000_000_000L)
        engine(rig.target()).run(listOf(a))
        val edited = a.copy(modifiedMs = a.modifiedMs + 5_000)
        phone.put(1, phone.content(1).reversedArray())
        val r = engine(rig.target()).run(listOf(edited))
        assertEquals(1, r.copied)
        assertEquals(2, rig.objectKeys().size)
        assertTrue(rig.idOf(a) != rig.idOf(edited))
        assertArrayEquals(phone.content(1), rig.openOriginal(rig.idOf(edited)))
    }

    // --------------------------------------------------------------------------------------------------------- multipart

    @Test
    fun aBigFileGoesUpInPartsAndOpensAgainByRange() {
        val size = 20 * 1024 * 1024 + 123
        val v = phone.add(7, name = "VID_7.mp4", size = size)
        val r = engine(rig.target()).run(listOf(v))
        assertEquals(1, r.copied)
        val id = rig.idOf(v)
        val parts = rig.server.requests("PUT").filter { it.has("uploadId") }
        assertTrue("three parts of 8 MiB at most", parts.size == 3)
        assertEquals(1, rig.server.requests("POST").count { it.has("uploads") })
        assertEquals(1, rig.server.requests("POST").count { it.has("uploadId") })
        assertTrue(rig.server.uploads.isEmpty())
        assertTrue(rig.state().all().isEmpty())
        assertArrayEquals(phone.content(7), rig.openOriginal(id))
        // A ranged read of the middle of the video through the bucket's own Range support.
        val bytes = rig.objectBytes("o/$id")
        val s3 = rig.s3()
        val head = s3.firstBytes("o/$id", CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL))!!
        val before = rig.server.requests("GET").size
        val got = CoreKit.readRanged(rig.keys, CloudKeys.fromHex(id)!!, head, 5_000_000L, 5_000_099L) { a, b -> s3.getRanged("o/$id", a, b) }
        assertEquals("one ranged request for the read", 1, rig.server.requests("GET").size - before)
        assertArrayEquals(phone.content(7).copyOfRange(5_000_000, 5_000_100), got)
        assertEquals(CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, size.toLong()), bytes.size.toLong())
    }

    @Test
    fun aBigFileUploadsWhenTheProvidersEtagIsNotTheMd5OfItsPartsAndItIsAskedAboutOnce() {
        rig.server.wrongEtags = true
        val size = 20 * 1024 * 1024 + 123
        val v = phone.add(7, name = "VID_7.mp4", size = size)
        val r = engine(rig.target()).run(listOf(v))
        assertEquals(0, r.failed)
        assertEquals(1, r.copied)
        assertEquals("three parts, the first sent twice (its first answer of that form was asked for again), the others once", 4, rig.server.requests("PUT").count { it.has("uploadId") })
        assertEquals("the provider was asked about one part's size, once", 1, rig.server.requests("GET").count { it.has("part-number-marker") })
        assertArrayEquals(phone.content(7), rig.openOriginal(rig.idOf(v)))
    }

    @Test
    fun theAbortedUploadIsAbortedAndTheFileIsNotThereWhenTheBytesDoNotMatchTheSize() {
        val v = phone.add(8, name = "VID_8.mp4", size = 20 * 1024 * 1024)
        phone.grow(8, 5000) // the file grew after the library was read
        val r = engine(rig.target()).run(listOf(v))
        assertEquals(0, r.copied)
        assertEquals(1, r.failed)
        assertTrue(rig.objectKeys().isEmpty())
        assertTrue("no unfinished upload is left billing storage", rig.server.uploads.isEmpty())
    }

    @Test
    fun aKillMidUploadLeavesAnUploadTheNextRunAbortsBeforeItGoesOn() {
        val v = phone.add(9, name = "VID_9.mp4", size = 20 * 1024 * 1024)
        val dying = SourceReader { s ->
            val bytes = phone.content(s.mediaId)
            object : InputStream() {
                var at = 0
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (at >= 12 * 1024 * 1024) throw SimulatedKill()
                    val n = minOf(len, bytes.size - at)
                    System.arraycopy(bytes, at, b, off, n)
                    at += n
                    return n
                }
            }
        }
        try {
            engine(rig.target(), dying).run(listOf(v))
            fail("the process should have died")
        } catch (_: SimulatedKill) {
        }
        assertEquals("one part was sent and the upload is still open", 1, rig.server.uploads.size)
        assertEquals(1, rig.state().all().size)
        assertTrue(rig.objectKeys().isEmpty())
        // The next run (a new process: new target, same files) aborts it first and then uploads the whole file again.
        val r = engine(rig.target()).run(listOf(v))
        assertEquals(1, r.copied)
        assertTrue(rig.server.requests("DELETE").any { it.has("uploadId") })
        assertTrue(rig.server.uploads.isEmpty())
        assertArrayEquals(phone.content(9), rig.openOriginal(rig.idOf(v)))
        assertTrue(rig.state().all().isEmpty())
    }

    @Test
    fun anUploadSomeoneElseStartedIsAbortedOnlyWhenADayOld() {
        rig.server.nowMs = rig.nowMs - 25L * 3_600_000
        rig.server.uploads["old"] = FakeS3Server.Upload("o/" + "a".repeat(64), rig.server.nowMs, emptyMap())
        rig.server.nowMs = rig.nowMs - 3_600_000
        rig.server.uploads["recent"] = FakeS3Server.Upload("o/" + "b".repeat(64), rig.server.nowMs, emptyMap())
        engine(rig.target()).run(listOf(phone.add(1)))
        assertEquals(setOf("recent"), rig.server.uploads.keys)
    }

    // ----------------------------------------------------------------------------------------------- consent and stop

    @Test
    fun withdrawingConsentMidRunStopsTheNextRequestAndSaysSo() {
        val sources = (1L..5L).map { phone.add(it, size = 800) }
        var atWithdrawal = -1
        val control = BackupControl(progress = { p ->
            if (p.done == 2) {
                rig.consent = false
                atWithdrawal = rig.server.requests.size
            }
        })
        // One file at a time: it counts the files copied before the withdrawal; with uploads at once a file in flight may finish meanwhile (13.11).
        val r = engine(rig.target(uploads = 1)).run(sources, control)
        assertEquals(BackupEnd.Cloud(CloudWhy.NOT_ALLOWED), r.end)
        assertEquals(2, r.copied)
        assertTrue("the progress callback ran when the second file was done", atWithdrawal > 0)
        // Nothing more is sent after the withdrawal, not even by the end-of-run flush of the index.
        assertEquals(atWithdrawal, rig.server.requests.size)
        assertEquals(2, rig.objectKeys().size)
        assertTrue("the entries are safe in the journal", rig.journal.length() > 0)
    }

    @Test
    fun aReleasedTargetHoldsNoKeyAndWillNotWorkAgain() {
        val target = rig.target()
        val a = phone.add(1)
        engine(target).run(listOf(a))
        target.release()
        try {
            target.startFile(phone.add(2))
            fail("a released target started a file")
        } catch (_: IllegalStateException) {
        }
    }

    @Test
    fun aReleasedTargetAlsoZeroesTheRecoveryCodeItWasGiven() {
        val mine = rig.code.copy()
        val target = rig.target(code = mine)
        engine(target).run(listOf(phone.add(1)))
        assertTrue("the code is in use during the run", CoreKit.codeBytes(mine).any { it != 0.toByte() })
        target.release()
        assertTrue("and gone when the run is over", CoreKit.codeBytes(mine).all { it == 0.toByte() })
    }

    @Test
    fun aFileThatIsDiscardedZeroesItsSealingKeyAndTakesNoMoreBytes() {
        val target = rig.target()
        val file = target.startFile(phone.add(1, size = 500))
        file.output.write(ByteArray(100) { 7 })
        file.discard()
        // Nothing more is sealed under the file's own key: the stream is closed (its key and its held chunk zeroed), so a write after the discard is refused.
        try {
            file.output.write(ByteArray(10))
            fail("a discarded file took more bytes")
        } catch (_: java.io.IOException) {
        }
    }

    @Test
    fun noConsentAtAllSendsNothing() {
        rig.consent = false
        val r = engine(rig.target()).run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Cloud(CloudWhy.NOT_ALLOWED), r.end)
        assertEquals(0, rig.server.requests.size)
    }

    @Test
    fun aStopDuringALargeUploadEndsItAtOnceAndAbortsIt() {
        val v = phone.add(1, size = 30 * 1024 * 1024)
        var parts = 0
        rig.server.inject(times = 100, fault = Fault.Slow(0)) { s -> (s.method == "PUT" && s.has("uploadId")).also { if (it) { parts++; if (parts == 1) rig.stopped = true } } }
        val r = engine(rig.target()).run(listOf(v), BackupControl(stop = { rig.stopped }))
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals(0, r.failed)
        assertTrue(rig.server.uploads.isEmpty())
        assertTrue(rig.objectKeys().isEmpty())
    }

    // ----------------------------------------------------------------------------------------------------------- errors

    @Test
    fun aWrongKeyEndsTheRunBeforeAnythingIsWritten() {
        val wrong = rig.target(s3 = rig.s3(BucketCredentials("WRONGKEYID000001", "wrong" + "secretvalue")))
        val r = engine(wrong).run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Cloud(CloudWhy.WRONG_KEY), r.end)
        assertEquals(0, r.copied)
        assertTrue(rig.server.requests.none { it.method == "PUT" })
    }

    @Test
    fun aMissingBucketIsToldFromAMissingObject() {
        val other = FakeS3Server(bucket = "another-bucket")
        try {
            val noBucket = CloudRig(tmp.newFolder(), other)
            val gateway = com.markfoundry.sealedbucket.net.BucketGateway(
                com.markfoundry.sealedbucket.net.LoopbackNet.bucketPolicy("127.0.0.1", "missing-bucket", other.port), com.markfoundry.sealedbucket.net.LoopbackNet.transport(),
                { _, _ -> true }, { other.credentials }, other.region,
            )
            val target = BucketBackupTarget(S3Client(gateway, ""), noBucket.keys, noBucket.code, noBucket.index(), CloudState(null), { null }, { false }, CloudDestination("127.0.0.1", "missing-bucket", ""))
            val r = engine(target).run(listOf(phone.add(1)))
            assertEquals(BackupEnd.Cloud(CloudWhy.NO_BUCKET), r.end)
        } finally {
            other.close()
        }
        // And a missing object is simply not there: a HEAD answered 404 is "upload it".
        assertEquals(1, engine(rig.target()).run(listOf(phone.add(2))).copied)
    }

    @Test
    fun aBucketThatHoldsAnotherBackupIsRefusedAndAMissingMarkerIsNotWhatDecides() {
        val r = engine(rig.target(code = CloudCode.generate())).run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Cloud(CloudWhy.WRONG_CODE), r.end)
        assertTrue(rig.server.requests.none { it.method == "PUT" })
        // No repo.json, but the key object opens to this phone's key: it is this phone's repository, and the run goes on.
        rig.server.objects.remove("repo.json")
        assertEquals(BackupEnd.Complete, engine(rig.target()).run(listOf(phone.add(2))).end)
    }

    @Test
    fun aCapMessageOnA403IsAFullBucketNotAWrongKey() {
        val sources = (1L..3L).map { phone.add(it, size = 500) }
        rig.server.inject(times = 100, fault = Fault.Status(403, "AccessDenied", "Cannot upload files, storage cap exceeded")) { it.method == "PUT" && it.key.startsWith("t/") && it.key.length > 5 && rig.server.requests("PUT", "t/").size >= 2 }
        // One file at a time: it counts the file done before the bucket filled; with uploads at once the first may still be in flight (13.11).
        val r = engine(rig.target(uploads = 1)).run(sources)
        assertEquals(BackupEnd.Cloud(CloudWhy.FULL), r.end)
        assertEquals("the first file was done before the bucket filled", 1, r.copied)
    }

    @Test
    fun slowDownAndServerErrorsAreRetriedWithBackOffAndRetryAfterIsHonoured() {
        rig.server.inject(fault = Fault.Status(503, "SlowDown", headers = mapOf("Retry-After" to "3"))) { it.method == "PUT" && it.key.startsWith("o/") }
        rig.server.inject(2, fault = Fault.Status(500, "InternalError")) { it.method == "PUT" && it.key.startsWith("t/") }
        rig.server.inject(fault = Fault.Status(429, "TooManyRequests")) { it.method == "PUT" && it.key.startsWith("x/") }
        val r = engine(rig.target()).run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        assertEquals(0, r.failed)
        // 3 s (Retry-After), then 1 s and 2 s (500, 500), then 1 s (429): slept in slices of at most 200 ms.
        assertEquals(3000L + 1000L + 2000L + 1000L, rig.sleeps.sum())
        assertTrue(rig.sleeps.all { it <= 200 })
    }

    @Test
    fun aFileThatKeepsFailingFailsAloneAndTheRunGoesOn() {
        val a = phone.add(1, size = 300)
        val b = phone.add(2, size = 300)
        // Every upload of the file whose id this is answers 500 five times over, then the file is given up.
        rig.server.inject(times = 100, fault = Fault.Status(500, "InternalError")) { it.method == "PUT" && it.key == "o/" + rig.idOf(a) }
        val r = engine(rig.target()).run(listOf(a, b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.failed)
        assertEquals(1, r.copied)
        assertEquals(listOf("o/" + rig.idOf(b)), rig.objectKeys())
    }

    @Test
    fun threeFailuresInARowMeanTheBucketCannotBeReached() {
        val sources = (1L..6L).map { phone.add(it, size = 300) }
        rig.server.inject(times = 1000, fault = Fault.Drop) { it.method == "PUT" }
        val r = engine(rig.target()).run(sources)
        assertEquals(BackupEnd.Cloud(CloudWhy.NO_CONNECTION), r.end)
        assertEquals(0, r.copied)
    }

    @Test
    fun aRedirectEndsTheRunAsAWrongEndpointAndTheOtherHostSeesNothing() {
        val elsewhere = FakeS3Server()
        try {
            rig.server.inject(times = 100, fault = Fault.Status(307, headers = mapOf("Location" to "http://127.0.0.1:${elsewhere.port}/x"))) { true }
            val r = engine(rig.target()).run(listOf(phone.add(1)))
            assertEquals(BackupEnd.Cloud(CloudWhy.WRONG_ENDPOINT), r.end)
            assertEquals(0, elsewhere.requests.size)
        } finally {
            elsewhere.close()
        }
    }

    // ------------------------------------------------------------------------------------------------------------ index

    @Test
    fun theIndexIsStoredEveryFewFilesAndAtTheEndAndAReaderSeesAll() {
        val sources = (1L..23L).map { phone.add(it, size = 200) }
        // One file at a time: it counts segments, and entries that finish together may make one hold more than ten (13.11).
        val r = engine(rig.target(flushEvery = 10, uploads = 1)).run(sources)
        assertEquals(23, r.copied)
        assertEquals("segments at 10, 20 and the end", 3, rig.segments().size)
        assertEquals(23, rig.indexEntries().size)
        assertEquals(0L, rig.journal.length())
    }

    @Test
    fun aKilledRunsEntriesStayInTheJournalAndTheNextRunStoresThem() {
        val sources = (1L..4L).map { phone.add(it, size = 200) }
        var dropIndex = true
        rig.server.inject(times = 1000, fault = Fault.Drop) { dropIndex && it.key.startsWith("x/") }
        // The kill comes once the three files before it are committed. It halts the uploads in flight, so one that came earlier (a busy machine)
        // left fewer entries, and the next run then copied more than the one file.
        val dying = SourceReader { s ->
            if (s.mediaId != 4L) return@SourceReader phone.open(s)
            val until = System.nanoTime() + 30_000_000_000L
            while (rig.journalEntries().size < 3) {
                if (System.nanoTime() > until) throw AssertionError("the three files before the kill were not committed in 30 s: ${rig.journalEntries().size} entries")
                Thread.sleep(5)
            }
            throw SimulatedKill()
        }
        try {
            engine(rig.target(), dying).run(sources)
            fail("killed")
        } catch (_: SimulatedKill) {
        }
        assertTrue(rig.segments().isEmpty())
        assertTrue("three entries are on the phone, sealed", rig.journal.length() > 0)
        assertEquals(3, rig.journalEntries().size)
        assertFalse("and unreadable", String(rig.journal.readBytes(), Charsets.ISO_8859_1).contains("IMG_"))
        dropIndex = false
        val r = engine(rig.target()).run(sources)
        assertEquals(1, r.copied)
        assertEquals(4, rig.indexEntries().size)
        assertEquals(0L, rig.journal.length())
    }

    @Test
    fun aFileWhoseOpenThrowsOddlyIsOneFailedFileAndTheOthersAreUploaded() {
        // A media provider can answer an open with an exception that is no IOException: once for the hash, once for the upload.
        val sources = (1L..5L).map { phone.add(it, size = 2000 + it.toInt()) }
        val odd = SourceReader { s -> if (s.mediaId == 1L) throw IllegalStateException("odd") else phone.open(s) }
        val r = engine(rig.target(), odd).run(sources)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.failed)
        assertEquals("the files behind it are uploaded", 4, r.copied)
        assertEquals(4, rig.indexEntries().size)
        // The next run tries it again, and with a provider that answers it is uploaded.
        val again = engine(rig.target()).run(sources)
        assertEquals(1, again.copied)
        assertEquals(0, again.failed)
        assertEquals(5, rig.indexEntries().size)
    }

    @Test
    fun aThumbnailThatCannotBeMadeNeverFailsThePhotoAndTheEntrySaysSo() {
        val a = phone.add(1)
        val b = phone.add(2)
        val maker = ThumbnailMaker { s -> if (s.mediaId == 1L) null else throw IllegalStateException("decoder") }
        val r = engine(rig.target(thumbnails = maker)).run(listOf(a, b))
        assertEquals(2, r.copied)
        assertTrue(rig.server.objects.keys.none { it.startsWith("t/") })
        assertFalse(rig.indexEntries().any { it.thumbnail })
    }

    @Test
    fun thePrivateFolderFlagIsInTheEncryptedMetadata() {
        val a = phone.add(1, path = "Pictures/Private/")
        val b = phone.add(2)
        engine(rig.target(isPrivate = { it.relativePath.startsWith("Pictures/Private") })).run(listOf(a, b))
        assertTrue(rig.openMeta(rig.idOf(a)).privateFolder)
        assertFalse(rig.openMeta(rig.idOf(b)).privateFolder)
        assertTrue(rig.indexEntries().first { it.name == a.name }.privateFolder)
    }

    @Test
    fun theFolderPrefixIsPlainAndEverythingElseUnderItIsOpaque() {
        val pre = CloudRig(tmp.newFolder(), prefix = "phone/").also { it.writeRepo() }
        try {
            BackupEngine(pre.target(), MemoryLedger(), phone, BackupArrangement.BY_DATE, utc) { clock++ }.run(listOf(phone.add(1)))
            assertTrue(pre.server.objects.keys.all { it.startsWith("phone/") })
            assertTrue(pre.server.objects.keys.map { it.removePrefix("phone/") }.all { it == "repo.json" || it == "k" || Regex("""(o|t)/[0-9a-f]{64}|x/[0-9a-f]{32}""").matches(it) })
            assertEquals(1, pre.indexEntries().size)
        } finally {
            pre.close()
        }
    }

    @Test
    fun aFileTooBigForItsPartsIsRefusedForItsSizeAndTheOthersGoOn() {
        // 64 MiB parts x 9000 = about 562 GB: a file past that cannot be filed in 9000 parts.
        assertEquals(8 * 1024 * 1024, BucketBackupTarget.partSize(10_000_000L))
        assertEquals(8 * 1024 * 1024, BucketBackupTarget.partSize(8L * 1024 * 1024 * 9000))
        assertEquals(((100L * 1000 * 1000 * 1000 + 8999) / 9000).toInt(), BucketBackupTarget.partSize(100L * 1000 * 1000 * 1000))
        assertTrue(BucketBackupTarget.partSize(600L * 1024 * 1024 * 1024) > BucketBackupTarget.MAX_PART)
        val huge = phone.add(1, size = 100).copy(sizeBytes = 600L * 1024 * 1024 * 1024)
        val ok = phone.add(2, size = 100)
        val r = engine(rig.target()).run(listOf(huge, ok))
        assertEquals(1, r.copied)
        assertEquals(1, r.skipped)
    }

    @Test
    fun aKeyIdAndSecretNeverAppearInAnyRequestLineOrBody() {
        engine(rig.target()).run(listOf(phone.add(1, size = 800)))
        val secret = rig.server.credentials.secret
        for (r in rig.server.requests) {
            assertFalse(secret in r.path + r.query + r.headers.values.joinToString() + String(r.body, Charsets.ISO_8859_1))
        }
        assertFalse(ByteArrayInputStream(rig.journal.takeIf { it.exists() }?.readBytes() ?: ByteArray(0)).readBytes().toString(Charsets.ISO_8859_1).contains(secret))
    }
}
