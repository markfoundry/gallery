@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.selected

import com.markfoundry.gallery.backup.BackupNotices
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.testItem
import com.markfoundry.sealedbucket.backup.BackupControl
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupProgress
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.SourceReader
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import java.io.File
import java.time.ZoneId
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * "Back up" of a selection to a bucket, end to end over the fake S3 server: the ask ([SelectedAsk]), the set ([FileSelectedStore]), the run
 * ([SelectedRun]) and the engine and target every album run uses. Seven chosen of twelve in the Camera folder, two of them in the bucket already
 * and one the bucket refuses.
 */
class SelectedCloudTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()
    private val reader = SourceReader { s -> synchronized(phone) { phone.open(s) } }
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val store by lazy { FileSelectedStore(File(tmp.root, "selected.log")) }
    private var library: List<MediaItem> = (1L..12L).map { id -> testItem(id, sizeBytes = 2_000 + 37 * id).also { phone.put(id, ByteArray(2_000 + 37 * id.toInt()) { (it * 7 + id).toByte() }) } }
    private val config by lazy { BackupConfig(cloudTarget = rig.targetId, destName = "bucket") }

    @After
    fun stop() = rig.close()

    private fun engine(l: BackupLedger = ledger) = BackupEngine(rig.target(), l, reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    private fun sourceOf(id: Long): BackupSource = BackupSelection.explicit(library, setOf(id)).single()

    private fun inBucket(id: Long): Boolean = ("o/" + rig.idOf(sourceOf(id))) in rig.server.objects.keys

    private fun ask(ids: List<Long>, link: Link = Link.UNMETERED, mobileData: Boolean? = null): AskPlan {
        val facts = AskFacts(
            config = config, library = library, covered = { false }, records = ledger.records(rig.targetId), skipped = ledger.skipped(rig.targetId),
            link = link, restoring = false, vaultImport = false, runGoing = false,
        )
        return SelectedAsk.plan(ids.map { id -> library.first { it.id == id } }, facts, mobileData)
    }

    private fun accept(id: String, go: AskPlan.Go) = assertTrue(store.add(SelectedRequest(id, rig.targetId, go.sorted.items.size, go.sorted.already.size, go.mobileData, clock), go.sorted.items))

    private val seen = ArrayList<BackupProgress>()

    private fun run(): BackupResult? {
        val picked = SelectedRun.of(store, rig.targetId, mobileDataOnly = false, bucket = true)
        if (picked.isEmpty()) return null
        val sources = picked.sources(library, null, ledger)
        if (sources.isEmpty()) return null
        seen.clear()
        val target = rig.target()
        val result = BackupEngine(target, picked.ledger(ledger), reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(sources, BackupControl(progress = { seen += it }))
        picked.ended(result, target::isThere, listed = target::listed)
        return result
    }

    @Test
    fun sevenChosenTwoThereAlreadyOneRefusedByTheBucket() {
        // Two of the seven went up in an earlier run.
        assertEquals(2, engine().run(BackupSelection.explicit(library, setOf(2L, 3L))).copied)
        val chosen = listOf(1L, 2L, 3L, 4L, 5L, 6L, 7L)
        val go = ask(chosen) as AskPlan.Go
        assertEquals(listOf(2L, 3L), go.sorted.already)
        assertEquals("Backing up 5 photos. 2 were already backed up.", SelectedText.started(go, Locale.UK))
        accept("r1", go)
        // The bucket answers 500 to every write of one file.
        val refusedKey = "o/" + rig.idOf(sourceOf(5))
        var refusing = true
        rig.server.inject(times = 1_000, fault = Fault.Status(500, "InternalError")) { refusing && it.method != "GET" && it.method != "HEAD" && it.key == refusedKey }

        val r = run()!!
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(4, r.copied)
        assertEquals(1, r.failed)
        assertEquals(0, r.alreadyThere)

        // The ledger: the two from before and the four of this run, under the keys an album run uses; nothing for the failed file or the rest of the album.
        assertEquals(listOf(1L, 2L, 3L, 4L, 6L, 7L).map { sourceOf(it).key }.toSet(), ledger.records(rig.targetId).keys)
        for (id in listOf(1L, 4L, 6L, 7L)) assertEquals("o/" + rig.idOf(sourceOf(id)), ledger.records(rig.targetId).getValue(sourceOf(id).key).destPath)

        // The bucket: six originals, and the index lists exactly those six.
        assertEquals(listOf(1L, 2L, 3L, 4L, 6L, 7L).map { rig.idOf(sourceOf(it)) }.sorted(), rig.indexEntries().map { it.id }.sorted())
        assertEquals("the run's entries reached a segment in the cloud", rig.indexEntries().map { it.id }.sorted(), rig.segmentEntries().map { it.id }.distinct().sorted())
        assertEquals(6, rig.server.objects.keys.count { it.startsWith("o/") })
        assertFalse("the refused file is not in the cloud", inBucket(5))
        for (other in 8L..12L) assertFalse("a file of the album that was not chosen stayed on the phone only", inBucket(other))
        assertTrue("and was never opened", phone.opens.none { it >= 8L })

        // The notification counts the files of the selection, as for any run: N of M, no name.
        val last = BackupNotices.of(seen.last(), Locale.UK)
        assertEquals(5, last.total)
        assertEquals(5, last.done)
        assertTrue(last.text, last.text.startsWith("5 of 5 files"))
        assertEquals((1..5).toList(), seen.map { it.done }.distinct())
        for (item in library) assertFalse(item.name in last.title + last.text)

        // The set: four gone from it, the failed one kept with its reason.
        val p = store.set.value.progress("r1")!!
        assertEquals(4, p.done)
        assertEquals(2, p.request.already)
        // The two that were there already were not put into the set: this request does not answer for them, nor for the rest of the album.
        for (id in listOf(2L, 3L, 8L, 12L, 999L)) assertEquals(SelectedOutcome.NotInRequest, p.outcomeOf(id))
        assertEquals(SelectedOutcome.Failed(SelectedFailure.NOT_COPIED), p.outcomeOf(5))
        assertEquals(mapOf(5L to SelectedFailure.NOT_COPIED), p.failed)
        assertEquals("1 selected item was not backed up: 1 could not be copied", SelectedText.card(store.set.value, rig.targetId, running = false, queued = false, locale = Locale.UK)!!.line)
        assertNull("nothing runs again until Retry", run())

        // Retry once the bucket takes it.
        refusing = false
        store.retry(rig.targetId)
        val again = run()!!
        assertEquals(1, again.copied)
        assertTrue(inBucket(5))
        assertTrue(store.set.value.rows.isEmpty())
        assertEquals(5, store.set.value.progress("r1")!!.done)
        assertEquals(7, ledger.records(rig.targetId).size)
        assertEquals(7, rig.server.objects.keys.count { it.startsWith("o/") })
    }

    @Test
    fun aFileIsNotDoneWhileTheBucketsIndexDoesNotListItAndTheRequestSaysTheFlushFailed() {
        accept("r1", ask(listOf(1L, 2L, 3L)) as AskPlan.Go)
        // Every write of an index segment fails: the originals go up, their entries stay in this phone's journal.
        var refusing = true
        rig.server.inject(times = 10_000, fault = Fault.Status(500, "InternalError")) { refusing && it.method == "PUT" && it.key.startsWith("x/") }

        val r = run()!!
        assertEquals("the engine's own ending knows nothing of the index", BackupEnd.Complete, r.end)
        assertEquals(3, r.copied)
        assertTrue((1L..3L).all(::inBucket))
        assertTrue("no segment was stored", rig.segments().isEmpty())
        assertEquals(3, rig.journalEntries().size)

        // What a caller that waits on the request sees: finished, nothing done, the flush failed.
        val p = store.set.value.progress("r1")!!
        assertTrue("no file waits to be copied", p.finished)
        assertTrue(p.flushFailed)
        assertEquals(0, p.done)
        assertEquals(setOf(1L, 2L, 3L), p.notListed)
        for (id in 1L..3L) assertEquals(SelectedOutcome.NotListed, p.outcomeOf(id))
        assertEquals(3, store.set.value.rows.count { it.uploaded })
        val card = SelectedText.card(store.set.value, rig.targetId, running = false, queued = false, locale = Locale.UK)!!
        assertEquals("3 selected items were sent, but the cloud backup's list of files could not be updated. Not backed up yet: a restore would not find them.", card.line)
        assertEquals(SelectedText.RETRY, card.action)
        assertTrue("it is kept past the process", FileSelectedStore(File(tmp.root, "selected.log")).set.value.progress("r1")!!.flushFailed)

        // The next run copies nothing again, stores the index, and only then are the files done.
        refusing = false
        val objects = rig.server.objects.keys.count { it.startsWith("o/") }
        val again = run()!!
        assertEquals(0, again.copied)
        assertEquals(objects, rig.server.objects.keys.count { it.startsWith("o/") })
        assertEquals((1L..3L).map { rig.idOf(sourceOf(it)) }.sorted(), rig.segmentEntries().map { it.id }.sorted())
        val done = store.set.value.progress("r1")!!
        assertFalse(done.flushFailed)
        assertEquals(3, done.done)
        // Done says which copy: the ledger's own row for it, the object in the bucket.
        for (id in 1L..3L) assertEquals(SelectedOutcome.Done(ledger.records(rig.targetId).getValue(sourceOf(id).key)), done.outcomeOf(id))
        assertEquals("o/" + rig.idOf(sourceOf(1)), (done.outcomeOf(1) as SelectedOutcome.Done).copy!!.destPath)
        for (id in 4L..12L) assertEquals("a file of the album that was not chosen", SelectedOutcome.NotInRequest, done.outcomeOf(id))
        assertTrue(store.set.value.rows.isEmpty())
    }

    @Test
    fun theDestinationIsNeverAskedAboutAFileThisRunSentItself() {
        accept("r1", ask(listOf(1L, 2L)) as AskPlan.Go)
        val picked = SelectedRun.of(store, rig.targetId, mobileDataOnly = false, bucket = true)
        val r = engine(picked.ledger(ledger)).run(picked.sources(library, null, ledger), BackupControl())
        assertEquals(2, r.copied)
        // A first run lists the bucket before it sends anything, so its own files are not in the list it answers from.
        picked.ended(r, { throw AssertionError("asked about a file with a fresh row") }, listed = { true })
        assertEquals(2, store.set.value.progress("r1")!!.done)
    }

    @Test
    fun aRunThatIsStoppedStillAsksTheIndexBeforeItsUploadedFilesAreDone() {
        accept("r1", ask(listOf(1L, 2L)) as AskPlan.Go)
        var refusing = true
        rig.server.inject(times = 10_000, fault = Fault.Status(500, "InternalError")) { refusing && it.method == "PUT" && it.key.startsWith("x/") }
        val picked = SelectedRun.of(store, rig.targetId, mobileDataOnly = false, bucket = true)
        val target = rig.target(uploads = 1)
        var files = 0
        val r = BackupEngine(target, picked.ledger(ledger), reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }
            .run(picked.sources(library, null, ledger), BackupControl(between = { ++files < 1 }))
        picked.ended(r, target::isThere, listed = target::listed)
        assertEquals(BackupEnd.Stopped, r.end)
        val p = store.set.value.progress("r1")!!
        assertEquals(1, p.pending)
        assertEquals(1, p.notListed.size)
        assertEquals(0, p.done)
        assertFalse(p.finished)
    }

    /** A run that is stopped before it looks at any file: only its ending is told to the set. */
    private fun stoppedRun(): BackupResult {
        val picked = SelectedRun.of(store, rig.targetId, mobileDataOnly = false, bucket = true)
        val target = rig.target(uploads = 1)
        val r = BackupEngine(target, picked.ledger(ledger), reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }
            .run(picked.sources(library, null, ledger), BackupControl(stop = { true }))
        picked.ended(r, target::isThere, listed = target::listed)
        assertEquals(BackupEnd.Stopped, r.end)
        return r
    }

    /** Two files of a selection sent to the bucket whose index could not be stored: marked as sent, not listed. */
    private fun twoSentAndNotListed() {
        accept("r1", ask(listOf(1L, 2L)) as AskPlan.Go)
        var refusing = true
        rig.server.inject(times = 10_000, fault = Fault.Status(500, "InternalError")) { refusing && it.method == "PUT" && it.key.startsWith("x/") }
        assertEquals(2, run()!!.copied)
        refusing = false
        assertEquals(setOf(1L, 2L), store.set.value.progress("r1")!!.notListed)
    }

    @Test
    fun filesSentAndNeverListedAreNotDoneAfterTheBucketsRecordsWereClearedOnThisPhone() {
        twoSentAndNotListed()
        // The same place is set up again (or "Stop using" was cut short): the ledger's rows and this phone's journal are gone, the set was not told.
        ledger.clear(rig.targetId)
        assertTrue(rig.journal.delete())
        assertTrue("an empty journal says everything is listed", rig.target().listed())
        assertEquals(0, stoppedRun().copied)
        val p = store.set.value.progress("r1")!!
        for (id in 1L..2L) assertEquals("file $id: no index lists it", SelectedOutcome.Pending, p.outcomeOf(id))
        assertEquals(0, p.done)
        assertTrue(p.request.copies.isEmpty())
        assertTrue(rig.segmentEntries().isEmpty())
        // The run that is let through sends them again, and only then are they done, each listed.
        val r = run()!!
        assertEquals(BackupEnd.Complete, r.end)
        val done = store.set.value.progress("r1")!!
        for (id in 1L..2L) assertEquals(SelectedOutcome.Done(ledger.records(rig.targetId).getValue(sourceOf(id).key)), done.outcomeOf(id))
        assertEquals((1L..2L).map { rig.idOf(sourceOf(it)) }.sorted(), rig.segmentEntries().map { it.id }.distinct().sorted())
    }

    @Test
    fun aFileMarkedAsSentWhoseLedgerRowNowNamesAnotherCopyIsNotListedOnTheOldOne() {
        twoSentAndNotListed()
        // File 1 has a row for another object now (recorded again since); file 2's row is the one that was recorded.
        val row = ledger.records(rig.targetId).getValue(sourceOf(1).key)
        ledger.record(rig.targetId, row.copy(destPath = "o/" + "0".repeat(row.destPath.length - 2)))
        stoppedRun()
        assertEquals("the index was stored by the question", 2, rig.segmentEntries().size)
        val p = store.set.value.progress("r1")!!
        assertEquals(SelectedOutcome.Pending, p.outcomeOf(1))
        assertEquals("the one the ledger still vouches for follows the index", SelectedOutcome.Done(ledger.records(rig.targetId).getValue(sourceOf(2).key)), p.outcomeOf(2))
    }

    @Test
    fun aFileIsNeitherDoneNorNotListedBetweenItsUploadAndTheQuestionToTheIndex() {
        accept("r1", ask(listOf(1L, 2L)) as AskPlan.Go)
        val picked = SelectedRun.of(store, rig.targetId, mobileDataOnly = false, bucket = true)
        val target = rig.target()
        val r = BackupEngine(target, picked.ledger(ledger), reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(picked.sources(library, null, ledger), BackupControl())
        assertEquals(2, r.copied)
        // The engine has ended, both files are in the bucket and its segments list them; the set has not asked yet.
        assertEquals(2, rig.segmentEntries().size)
        fun check(set: SelectedSet, state: String) {
            val p = set.progress("r1")!!
            assertFalse("$state: a caller that waits for the request is not let go yet", p.finished)
            assertFalse("$state: nothing says the index failed", p.flushFailed)
            for (id in 1L..2L) assertEquals(state, SelectedOutcome.Pending, p.outcomeOf(id))
            assertEquals(0, p.done)
        }
        check(store.set.value, "before the index was asked")
        check(FileSelectedStore(File(tmp.root, "selected.log")).set.value, "read back after a kill at that moment")
        picked.ended(r, target::isThere, listed = target::listed)
        val p = store.set.value.progress("r1")!!
        assertTrue(p.finished)
        assertFalse(p.flushFailed)
        for (id in 1L..2L) assertTrue(p.outcomeOf(id) is SelectedOutcome.Done)
    }

    @Test
    fun whenTheBackupsListCannotBeReadAtTheEndTheSentFilesAreNotListedAndTheIndexIsNotAsked() {
        accept("r1", ask(listOf(1L, 2L)) as AskPlan.Go)
        var full = false
        val failing = object : BackupLedger by ledger {
            override fun records(target: String) = if (full) throw LedgerFull() else ledger.records(target)
        }
        val picked = SelectedRun.of(store, rig.targetId, mobileDataOnly = false, bucket = true)
        val target = rig.target()
        val r = BackupEngine(target, picked.ledger(failing), reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(picked.sources(library, null, ledger), BackupControl())
        assertEquals(2, r.copied)
        full = true
        var asks = 0
        picked.ended(r, target::isThere, listed = { asks++; true })
        assertEquals("a copy that cannot be vouched for is not put to the index", 0, asks)
        val p = store.set.value.progress("r1")!!
        assertTrue("the request is not left waiting for ever", p.finished)
        assertTrue(p.flushFailed)
        for (id in 1L..2L) assertEquals(SelectedOutcome.NotListed, p.outcomeOf(id))
        // The next run, with the list readable again, sends nothing and makes them done.
        full = false
        assertEquals(0, run()!!.copied)
        for (id in 1L..2L) assertTrue(store.set.value.progress("r1")!!.outcomeOf(id) is SelectedOutcome.Done)
    }

    /** Two files sent and not listed; then the ledger's row for file 1 is of another version (the same object name, recorded again since). */
    private fun theRowOfFileOneChanged(change: (BackupRecord) -> BackupRecord) {
        twoSentAndNotListed()
        ledger.record(rig.targetId, change(ledger.records(rig.targetId).getValue(sourceOf(1).key)))
        stoppedRun()
        val p = store.set.value.progress("r1")!!
        assertEquals(SelectedOutcome.Pending, p.outcomeOf(1))
        assertTrue(p.outcomeOf(2) is SelectedOutcome.Done)
    }

    @Test
    fun aFileMarkedAsSentWhoseLedgerRowNowHasAnotherSizeIsNotListedOnTheOldCopy() = theRowOfFileOneChanged { it.copy(sizeBytes = it.sizeBytes + 1) }

    @Test
    fun aFileMarkedAsSentWhoseLedgerRowNowHasAnotherModifiedTimeIsNotListedOnTheOldCopy() = theRowOfFileOneChanged { it.copy(modifiedMs = it.modifiedMs + 1_000) }

    @Test
    fun aFileWhoseKeyChangedBecauseItsTwinWentAwayIsDoneAfterOneRun() {
        // At the tap two files share the folder and the name, so each has the key with its id.
        val twin = library.first { it.id == 2L }.copy(id = 77, sizeBytes = 900)
        phone.put(77, ByteArray(900) { (it * 3).toByte() })
        library = library + twin
        val keyAtTheTap = sourceOf(2).key
        assertTrue(keyAtTheTap.endsWith("#2"))
        accept("r1", ask(listOf(1L, 2L)) as AskPlan.Go)
        // The twin is deleted before the run: the file has its plain key again.
        library = library.filter { it.id != 77L }
        assertFalse(keyAtTheTap == sourceOf(2).key)
        assertEquals(2, run()!!.copied)
        val p = store.set.value.progress("r1")!!
        assertTrue(p.finished)
        assertEquals(SelectedOutcome.Done(ledger.records(rig.targetId).getValue(sourceOf(2).key)), p.outcomeOf(2))
        assertNull(run())
    }

    @Test
    fun aFileRenamedBetweenTheTapAndTheRunIsDoneAfterOneRun() {
        accept("r1", ask(listOf(1L, 2L)) as AskPlan.Go)
        val keyAtTheTap = sourceOf(1).key
        library = library.map { if (it.id == 1L) it.copy(name = "IMG_renamed.jpg") else it }
        assertFalse(keyAtTheTap == sourceOf(1).key)
        val r = run()!!
        assertEquals(2, r.copied)
        val p = store.set.value.progress("r1")!!
        assertTrue(p.finished)
        assertEquals("the ledger row is under the run's key", SelectedOutcome.Done(ledger.records(rig.targetId).getValue(sourceOf(1).key)), p.outcomeOf(1))
        assertTrue(p.outcomeOf(2) is SelectedOutcome.Done)
        assertNull("and nothing is left to run again", run())
    }

    @Test
    fun aFileWhoseKeyChangedBecauseATwinWithItsNameAppearedIsDoneAfterOneRun() {
        accept("r1", ask(listOf(1L, 2L)) as AskPlan.Go)
        val keyAtTheTap = sourceOf(2).key
        // Another file with the same folder and name (another volume): both get the key with their id from now on.
        val twin = library.first { it.id == 2L }.copy(id = 77)
        phone.put(77, ByteArray(900) { (it * 3).toByte() })
        library = library + twin.copy(sizeBytes = 900)
        assertFalse("the key of the run is not the key of the tap", keyAtTheTap == sourceOf(2).key)
        val r = run()!!
        assertEquals(2, r.copied)
        val p = store.set.value.progress("r1")!!
        assertTrue(p.finished)
        for (id in 1L..2L) assertTrue("file $id", p.outcomeOf(id) is SelectedOutcome.Done)
        assertEquals(SelectedOutcome.NotInRequest, p.outcomeOf(77))
        assertNull(run())
    }

    @Test
    fun anAlbumRunAfterTheSelectionUploadsOnlyWhatIsLeft() {
        accept("r1", ask(listOf(1L, 2L, 3L)) as AskPlan.Go)
        assertEquals(3, run()!!.copied)
        val album = engine().run(BackupSelection.sources(library, BackupSelection.DEFAULT_ALBUMS))
        assertEquals(9, album.copied)
        assertEquals(0, album.alreadyThere + album.duplicates)
        assertEquals(12, rig.server.objects.keys.count { it.startsWith("o/") })
    }

    @Test
    fun onMobileDataTheQuestionIsAskedBeforeAnythingIsSentOrKept() {
        val asked = ask(listOf(1L, 2L), link = Link.METERED)
        assertTrue(asked is AskPlan.MobileData)
        assertTrue(store.set.value.requests.isEmpty())
        assertEquals(0, rig.server.requests.size)
        val go = ask(listOf(1L, 2L), link = Link.METERED, mobileData = true) as AskPlan.Go
        assertTrue(go.mobileData)
        accept("r1", go)
        assertEquals(listOf(1L, 2L), store.set.value.pendingIds(rig.targetId, mobileDataOnly = true))
    }
}
