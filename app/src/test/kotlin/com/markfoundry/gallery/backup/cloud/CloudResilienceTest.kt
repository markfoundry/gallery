package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.backup.BackupEnd
import com.markfoundry.gallery.backup.BackupEndings
import com.markfoundry.gallery.backup.BackupEngine
import com.markfoundry.gallery.backup.BackupMessage
import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.gallery.backup.MemoryLedger
import com.markfoundry.gallery.backup.Phone
import com.markfoundry.gallery.domain.BackupArrangement
import com.markfoundry.gallery.net.FakeS3Server
import com.markfoundry.gallery.net.FakeS3Server.Fault
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What the cloud destination does when its records and the bucket disagree, when the key object is not what the phone expects, and when
 * the phone's clock or a provider's answers are not as hoped. Everything runs the real engine and target against the signature-checking fake.
 */
class CloudResilienceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = Phone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val day = 24L * 3_600_000

    @After
    fun stop() = rig.close()

    private fun engine(target: BucketBackupTarget = rig.target()) = BackupEngine(target, ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    // ------------------------------------------------------------------------------------------------ the order of a commit

    @Test
    fun aKillBetweenTheLastByteAndTheEntryLeavesAnObjectTheNextRunFindsAgain() {
        val a = phone.add(1, size = 400)
        var headsDead = true
        // The length check after the object is complete never gets an answer: the object is stored, no entry names it, the ledger has no row.
        rig.server.inject(times = 1000, fault = Fault.Drop) { headsDead && it.method == "HEAD" && it.key == "o/" + rig.idOf(a) }
        val first = engine().run(listOf(a))
        assertEquals(1, first.failed)
        assertTrue(rig.objectKeys().contains("o/" + rig.idOf(a)))
        assertTrue("no entry before the length is known", rig.indexEntries().isEmpty())
        assertTrue(ledger.records(rig.target().id).isEmpty())
        headsDead = false
        val putsOfObjects = rig.server.requests("PUT", "o/").size
        val second = engine().run(listOf(a))
        assertEquals(1, second.alreadyThere)
        assertEquals(0, second.copied)
        assertEquals("the object is not uploaded again", putsOfObjects, rig.server.requests("PUT", "o/").size)
        assertEquals(listOf(rig.idOf(a)), rig.indexEntries().map { it.id })
    }

    @Test
    fun anObjectNoEntryNamesIsAddedBackFromItsOwnMetadataBlockEvenWhenTheFileIsGoneFromThePhone() {
        val a = phone.add(1, name = "IMG_77.jpg", size = 400)
        rig.server.inject(times = 1000, fault = Fault.Drop) { it.method == "HEAD" && it.key == "o/" + rig.idOf(a) }
        assertEquals(1, engine().run(listOf(a)).failed)
        assertTrue(rig.indexEntries().isEmpty())
        rig.server.objects.keys.removeAll { it.startsWith("t/") }
        rig.nowMs += 8 * day
        val r = engine().run(emptyList())
        assertEquals(BackupEnd.Complete, r.end)
        val e = rig.indexEntries().single()
        assertEquals("IMG_77.jpg", e.name)
        assertEquals(rig.idOf(a), e.id)
        assertEquals(400L, e.size)
        assertTrue("made again from the object's own block, and marked so: a full entry of this id beats it", e.rebuilt)
    }

    // ----------------------------------------------------------------------------------------------- a stale upload id

    private fun staleIdOfOurs() = rig.state().add("o/" + "a".repeat(64), "stale-upload-id")

    @Test
    fun aStaleUploadIdTheBucketCallsBadIsLetGoAndTheRunGoesOn() {
        staleIdOfOurs()
        rig.server.inject(times = 100, fault = Fault.Status(400, "InvalidArgument")) { it.method == "DELETE" && it.has("uploadId") }
        val r = engine().run(listOf(phone.add(1, size = 400)))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        assertTrue("the id is not kept to fail again", rig.state().all().isEmpty())
    }

    @Test
    fun aKeyThatMayNotAbortLetsTheIdGoAndIsNotToldItIsRefused() {
        staleIdOfOurs()
        rig.server.inject(times = 100, fault = Fault.Status(403, "AccessDenied")) { it.method == "DELETE" && it.has("uploadId") }
        val r = engine().run(listOf(phone.add(1, size = 400)))
        assertEquals("the key works for everything else", BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        assertTrue(rig.state().all().isEmpty())
    }

    @Test
    fun aBucketThatIsBusyKeepsTheIdForAFewRunsAndThenLetsItGo() = busyBucketKeepsTheId(503)

    @Test
    fun aRateLimitIsNotTakenForAnIdThatIsGone() = busyBucketKeepsTheId(429)

    private fun busyBucketKeepsTheId(status: Int) {
        staleIdOfOurs()
        rig.server.inject(times = 1000, fault = Fault.Status(status, "SlowDown")) { it.method == "DELETE" && it.has("uploadId") }
        val files = ArrayList<com.markfoundry.gallery.domain.BackupSource>()
        repeat(4) { n ->
            files += phone.add(n + 1L, size = 400)
            val r = engine().run(files.toList())
            assertEquals("run $n goes on though the abort failed", BackupEnd.Complete, r.end)
            assertEquals("kept for the next run (run $n)", 1, rig.state().all().size)
            assertEquals("a run copies the new file", 1, r.copied)
        }
        files += phone.add(9, size = 400)
        engine().run(files.toList())
        assertTrue("after five failed tries the id is let go", rig.state().all().isEmpty())
    }

    @Test
    fun consentWithdrawnAtTheAbortEndsTheRunAndIsNotCountedAgainstTheStaleId() {
        staleIdOfOurs()
        // The index was checked a moment ago, so the key object is the request just before the abort: consent is taken back as it is answered.
        rig.state().setReconciled(rig.nowMs, 1, emptyList(), 0)
        rig.server.onRequest = { if (it.method == "GET" && it.key == "k") rig.consent = false }
        val r = engine().run(listOf(phone.add(1, size = 400)))
        assertEquals(BackupEnd.Cloud(CloudWhy.NOT_ALLOWED), r.end)
        assertEquals("the abort was refused before it was sent", 0, rig.server.requests("DELETE").size)
        assertEquals("the id waits, with no failed try against it", "stale-upload-id", rig.state().all().single().second)
        assertFalse(rig.stateFile.readText().contains("stale-upload-id 1"))
    }

    @Test
    fun anUploadListThatCannotBeReadDoesNotStopTheRun() {
        rig.server.inject(times = 100, fault = Fault.Status(501, "NotImplemented")) { it.method == "GET" && it.has("uploads") }
        val r = engine().run(listOf(phone.add(1, size = 400)))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
    }

    // ------------------------------------------------------------------------------------------------------------ loss

    @Test
    fun anEntryWhoseObjectIsGoneIsUploadedAgainWhileTheFileIsStillOnThePhone() {
        val a = phone.add(1, size = 400)
        val b = phone.add(2, size = 400)
        assertEquals(2, engine().run(listOf(a, b)).copied)
        rig.server.objects.remove("o/" + rig.idOf(a))
        rig.nowMs += 8 * day
        val r = engine().run(listOf(a, b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        assertEquals("nothing is missing any more", 0, r.lost)
        assertArrayEquals(phone.content(1), rig.openOriginal(rig.idOf(a)))
        assertNull(BackupMessages.finish(r, ""))
        assertTrue("the repair is written down: the phone no longer holds the id as lost", rig.state().lostIds().isEmpty())
        assertEquals("and it stays put on the next run", 0, engine().run(listOf(a, b)).lost)
    }

    @Test
    fun anEntryWhoseObjectIsGoneAndWhoseFileIsGoneTooIsAReportedLossEveryRunUntilACheckSaysOtherwise() {
        val a = phone.add(1, size = 400)
        val b = phone.add(2, size = 400)
        engine().run(listOf(a, b))
        rig.server.objects.remove("o/" + rig.idOf(a))
        rig.nowMs += 8 * day
        val r = engine().run(listOf(b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.lost)
        val words = BackupMessages.finish(r, "")!!
        assertEquals(BackupMessage.Tone.WARNING, words.tone)
        assertTrue(words.title, "missing" in words.title)
        // Days before the next check the run still says so: the loss is kept on the phone, not found once and forgotten.
        rig.nowMs += day
        assertEquals(1, engine().run(listOf(b)).lost)
        // The file comes back on the phone (restored from somewhere): the next run copies it and the loss is gone.
        val back = engine().run(listOf(a, b))
        assertEquals(1, back.copied)
        assertEquals(0, back.lost)
    }

    @Test
    fun aLedgerFromAnOlderRepositoryDoesNotMakeANewOneSkipEveryFile() {
        val sources = (1L..3L).map { phone.add(it, size = 300) }
        assertEquals(3, engine().run(sources).copied)
        // The bucket's objects and index are gone and a new repository was made in the same place (same host, bucket and folder, so the
        // same ledger rows), on a phone whose state and journal were cleared by the setup.
        rig.server.objects.clear()
        rig.writeRepo()
        rig.stateFile.delete()
        rig.journal.delete()
        val r = engine().run(sources)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals("every file is uploaded again, none is skipped as backed up", 3, r.copied)
        assertArrayEquals(phone.content(2), rig.openOriginal(rig.idOf(sources[1])))
        assertEquals(3, rig.indexEntries().size)
    }

    @Test
    fun aLedgerRowWhoseObjectIsMissingOrTheWrongLengthIsQueuedAgainEvenWhenNoIndexEntryNamesIt() {
        val sources = (1L..3L).map { phone.add(it, size = 300) }
        engine().run(sources)
        // The whole index is gone (and the phone's journal and state), the first object is cut short and the second one is gone.
        rig.segments().forEach { rig.server.objects.remove(it) }
        rig.journal.delete()
        rig.stateFile.delete()
        val a = "o/" + rig.idOf(sources[0])
        rig.server.objects[a] = FakeS3Server.Stored(rig.server.objects.getValue(a).bytes.copyOf(100), emptyMap())
        rig.server.objects.remove("o/" + rig.idOf(sources[1]))
        val r = engine().run(sources)
        assertEquals("the cut one and the missing one are written again, the good one is not", 2, r.copied)
        assertEquals(0, r.lost)
        assertArrayEquals(phone.content(1), rig.openOriginal(rig.idOf(sources[0])))
        assertArrayEquals(phone.content(2), rig.openOriginal(rig.idOf(sources[1])))
        assertEquals("the good object is named in the list again", 3, rig.indexEntries().size)
    }

    @Test
    fun withoutAListOfObjectsTheLedgerIsStillBelievedBetweenChecks() {
        val sources = (1L..2L).map { phone.add(it, size = 300) }
        engine().run(sources)
        rig.server.objects.remove("o/" + rig.idOf(sources[0]))
        // Not due for a check yet: nothing asks the bucket about each file (a request per file would cost more than the copy).
        rig.nowMs += day
        val before = rig.server.requests.size
        val r = engine().run(sources)
        assertEquals(0, r.copied)
        assertTrue(rig.server.requests.drop(before).none { it.method == "HEAD" || it.key.startsWith("o/") })
    }

    @Test
    fun aRunThatEndsBeforeItLooksNeitherForgetsARecordedLossNorSaysNothingIsLost() {
        val a = phone.add(1, size = 400)
        val b = phone.add(2, size = 400)
        engine().run(listOf(a, b))
        rig.server.objects.remove("o/" + rig.idOf(a))
        rig.nowMs += 8 * day
        assertEquals(1, engine().run(listOf(b)).lost)
        // Stopped before the first file, so before the bucket was looked at.
        val stopped = engine().run(listOf(b), com.markfoundry.gallery.backup.BackupControl(stop = { true }))
        assertEquals(BackupEnd.Stopped, stopped.end)
        assertEquals("the loss is still said", 1, stopped.lost)
        assertEquals("and still written down", 1, rig.state().lostIds().size)
        // On hold (a Vault import is open): the same.
        val held = engine().run(listOf(b), com.markfoundry.gallery.backup.BackupControl(hold = { true }))
        assertEquals(BackupEnd.VaultImportOpen, held.end)
        assertEquals(1, held.lost)
        assertEquals("the next run that looks still reports it", 1, engine().run(listOf(b)).lost)
    }

    @Test
    fun anObjectOfTheWrongLengthIsLostToo() {
        val a = phone.add(1, size = 400)
        engine().run(listOf(a))
        val key = "o/" + rig.idOf(a)
        rig.server.objects[key] = FakeS3Server.Stored(rig.server.objects.getValue(key).bytes.copyOf(500), emptyMap())
        rig.nowMs += 8 * day
        val r = engine().run(emptyList())
        assertEquals(1, r.lost)
    }

    @Test
    fun aSegmentThatIsGoneShowsAsAGapAndOneThatDoesNotOpenIsCountedAndTheFilesAreStillFound() {
        val sources = (1L..4L).map { phone.add(it, size = 300) }
        // One file at a time: it counts on one entry per segment, and entries that finish together may share one (13.11).
        engine(rig.target(flushEvery = 1, uploads = 1)).run(sources)
        val numbers = rig.segments().associateBy { seqOf(it) }
        assertEquals(setOf(1, 2, 3, 4), numbers.keys)
        // Take away the segment with number 2: its entry is rebuilt from the object's metadata block, but a gap is a loss of the list.
        rig.server.objects.remove(numbers.getValue(2))
        // And ruin another one.
        rig.server.objects[numbers.getValue(3)] = FakeS3Server.Stored(ByteArray(80), emptyMap())
        rig.nowMs += 8 * day
        val read = rig.index().read()
        assertEquals("2 is gone, and 3 cannot be read so its number is not seen either", listOf(2, 3), read.gaps)
        assertEquals(1, read.unreadable)
        assertEquals(4, read.maxSeq)
        val r = engine().run(sources)
        assertEquals("no file is missing, only the list has a hole", 0, r.lost)
        assertEquals(2, r.damaged)
        // A run that ends before it looks still says so.
        assertEquals(2, engine().run(sources, com.markfoundry.gallery.backup.BackupControl(stop = { true })).damaged)
        assertEquals("every file is in the list again", 4, rig.indexEntries().size)
        assertEquals(0, r.copied)
    }

    @Test
    fun moreObjectsThanOneCheckAdoptsLeaveTheCheckNotDoneAndTheNextRunAdoptsTheRest() {
        val sources = (1L..3L).map { phone.add(it, size = 300) }
        engine().run(sources)
        // Every segment is gone and so is the journal: the three objects are named by nothing.
        rig.server.objects.keys.removeAll { it.startsWith("x/") }
        rig.journal.delete()
        val before = rig.state().reconciledAtMs()
        rig.nowMs += 8 * day
        engine(rig.target(adoptAtMost = 2)).run(emptyList())
        assertEquals("two of three adopted", 2, rig.indexEntries().size)
        assertEquals("the check is not marked done: it is due again at the next run", before, rig.state().reconciledAtMs())
        engine(rig.target(adoptAtMost = 2)).run(emptyList())
        assertEquals("the next run adopts the one that is left", 3, rig.indexEntries().map { it.id }.toSet().size)
        assertEquals("and now it is done", rig.nowMs, rig.state().reconciledAtMs())
    }

    @Test
    fun aCheckThatAdoptedExactlyAsManyAsItMayIsDone() {
        val sources = (1L..2L).map { phone.add(it, size = 300) }
        engine().run(sources)
        rig.server.objects.keys.removeAll { it.startsWith("x/") }
        rig.journal.delete()
        rig.nowMs += 8 * day
        engine(rig.target(adoptAtMost = 2)).run(emptyList())
        assertEquals(2, rig.indexEntries().size)
        assertEquals("nothing is left to adopt: the weekly pause starts", rig.nowMs, rig.state().reconciledAtMs())
    }

    private fun seqOf(segmentKey: String): Int {
        val read = CloudEntry.parseSegment(CloudSeal.open(rig.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(segmentKey.removePrefix("x/"))!!, rig.server.objects.getValue(segmentKey).bytes))
        return read!!.seq
    }

    @Test
    fun aNewPhoneContinuesTheSegmentNumbersOfTheBucketAndNeverStartsFromOne() {
        val sources = (1L..3L).map { phone.add(it, size = 300) }
        // One file at a time: it counts on one entry per segment, and entries that finish together may share one (13.11).
        engine(rig.target(flushEvery = 1, uploads = 1)).run(sources)
        // The phone lost its state file (a reinstall, a new phone with the same key and code).
        rig.stateFile.delete()
        rig.journal.delete()
        val later = phone.add(9, size = 300)
        engine(rig.target(flushEvery = 1)).run(sources + later)
        val read = rig.index().read()
        assertEquals(emptyList<Int>(), read.gaps)
        assertEquals(0, read.unreadable)
        val seqs = rig.segments().map { seqOf(it) }
        assertEquals("every number once", seqs.size, seqs.toSet().size)
        assertEquals(4, read.maxSeq)
    }

    @Test
    fun aPhoneThatCouldNotCheckTheBucketStillNumbersItsSegmentsFromTheBucketsOwn() {
        val sources = (1L..3L).map { phone.add(it, size = 300) }
        // One file at a time: it counts on one entry per segment, and entries that finish together may share one (13.11).
        engine(rig.target(flushEvery = 1, uploads = 1)).run(sources)
        rig.stateFile.delete()
        rig.journal.delete()
        // The listing of the objects fails, so the check is skipped: the segments are still read before one is written.
        rig.server.inject(times = 1000, fault = Fault.Drop) { it.method == "GET" && it.has("list-type") && "o%2F" in it.query }
        engine(rig.target(flushEvery = 1)).run(sources + phone.add(9, size = 300))
        val seqs = rig.segments().map { seqOf(it) }
        assertEquals("every number once", seqs.size, seqs.toSet().size)
        assertEquals(listOf(1, 2, 3, 4), seqs.sorted())
    }

    @Test
    fun theCheckIsMadeEveryFewDaysAndNotEveryRunAndAnOfflineCheckDoesNotEndTheRun() {
        // Counts the listings of the run's own session: the list that "Skip files already backed up" reads lists `x/` once more (13.14), so it is off.
        fun engine() = engine(rig.target(contents = null))
        val a = phone.add(1, size = 300)
        engine().run(listOf(a))
        fun lists() = rig.server.requests("GET").count { it.has("list-type") }
        assertEquals("the first run listed the folder at its start, then the objects, the thumbnails and the segments", 4, lists())
        val checked = rig.state().reconciledAtMs()
        engine().run(listOf(a))
        assertEquals("a second run the same day lists nothing", 4, lists())
        // Offline for the listings after the week is over: the run goes on, and the check is tried again next time.
        rig.nowMs += 8 * day
        var offline = true
        // (Only the listings of the check: the first request of the run, a listing of the whole folder, still gets through.)
        rig.server.inject(times = 1000, fault = Fault.Drop) { offline && it.method == "GET" && it.has("list-type") && it.param("prefix").orEmpty().isNotEmpty() }
        val b = phone.add(2, size = 300)
        val r = engine().run(listOf(a, b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        assertEquals("not done, so not marked as done", checked, rig.state().reconciledAtMs())
        offline = false
        engine().run(listOf(a, b))
        assertEquals(rig.nowMs, rig.state().reconciledAtMs())
    }

    @Test
    fun aBucketThatCannotBeAskedAtTheStartEndsTheRunAsNoConnectionAndAStopIsAStop() {
        val a = phone.add(1, size = 300)
        rig.server.inject(times = 1000, fault = Fault.Drop) { it.method == "GET" && it.has("list-type") }
        assertEquals(BackupEnd.Cloud(CloudWhy.NO_CONNECTION), engine().run(listOf(a)).end)
        rig.stopped = true
        assertEquals("a stop asked while the bucket is looked at", BackupEnd.Stopped, engine().run(listOf(a)).end)
    }

    // ------------------------------------------------------------------------------------------- the key object and the repo

    @Test
    fun aKeyObjectThatOpensToAnotherMasterKeyEndsTheRunBeforeAnythingIsWritten() {
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, CloudRepo.newMaster()), emptyMap())
        val r = engine().run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Cloud(CloudWhy.WRONG_CODE), r.end)
        assertTrue(rig.server.requests.none { it.method == "PUT" })
    }

    @Test
    fun aBucketOfSomeoneElseIsRefusedBeforeItsIndexOrItsObjectsAreRead() {
        // Someone else's repository: a key object that opens to another master, with objects and segments this phone's key cannot open.
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, CloudRepo.newMaster()), emptyMap())
        repeat(30) { rig.server.objects["o/" + "%064x".format(it)] = FakeS3Server.Stored(ByteArray(3000) { b -> b.toByte() }, emptyMap()) }
        repeat(5) { rig.server.objects["x/" + "%032x".format(it)] = FakeS3Server.Stored(ByteArray(500) { b -> b.toByte() }, emptyMap()) }
        val r = engine().run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Cloud(CloudWhy.WRONG_CODE), r.end)
        val touched = rig.server.requests.filter { it.key.startsWith("o/") || it.key.startsWith("x/") || it.param("prefix")?.let { p -> p.startsWith("o") || p.startsWith("x") } == true }
        assertTrue("nothing of the bucket's objects or index was listed or read: $touched", touched.isEmpty())
        assertTrue("it cost the listing of one key, repo.json and the key object", rig.server.requests.size <= 3)
    }

    @Test
    fun aKeyObjectFarOverTheSizeOfOneIsRefusedInItsOwnWordsAtOnceAndNotAskedForAgain() {
        rig.server.objects["k"] = FakeS3Server.Stored(ByteArray(10_000), emptyMap())
        val r = engine().run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Cloud(CloudWhy.BAD_REPOSITORY), r.end)
        assertEquals("one read of it, no retries: a bucket that answered is not a bucket that could not be reached", 1, rig.server.requests("GET", "k").size)
        assertTrue("nothing was written", rig.server.requests.none { it.method == "PUT" || it.method == "POST" || it.method == "DELETE" })
        assertEquals("not the words of a connection that failed", "This folder holds something else", BackupMessages.cloud(CloudWhy.BAD_REPOSITORY, r).title)
    }

    @Test
    fun aRepositoryRefusedForItsKeyObjectBeingFarTooBigIsLeftAsFoundEvenByTheIndexInTheJournal() {
        rig.index().add(CloudEntry(CloudKeys.hex(rig.keys.id("k1", 1, 1)), "IMG_1.jpg", "DCIM/", "image/jpeg", 100, 1, 1, 10, 10, false, null, true, 1))
        rig.server.objects["k"] = FakeS3Server.Stored(ByteArray(10_000), emptyMap())
        assertEquals(BackupEnd.Cloud(CloudWhy.BAD_REPOSITORY), engine().run(listOf(phone.add(1))).end)
        assertTrue("nothing at all was written: ${rig.server.requests}", rig.server.requests.none { it.method == "PUT" || it.method == "POST" || it.method == "DELETE" })
        assertEquals("the entry waits in the journal", 1, rig.index().pendingCount())
    }

    @Test
    fun aMarkerFarOverTheSizeOfOneIsADamagedMarkerAndIsWrittenAgainOnceTheKeyObjectOpens() {
        rig.server.objects["repo.json"] = FakeS3Server.Stored(ByteArray(10_000) { '{'.code.toByte() }, emptyMap())
        val r = engine().run(listOf(phone.add(1, size = 300)))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        assertTrue("the marker is ours again: ${rig.objectBytes("repo.json").size} bytes", CloudRepo.parseRepo(rig.objectBytes("repo.json"))?.isFor(rig.code) == true)
    }

    @Test
    fun aSecureConnectionThatFailsOnACertificatesDatesEndsTheRunAsTheClockOnceAndNeverAsNoConnection() {
        var sends = 0
        val transport = object : com.markfoundry.gallery.net.BucketTransport {
            override fun send(request: com.markfoundry.gallery.net.BucketRequest): com.markfoundry.gallery.net.HttpResponse {
                sends++
                throw com.markfoundry.gallery.net.NetError.CertificateDates(javax.net.ssl.SSLHandshakeException("handshake failed"))
            }
        }
        val creds = rig.server.credentials
        val gateway = com.markfoundry.gallery.net.BucketGateway(com.markfoundry.gallery.net.BucketPolicy.forLocalTests("127.0.0.1", rig.server.bucket, rig.server.port), transport, { _, _ -> true }, { creds }, rig.server.region)
        val r = engine(rig.target(s3 = S3Client(gateway, "", sleep = {}))).run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Cloud(CloudWhy.CLOCK), r.end)
        assertEquals("one request: nothing about a wrong date is cured by asking again", 1, sends)
    }

    @Test
    fun theRepositoryIsLookedAtOnceARunEvenWhenTheIndexCheckAndTheUploadsBothNeedIt() {
        // A first run reads the index (due) and then uploads: both need the repository to be this phone's, and it is asked once. The list that
        // "Skip files already backed up" reads has a session of its own, which asks once more (13.14), so it is off here.
        val r = engine(rig.target(contents = null)).run(listOf(phone.add(1, size = 400)))
        assertEquals(1, r.copied)
        assertEquals(1, rig.server.requests("GET", "repo.json").size)
        assertEquals(1, rig.server.requests("GET", "k").size)
    }

    @Test
    fun aRunThatNeverLookedAtTheBucketDoesNotWriteTheWaitingIndexEntriesIntoIt() {
        // Nothing to copy and the index was checked a moment ago: no request of the run is a look at the repository, and it is now of a newer format.
        rig.index().add(CloudEntry(CloudKeys.hex(rig.keys.id("k1", 1, 1)), "IMG_1.jpg", "DCIM/", "image/jpeg", 100, 1, 1, 10, 10, false, null, true, 1))
        rig.state().setReconciled(rig.nowMs, 1, emptyList(), 0)
        rig.server.objects["repo.json"] = FakeS3Server.Stored("""{"gcb":2,"check":"x"}""".toByteArray(), emptyMap())
        val r = engine().run(emptyList())
        assertEquals(BackupEnd.Complete, r.end)
        assertTrue("not a single write into a bucket nobody looked at: ${rig.server.requests}", rig.server.requests.none { it.method == "PUT" || it.method == "POST" || it.method == "DELETE" })
        assertEquals("the entry waits for the next run's preflight", 1, rig.index().pendingCount())
    }

    @Test
    fun aRefusedRepositoryIsNotWrittenToEvenByTheIndexThatWaitsInTheJournal() {
        // An entry is waiting in the journal for this very bucket (an earlier run was cut short), and the bucket is now of a newer format.
        rig.index().add(CloudEntry(CloudKeys.hex(rig.keys.id("k1", 1, 1)), "IMG_1.jpg", "DCIM/", "image/jpeg", 100, 1, 1, 10, 10, false, null, true, 1))
        rig.server.objects["repo.json"] = FakeS3Server.Stored("""{"gcb":2,"check":"x"}""".toByteArray(), emptyMap())
        val r = engine().run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Cloud(CloudWhy.NEWER_FORMAT), r.end)
        assertTrue("nothing at all was written, the index segment too", rig.server.requests.none { it.method == "PUT" || it.method == "POST" || it.method == "DELETE" })
        assertEquals("the entry waits in the journal for a version that can use it", 1, rig.index().pendingCount())
        // The same goes for a key object that is someone else's.
        rig.server.objects["repo.json"] = FakeS3Server.Stored(CloudRepo.repoJson(rig.code), emptyMap())
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, CloudRepo.newMaster()), emptyMap())
        assertEquals(BackupEnd.Cloud(CloudWhy.WRONG_CODE), engine().run(listOf(phone.add(2))).end)
        assertTrue(rig.server.requests.none { it.method == "PUT" })
        assertEquals(1, rig.index().pendingCount())
    }

    @Test
    fun aKeyObjectThatDoesNotOpenAtAllEndsTheRunToo() {
        val bytes = rig.objectBytes("k").also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        rig.server.objects["k"] = FakeS3Server.Stored(bytes, emptyMap())
        assertEquals(BackupEnd.Cloud(CloudWhy.WRONG_CODE), engine().run(listOf(phone.add(1))).end)
        assertTrue(rig.server.requests.none { it.method == "PUT" })
    }

    @Test
    fun aStoredMasterOfZerosAndAKeyObjectThatWrapsZerosUploadNothingAndNameTheKey() {
        // A phone that ran the first build: the key object wraps 32 zero bytes and so does the phone's copy, so "they are equal".
        val zeros = CloudKeys(ByteArray(32))
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, ByteArray(32)), emptyMap())
        val a = phone.add(1, size = 300)
        val r = engine(rig.target(keys = zeros)).run(listOf(a))
        assertEquals(BackupEnd.Cloud(CloudWhy.NO_SECRETS), r.end)
        assertEquals(0, r.copied)
        assertTrue("nothing was written: ${rig.server.requests}", rig.server.requests.none { it.method == "PUT" || it.method == "POST" || it.method == "DELETE" })
        assertTrue(rig.server.requests.none { it.key.startsWith("o/") || it.key.startsWith("x/") })
        assertTrue("no file counts as backed up", ledger.records(rig.target(keys = zeros).id).isEmpty())
    }

    @Test
    fun aStoredMasterOfZerosDoesNotWriteAKeyObjectAroundZerosWhenTheOneInTheBucketIsGone() {
        rig.server.objects.remove("k")
        val r = engine(rig.target(keys = CloudKeys(ByteArray(32)))).run(listOf(phone.add(1, size = 300)))
        assertEquals(BackupEnd.Cloud(CloudWhy.NO_SECRETS), r.end)
        assertFalse("no key object wrapping zeros was written", rig.server.objects.containsKey("k"))
    }

    @Test
    fun theBucketKeepsTheCountOfRunsThatCouldNotReachItAcrossRestartsAndAFileCopiedStartsItAgain() {
        val a = phone.add(1, size = 300)
        var down = true
        rig.server.inject(times = 100_000, fault = Fault.Drop) { down && it.method == "GET" && it.has("list-type") }
        fun dropped(): Int {
            val target = rig.target()
            val r = engine(target).run(listOf(a))
            assertEquals(BackupEnd.Cloud(CloudWhy.NO_CONNECTION), r.end)
            return target.noteEnd(r)
        }
        assertEquals(1, dropped())
        assertEquals("a restart (a new target, the state read from its file) goes on counting", 2, dropped())
        assertEquals(3, dropped())
        assertEquals("the file kept it", 3, rig.state().unreachableRuns())
        down = false
        val target = rig.target()
        val ok = engine(target).run(listOf(a))
        assertEquals(1, ok.copied)
        assertEquals("a run that copied a file ends the series", 0, target.noteEnd(ok))
        assertEquals(0, rig.state().unreachableRuns())
    }

    @Test
    fun afterTheSixRetriesAreUsedAndTheMessageShownTheNextPressStartsANewSeries() {
        val a = phone.add(1, size = 300)
        rig.server.inject(times = 100_000, fault = Fault.Drop) { it.method == "GET" && it.has("list-type") }
        val minutes = ArrayList<Long?>()
        repeat(BackupEndings.CLOUD_RETRIES + 2) {
            val target = rig.target()
            val r = engine(target).run(listOf(a))
            minutes.add(BackupEndings.cloudRetryMinutes(r, target.noteEnd(r)))
        }
        assertEquals(
            "six waits, the message, and then a first run again with its short wait",
            BackupEndings.CLOUD_RETRY_MINUTES + listOf(null, BackupEndings.CLOUD_RETRY_MINUTES.first()), minutes,
        )
        assertEquals("what the file kept is the count of the new series", 1, rig.state().unreachableRuns())
    }

    @Test
    fun aFolderThatWasWipedIsCheckedInTheSameRunNotAWeekLater() {
        val a = phone.add(1, size = 300)
        assertEquals(1, engine().run(listOf(a)).copied)
        assertTrue("the index was checked a moment ago", rig.state().reconciledAtMs() > 0)
        // The folder is emptied in the provider's own page: k, repo.json, the object, the index, all gone. A new photo makes the next run look at the bucket.
        rig.server.objects.clear()
        val b = phone.add(2, size = 300)
        var due = -1L
        // The check is due before the key object is written, not after: a run killed in between must leave it due.
        rig.server.onRequest = { if (it.method == "PUT" && it.key == "k") due = rig.state().reconciledAtMs() }
        val totals = ArrayList<Long>()
        val r = engine().run(listOf(a, b), com.markfoundry.gallery.backup.BackupControl(progress = { totals += it.bytesTotal }))
        assertEquals("due when the key object was written", 0L, due)
        assertEquals("the bytes the run needs count the file that came back too", setOf(600L), totals.toSet())
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals("the new file and the one the ledger called backed up (it is not there any more): both in this run", 2, r.copied)
        assertTrue(rig.server.objects.containsKey("o/" + rig.idOf(a)) && rig.server.objects.containsKey("o/" + rig.idOf(b)))
        assertArrayEquals(rig.master, CloudRepo.unwrapMaster(rig.code, rig.objectBytes("k")))
        assertEquals(setOf(rig.idOf(a), rig.idOf(b)), rig.indexEntries().map { it.id }.toSet())
    }

    @Test
    fun aWipedFolderNumbersItsNewIndexFromOneSoTheListIsNotCalledIncompleteForEver() {
        val files = (1L..3L).map { phone.add(it, size = 300) }
        // One file at a time: it counts on one entry per segment, and entries that finish together may share one (13.11).
        engine(rig.target(flushEvery = 1, uploads = 1)).run(files)
        assertTrue("segments 1 to 3 are written: the next one is 4 or later", rig.state().nextSeq() >= 4)
        rig.server.objects.clear()
        val d = phone.add(4, size = 300)
        assertEquals(4, engine(rig.target(flushEvery = 1)).run(files + d).copied)
        val read = rig.index().read()
        assertEquals("the new segments are numbered from 1", 1, (1..read.maxSeq).first { it !in read.gaps })
        assertTrue("no number is missing: ${read.gaps}", read.gaps.isEmpty())
        // The weekly check on a later day says nothing is wrong with the list.
        rig.nowMs += 8 * day
        val later = rig.target()
        engine(later).run(emptyList())
        assertEquals(0, later.damagedCount())
    }

    @Test
    fun aFolderWhoseSegmentsAndObjectsWereDeletedButNotItsKeyObjectNumbersItsNewIndexFromOneToo() {
        val files = (1L..3L).map { phone.add(it, size = 300) }
        // One file at a time: it counts on one entry per segment, and entries that finish together may share one (13.11).
        engine(rig.target(flushEvery = 1, uploads = 1)).run(files)
        assertTrue("segments 1 to 3 are written: the next one is 4 or later", rig.state().nextSeq() >= 4)
        // Only o/, t/ and x/ are deleted: the key object and the marker stay, so nothing tells the phone the folder was emptied but the list of segments itself.
        rig.server.objects.keys.removeAll { it.startsWith("o/") || it.startsWith("t/") || it.startsWith("x/") }
        assertTrue(rig.server.objects.containsKey("k"))
        val d = phone.add(4, size = 300)
        assertEquals(1, engine(rig.target(flushEvery = 1)).run(files + d).copied)
        val read = rig.index().read()
        assertEquals("the new segment is number 1", 1, read.maxSeq)
        assertTrue("no number is missing: ${read.gaps}", read.gaps.isEmpty())
        assertEquals(listOf(rig.idOf(d)), read.entries.map { it.id })
        // A folder that still holds a segment goes on from its own numbers: nothing is restarted for it.
        val e = phone.add(5, size = 300)
        assertEquals(1, engine(rig.target(flushEvery = 1)).run(files + d + e).copied)
        assertEquals(listOf(1, 2), rig.index().read().let { r -> (1..r.maxSeq).filter { it !in r.gaps } })
    }

    @Test
    fun restartingTheSequenceForgetsTheNumberTheDamageAndTheCursorButNotWhatWasLost() {
        val state = rig.state()
        state.setReconciled(1_000, 12, listOf("a".repeat(64)), 3, done = false, adoptedUpTo = "b".repeat(64))
        assertEquals(12, state.nextSeq())
        assertTrue(state.seqKnown())
        state.restartSequence()
        assertEquals(1, state.nextSeq())
        assertFalse("the number is worked out from the bucket again before a segment is written", state.seqKnown())
        assertEquals(0, state.damagedSegments())
        assertEquals("", state.adoptedUpTo())
        assertEquals("what is lost stays until a check says otherwise", setOf("a".repeat(64)), state.lostIds())
        // It survives a restart of the app.
        val again = rig.state()
        assertEquals(1, again.nextSeq())
        assertFalse(again.seqKnown())
    }

    @Test
    fun aStateFileThatOnlyHoldsAnUploadIdDoesNotClaimToKnowTheNextSegmentNumber() {
        rig.state().add("o/" + "a".repeat(64), "upload-id")
        assertFalse("a number nobody worked out from the bucket is not believed after a restart", rig.state().seqKnown())
    }

    @Test
    fun aKeyObjectThatWasOnlyDeletedKeepsTheNumberingOfTheSegmentsThatAreStillThere() {
        val files = (1L..3L).map { phone.add(it, size = 300) }
        engine(rig.target(flushEvery = 1)).run(files)
        val before = rig.index().read().maxSeq
        rig.server.objects.remove("k")
        engine(rig.target(flushEvery = 1)).run(files + phone.add(4, size = 300))
        val read = rig.index().read()
        assertEquals("the new segment goes after the last one that is there", before + 1, read.maxSeq)
        assertTrue(read.gaps.isEmpty())
        assertEquals(0, read.duplicateSeqs)
    }

    @Test
    fun aCheckThatLeftAlienObjectsAloneGoesOnAfterThemAndIsDoneInsteadOfReadingThemAgainForEver() {
        val a = phone.add(1, size = 300)
        engine().run(listOf(a))
        // The folder holds three objects of someone else's under o/ (they sort before ours), and no segment names ours any more.
        rig.server.objects.keys.removeAll { it.startsWith("x/") }
        rig.journal.delete()
        for (n in 1..3) rig.server.objects["o/" + "0".repeat(62) + "0$n"] = com.markfoundry.gallery.net.FakeS3Server.Stored(ByteArray(100_000), emptyMap())
        val checkedBefore = rig.state().reconciledAtMs()
        rig.nowMs += 8 * day
        val aliens = (1..3).map { "o/" + "0".repeat(62) + "0$it" }
        engine(rig.target(adoptAtMost = 2)).run(emptyList())
        assertTrue("two objects were looked at and none was ours", rig.indexEntries().isEmpty())
        assertEquals("the check is not done: an object it did not reach is left", checkedBefore, rig.state().reconciledAtMs())
        engine(rig.target(adoptAtMost = 2)).run(emptyList())
        assertEquals("the next check goes on after the two it left alone and reaches ours", listOf(rig.idOf(a)), rig.indexEntries().map { it.id })
        assertEquals("and it is done now, though the alien objects are still there", rig.nowMs, rig.state().reconciledAtMs())
        for (key in aliens.take(2)) assertEquals("an object left alone is not read again: $key", 1, rig.server.requests("GET").count { it.key == key })
        val reads = rig.server.requests("GET").size
        rig.nowMs += day
        engine(rig.target(adoptAtMost = 2)).run(emptyList())
        assertEquals("a check that is done is not made again the next day", reads, rig.server.requests("GET").size)
    }

    @Test
    fun aWipedFolderMakesTheCheckDueEvenWhenTheRunIsCutBeforeItsPlan() {
        rig.state().setReconciled(rig.nowMs, 1, emptyList(), 0)
        rig.server.objects.remove("k")
        val target = rig.target()
        target.preflight()
        assertTrue("the engine is told to plan again", target.needsReplan())
        assertEquals("due now: a run killed here leaves the next one to check", 0L, rig.state().reconciledAtMs())
        target.prepare(5)
        assertFalse("planned from the bucket's own list now", target.needsReplan())
        assertEquals(rig.nowMs, rig.state().reconciledAtMs())
    }

    @Test
    fun aFolderThatKeepsItsKeyObjectIsNotReplannedAndAnEmptyRunMakesNoRequest() {
        rig.state().setReconciled(rig.nowMs, 1, emptyList(), 0)
        val target = rig.target()
        target.preflight()
        assertFalse(target.needsReplan())
        assertEquals(rig.nowMs, rig.state().reconciledAtMs())
        val before = rig.server.requests.size
        engine(rig.target()).run(emptyList())
        assertEquals("nothing to copy and nothing due: no request at all", before, rig.server.requests.size)
    }

    @Test
    fun aFileFoundAgainOnThePhoneGetsAFullEntryOverTheOneMadeFromItsBlock() {
        val a = phone.add(1, name = "IMG_55.jpg", size = 300)
        assertEquals(1, engine().run(listOf(a)).copied)
        // The index is left with only an entry made again from the object's own block (a cut name), as after a lost segment and a reconcile.
        val full = rig.indexEntries().single()
        rig.segments().forEach { rig.server.objects.remove(it) }
        rig.journal.delete()
        val cut = full.copy(name = "IMG_", folder = "", rebuilt = true, sha256 = null)
        rig.index().apply { add(cut); flush() }
        assertEquals("IMG_", rig.indexEntries().single().name)
        // A phone with no ledger rows and the file still on it: the reconcile (due again) reads the cut entry, and the file is written down in full.
        rig.nowMs += 8 * day
        val fresh = BackupEngine(rig.target(), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }
        assertEquals(1, fresh.run(listOf(a)).alreadyThere)
        val merged = rig.indexEntries().single()
        assertEquals("IMG_55.jpg", merged.name)
        assertFalse(merged.rebuilt)
        assertEquals(full.id, merged.id)
    }

    @Test
    fun anObjectTooShortToHoldAHeaderAndABlockIsLeftAloneWithoutAReadAndAServerThatIgnoresRangeIsNotReadFrom() {
        rig.server.objects["o/" + "ab".repeat(32)] = FakeS3Server.Stored(ByteArray(0), emptyMap())
        rig.server.objects["o/" + "cd".repeat(32)] = FakeS3Server.Stored(ByteArray(300), emptyMap())
        val r = engine().run(emptyList())
        assertEquals(BackupEnd.Complete, r.end)
        assertTrue("no ranged read of an object shorter than a header and a block", rig.server.requests("GET").none { it.key.startsWith("o/") })
        assertTrue(rig.indexEntries().isEmpty())
    }

    @Test
    fun aKeyObjectThatWentMissingIsWrittenAgainFromThePhonesOwnKeyAndReadBack() {
        rig.server.objects.remove("k")
        val r = engine().run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        assertArrayEquals(rig.master, CloudRepo.unwrapMaster(rig.code, rig.objectBytes("k")))
        assertTrue("it was read back before the first upload", rig.server.requests.indexOfFirst { it.method == "PUT" && it.key == "k" } < rig.server.requests.indexOfFirst { it.method == "PUT" && it.key.startsWith("o/") })
    }

    @Test
    fun aRepositoryOfANewerFormatIsRefusedAndNothingIsChanged() {
        rig.server.objects["repo.json"] = FakeS3Server.Stored("""{"gcb":2,"check":"${CloudRepo.check(rig.code)}","future":true}""".toByteArray(), emptyMap())
        val r = engine().run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Cloud(CloudWhy.NEWER_FORMAT), r.end)
        assertTrue(rig.server.requests.none { it.method == "PUT" })
    }

    @Test
    fun aRepoJsonWhoseCheckDoesNotMatchNeverBlocksABackupWhoseKeyObjectOpens() {
        for (text in listOf("""{"gcb":1,"check":"tampered"}""", """{"gcb":1}""", "not json at all")) {
            rig.server.objects["repo.json"] = FakeS3Server.Stored(text.toByteArray(), emptyMap())
            val r = engine().run(listOf(phone.add(text.length.toLong(), size = 200)))
            assertEquals(text, BackupEnd.Complete, r.end)
            assertEquals(text, 1, r.copied)
        }
        // The key object is what decides: another one ends the run, whatever repo.json says.
        rig.server.objects["repo.json"] = FakeS3Server.Stored("""{"gcb":1,"check":"${CloudRepo.check(rig.code)}"}""".toByteArray(), emptyMap())
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, CloudRepo.newMaster()), emptyMap())
        assertEquals(BackupEnd.Cloud(CloudWhy.WRONG_CODE), engine().run(listOf(phone.add(99, size = 200))).end)
    }

    @Test
    fun aRepoJsonThatIsMissingHiddenOrDamagedIsWrittenAgainOnceTheKeyObjectOpensAndReadBack() {
        val damaged = listOf(null, "not json at all", """{"gcb":1}""", """{"gcb":"1","check":"x"}""", """{"gcb":1,"check":"tampered"}""", "[]", """{"gcb":0,"check":"${CloudRepo.check(rig.code)}"}""")
        for ((i, text) in damaged.withIndex()) {
            if (text == null) rig.server.objects.remove("repo.json") else rig.server.objects["repo.json"] = FakeS3Server.Stored(text.toByteArray(), emptyMap())
            val before = rig.server.requests.size
            val r = engine().run(listOf(phone.add(10L + i, size = 200)))
            assertEquals("$text", BackupEnd.Complete, r.end)
            val mine = rig.server.requests.drop(before)
            assertTrue("$text: repo.json was written", mine.any { it.method == "PUT" && it.key == "repo.json" })
            assertTrue("$text: and read back after the write", mine.indexOfLast { it.method == "GET" && it.key == "repo.json" } > mine.indexOfFirst { it.method == "PUT" && it.key == "repo.json" })
            assertTrue("$text: the key object was not touched", mine.none { it.method == "PUT" && it.key == "k" })
            assertEquals(text, CloudRepo.check(rig.code), CloudRepo.parseRepo(rig.objectBytes("repo.json"))!!.check)
        }
        // A good one is left alone: no write, no second read.
        val before = rig.server.requests.size
        engine().run(listOf(phone.add(99, size = 200)))
        assertTrue(rig.server.requests.drop(before).none { it.key == "repo.json" && it.method == "PUT" })
    }

    @Test
    fun aMarkerThatReadsBackAsTheOldTextIsNotAReasonToStopTheBackup() {
        val stale = "not json at all"
        rig.server.objects["repo.json"] = FakeS3Server.Stored(stale.toByteArray(), emptyMap())
        // A caching proxy: once the marker was written, a read answers the text it had before.
        var written = false
        rig.server.onRequest = {
            if (it.method == "PUT" && it.key == "repo.json") written = true
            if (it.method == "GET" && it.key == "repo.json" && written) rig.server.objects["repo.json"] = FakeS3Server.Stored(stale.toByteArray(), emptyMap())
        }
        val r = engine().run(listOf(phone.add(1, size = 300)))
        assertEquals("the marker is informational, never a gate", BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        assertTrue("it was written", written)
    }

    /** Markers that say they are of a format newer than this reader's, spelled so that a strict reader cannot parse them (or reads the number as damage). */
    private val newerMarkers = listOf(
        "a byte-order mark" to "\uFEFF{\"gcb\":2}".toByteArray(),
        "a key twice" to """{"gcb":2,"gcb":2,"check":"x"}""".toByteArray(),
        "nested too deep" to ("""{"gcb":2,"x":""" + "[".repeat(20) + "]".repeat(20) + "}").toByteArray(),
        "past Int" to """{"gcb":3000000000}""".toByteArray(),
        "the largest Long" to """{"gcb":9223372036854775807}""".toByteArray(),
        "past Long" to """{"gcb":99999999999999999999}""".toByteArray(),
        "a text for the number" to """{"gcb":"2"}""".toByteArray(),
        "a comment" to """{"gcb":2} // newer""".toByteArray(),
        "single quotes" to """{'gcb':2}""".toByteArray(),
        "an equals sign" to """{"gcb"=2}""".toByteArray(),
        "an arrow" to """{"gcb"=>2}""".toByteArray(),
        "a plus sign" to """{"gcb":+2}""".toByteArray(),
        "bytes that are not UTF-8" to byteArrayOf('{'.code.toByte(), '"'.code.toByte(), 'n'.code.toByte(), '"'.code.toByte(), ':'.code.toByte(), '"'.code.toByte(), 0xFF.toByte(), '"'.code.toByte(), ','.code.toByte()) + """"gcb":2}""".toByteArray(),
    )

    @Test
    fun aMarkerThatSaysItIsNewerIsNeverWrittenOverHoweverItIsSpelled() {
        for ((what, bytes) in newerMarkers) {
            rig.server.objects["repo.json"] = FakeS3Server.Stored(bytes, emptyMap())
            val before = rig.server.requests.size
            val r = engine().run(listOf(phone.add(500L + what.length, size = 200)))
            assertEquals(what, BackupEnd.Cloud(CloudWhy.NEWER_FORMAT), r.end)
            assertArrayEquals("$what: the marker is as it was", bytes, rig.objectBytes("repo.json"))
            assertTrue("$what: nothing was written", rig.server.requests.drop(before).none { it.method == "PUT" || it.method == "DELETE" || it.method == "POST" })
        }
    }

    @Test
    fun aMarkerThatSaysNothingNewerIsStillRepairedOnceTheKeyObjectOpens() {
        // A key twice, a number as a text, a version of 1 that a strict reader cannot parse, and plain garbage: a damaged marker of ours, not a newer one.
        for (text in listOf("""{"gcb":1,"gcb":1,"check":"x"}""", """{"gcb":"1"}""", "\uFEFF{\"gcb\":1}", "garbage", "", """{"gcb":0}""")) {
            rig.server.objects["repo.json"] = FakeS3Server.Stored(text.toByteArray(), emptyMap())
            val r = engine().run(listOf(phone.add(600L + text.length, size = 200)))
            assertEquals("[$text]", BackupEnd.Complete, r.end)
            assertTrue("[$text] was written again", CloudRepo.parseRepo(rig.objectBytes("repo.json"))?.isFor(rig.code) == true)
        }
    }

    @Test
    fun aRepoJsonOfANewerVersionIsRefusedWhateverElseItHoldsOrLacks() {
        for (text in listOf("""{"gcb":2}""", """{"gcb":9,"check":5}""", """{"gcb":2,"check":"${CloudRepo.check(rig.code)}"}""")) {
            rig.server.objects["repo.json"] = FakeS3Server.Stored(text.toByteArray(), emptyMap())
            val r = engine().run(listOf(phone.add(text.length.toLong(), size = 200)))
            assertEquals(text, BackupEnd.Cloud(CloudWhy.NEWER_FORMAT), r.end)
        }
        assertTrue("nothing was written to it", rig.server.requests.none { it.method == "PUT" || it.method == "DELETE" })
    }

    @Test
    fun aRepoJsonWithFieldsThisVersionDoesNotKnowIsStillOurs() {
        rig.server.objects["repo.json"] = FakeS3Server.Stored("""{"gcb":1,"check":"${CloudRepo.check(rig.code)}","note":"x","list":[1,2]}""".toByteArray(), emptyMap())
        assertEquals(BackupEnd.Complete, engine().run(listOf(phone.add(1))).end)
    }

    // ------------------------------------------------------------------------------------------------ is it really ours

    @Test
    fun anObjectOfTheRightLengthThatIsNotThisFilesIsNotTakenForItAndIsReplaced() {
        val a = phone.add(1, size = 400)
        val b = phone.add(2, size = 400)
        engine().run(listOf(a))
        // b's name holds a's whole object: the same length, a valid object, but its metadata block belongs to another id.
        rig.server.objects["o/" + rig.idOf(b)] = rig.server.objects.getValue("o/" + rig.idOf(a))
        val lostLedger = MemoryLedger()
        val r = BackupEngine(rig.target(), lostLedger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(b))
        assertEquals(1, r.copied)
        assertEquals(0, r.alreadyThere)
        assertArrayEquals(phone.content(2), rig.openOriginal(rig.idOf(b)))
    }

    @Test
    fun anObjectOfTheRightLengthWithGarbageInsideIsNotTakenForTheCopy() {
        val a = phone.add(1, size = 400)
        rig.server.objects["o/" + rig.idOf(a)] = FakeS3Server.Stored(ByteArray(CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, 400).toInt()), emptyMap())
        val r = engine().run(listOf(a))
        assertEquals(1, r.copied)
        assertArrayEquals(phone.content(1), rig.openOriginal(rig.idOf(a)))
    }

    @Test
    fun theSameFileUploadedTwiceNeverSharesAHeaderOrAKey() {
        val a = phone.add(1, size = 400)
        engine().run(listOf(a))
        val first = rig.objectBytes("o/" + rig.idOf(a)).copyOf(CloudFormat.HEADER)
        rig.server.objects.remove("o/" + rig.idOf(a))
        val r = BackupEngine(rig.target(), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(a))
        assertEquals(1, r.copied)
        val second = rig.objectBytes("o/" + rig.idOf(a)).copyOf(CloudFormat.HEADER)
        assertNotEquals("the header holds the random salt: a repeated header means a repeated key with the same counters", first.toList(), second.toList())
        assertArrayEquals(phone.content(1), rig.openOriginal(rig.idOf(a)))
    }

    @Test
    fun twoUploadsOfOneIdInARowGiveTwoHeadersAndTheSecondWaitsASecond() {
        val a = phone.add(1, size = 400)
        val target = rig.target()
        fun upload(): ByteArray {
            val file = target.startFile(a)
            file.output.write(phone.content(1))
            file.finish()
            file.commit("x", 0)
            return rig.objectBytes("o/" + rig.idOf(a)).copyOf(CloudFormat.HEADER)
        }
        val one = upload()
        val two = upload()
        assertNotEquals(one.toList(), two.toList())
        assertTrue("a provider can refuse two quick writes of a name: ${rig.sleeps.sum()} ms", rig.sleeps.sum() >= 800)
        assertArrayEquals(phone.content(1), rig.openOriginal(rig.idOf(a)))
    }

    // ----------------------------------------------------------------------------------------------- clock and provider

    @Test
    fun aPhoneClockAnHourOffIsCorrectedFromTheBucketsOwnTimeAndTheRunGoesOn() {
        rig.server.maxSkewMs = 15 * 60_000L
        rig.clockOffsetMs = -3_600_000L
        // Counts the run's own session: the list that "Skip files already backed up" reads has a session of its own, whose first request is
        // corrected the same way (13.14), so it is off here.
        val r = engine(rig.target(contents = null)).run(listOf(phone.add(1, size = 300)))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        val format = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
        val wrong = rig.server.requests.count {
            val at = java.time.LocalDateTime.parse(it.headers.getValue("x-amz-date"), format).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
            Math.abs(System.currentTimeMillis() - at) > 15 * 60_000L
        }
        assertEquals("only the first request was signed with the phone's own clock", 1, wrong)
    }

    @Test
    fun aProviderThatOnlySaysForbiddenForASkewedClockIsStillCorrectedFromItsDateHeader() {
        for (code in listOf("SignatureDoesNotMatch", "RequestExpired", "AccessDenied")) {
            val folder = tmp.newFolder()
            CloudRig(folder).use { r ->
                r.writeRepo()
                r.server.maxSkewMs = 15 * 60_000L
                r.server.skewCode = code
                r.clockOffsetMs = -3_600_000L
                val result = BackupEngine(r.target(), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(phone.add(1, size = 300)))
                assertEquals(code, BackupEnd.Complete, result.end)
                assertEquals(code, 1, result.copied)
            }
        }
    }

    @Test
    fun aProviderThatSaysSkewedAtThreeMinutesIsBelievedEvenWhenTheDateIsWithinFive() {
        // A tighter provider than S3: its own code says the clock is off, whatever the difference looks like.
        for (code in listOf("RequestTimeTooSkewed", "RequestExpired")) {
            CloudRig(tmp.newFolder()).use { r ->
                r.writeRepo()
                r.server.maxSkewMs = 60_000L
                r.server.skewCode = code
                r.clockOffsetMs = -180_000L
                val result = BackupEngine(r.target(), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(phone.add(1, size = 300)))
                assertEquals(code, BackupEnd.Complete, result.end)
            }
        }
    }

    @Test
    fun aPlainForbiddenAtTenMinutesOffIsCorrectedButAtOneMinuteIsLeftAsAKeyProblem() {
        CloudRig(tmp.newFolder()).use { r ->
            r.writeRepo()
            r.server.maxSkewMs = 30_000L
            r.server.skewCode = "AccessDenied"
            r.clockOffsetMs = -600_000L
            assertEquals(BackupEnd.Complete, BackupEngine(r.target(), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(phone.add(1, size = 300))).end)
        }
        CloudRig(tmp.newFolder()).use { r ->
            r.writeRepo()
            r.server.maxSkewMs = 30_000L
            r.server.skewCode = "AccessDenied"
            r.clockOffsetMs = -60_000L
            val before = r.server.requests.size
            try {
                r.s3().list("", maxKeys = 1)
                org.junit.Assert.fail("a refused request was accepted")
            } catch (e: S3Error) {
                assertEquals("AccessDenied", e.code)
            }
            assertEquals("a minute is not blamed: refused once, not tried again", 1, r.server.requests.size - before)
        }
    }

    @Test
    fun onlyAForbiddenTeachesTheClock() {
        rig.clockOffsetMs = 7_200_000L
        rig.server.inject(times = 1, fault = Fault.Status(400, "InvalidRequest")) { it.method == "GET" }
        val before = rig.server.requests.size
        try {
            rig.s3().list("", maxKeys = 1)
            org.junit.Assert.fail("a refused request was accepted")
        } catch (e: S3Error) {
            assertEquals(400, e.status)
        }
        assertEquals(1, rig.server.requests.size - before)
    }

    @Test
    fun anAnswerWithNoErrorTextStillTeachesTheClockFromItsDateHeader() {
        // A HEAD gets no text from a real server: the code cannot be read, the Date header can.
        rig.server.maxSkewMs = 15 * 60_000L
        rig.clockOffsetMs = 7_200_000L
        assertNull(rig.s3().head("o/" + "a".repeat(64)))
        val sent = rig.server.requests.filter { it.method == "HEAD" }
        assertEquals("one refused, one signed with the bucket's time", 2, sent.size)
    }

    @Test
    fun aWrongKeyWithAnAccurateClockIsNotMistakenForTheClock() {
        val before = rig.server.requests.size
        try {
            rig.s3(com.markfoundry.gallery.net.BucketCredentials(rig.server.credentials.keyId, "not-the-secret")).list("", maxKeys = 1)
            org.junit.Assert.fail("a wrong secret was accepted")
        } catch (e: S3Error) {
            assertEquals("SignatureDoesNotMatch", e.code)
        }
        assertEquals("refused once, not tried again with another time", 1, rig.server.requests.size - before)
    }

    @Test
    fun aClockThatStaysWrongEndsTheRunAsTheClock() {
        // A bucket that refuses every request, whatever time it is signed with, and says the time is the phone's own.
        rig.server.inject(times = 1000, fault = Fault.Status(403, "RequestTimeTooSkewed", "too far apart")) { true }
        val r = engine().run(listOf(phone.add(1, size = 300)))
        assertEquals(BackupEnd.Cloud(CloudWhy.CLOCK), r.end)
        val words = BackupMessages.finish(r, "")!!
        assertTrue(words.title, "date and time" in words.title)
    }

    @Test
    fun aSignatureThatDoesNotMatchIsWordedAsKeyOrClockOrAddress() {
        val words = BackupMessages.finish(com.markfoundry.gallery.backup.BackupResult(BackupEnd.Cloud(CloudWhy.WRONG_KEY), 0, 0, 0, 0L, 0), "")!!
        assertTrue(words.body, "key ID" in words.body && "date and time" in words.body && "endpoint" in words.body)
    }

    @Test
    fun aBucketThatEncryptsWithItsOwnKeyBacksUpEveryFileAndTheEngineNeverSeesAChecksumFailure() {
        rig.server.encryptionHeaders = mapOf("x-amz-server-side-encryption" to "aws:kms", "x-amz-server-side-encryption-aws-kms-key-id" to "arn:aws:kms:eu-central-1:000000000000:key/example")
        val sources = (1L..3L).map { phone.add(it, size = 300) }
        val r = engine().run(sources)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(3, r.copied)
        assertEquals(0, r.failed)
        assertArrayEquals(phone.content(2), rig.openOriginal(rig.idOf(sources[1])))
    }

    @Test
    fun oneBadEtagAmongGoodOnesDoesNotFailTheFile() {
        rig.server.storesWrongCount = 1
        val a = phone.add(1, size = 300)
        val r = engine().run(listOf(a))
        assertEquals(0, r.failed)
        assertEquals(1, r.copied)
        assertArrayEquals(phone.content(1), rig.openOriginal(rig.idOf(a)))
    }

    @Test
    fun aProviderWhoseEtagIsNotAnMd5StillBacksUpEveryFileSmallAndBig() {
        rig.server.wrongEtags = true
        val sources = listOf(phone.add(1, size = 300), phone.add(2, size = 300), phone.add(3, size = 300))
        val r = engine().run(sources)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(3, r.copied)
        assertEquals(0, r.failed)
        assertArrayEquals(phone.content(2), rig.openOriginal(rig.idOf(sources[1])))
    }

    @Test
    fun anEtagThatIsNotTheMd5OfWhatWasSentFailsTheFileInsteadOfBelievingTheProvider() {
        rig.server.storesWrong = true
        val a = phone.add(1, size = 300)
        val r = engine().run(listOf(a))
        assertEquals(1, r.failed)
        assertEquals(0, r.copied)
        assertFalse(rig.indexEntries().any { it.id == rig.idOf(a) })
    }

    @Test
    fun aProviderWhoseEtagIsAnotherOneEveryTimeEndsTheRunAtItsFirstFileInsteadOfFailingEveryFileOfTheLibrary() {
        rig.server.randomEtags = true
        val sources = (1L..6L).map { phone.add(it, size = 300) }
        // One file at a time: it counts the tries of one file; with uploads at once each file in flight makes its own (13.11, ParallelUploadsTest).
        val r = engine(rig.target(uploads = 1)).run(sources)
        assertEquals(BackupEnd.Cloud(CloudWhy.UNVERIFIABLE_ETAG), r.end)
        assertEquals(0, r.copied)
        val keys = rig.server.requests("PUT").map { it.key }.filter { it.startsWith("o/") || it.startsWith("t/") }.toSet()
        assertTrue("one file used its tries and the run ended: $keys", keys.size <= 2)
        assertTrue("five tries and not five per file: ${rig.server.requests("PUT").size}", rig.server.requests("PUT").size <= 6)
        val m = BackupMessages.cloud(CloudWhy.UNVERIFIABLE_ETAG, r)
        assertEquals("This bucket's answers cannot be checked", m.title)
        assertTrue(m.body, "ETag" in m.body && "another endpoint or another provider" in m.body && "bills for" in m.body)
    }

    @Test
    fun aRetryOfAWriteWaitsAtLeastASecondEvenWhenTheBucketSaysZero() {
        val a = phone.add(1, size = 300)
        rig.server.inject(times = 1, fault = Fault.Status(429, "SlowDown", headers = mapOf("Retry-After" to "0"))) { it.method == "PUT" && it.key == "o/" + rig.idOf(a) }
        val r = engine().run(listOf(a))
        assertEquals(1, r.copied)
        assertTrue("slept ${rig.sleeps.sum()} ms", rig.sleeps.sum() >= 1000)
    }
}
