package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupControl
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.FileStat
import com.markfoundry.sealedbucket.backup.KeyedTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.SourceReader
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import java.io.FilterInputStream
import java.io.InputStream
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Skipping files the bucket holds already (spec/DEDUP.md, docs/CLOUD_BACKUP.md 13.14): the real engine, target, client and library index against
 * the signature-checking fake. A "twin" is a file with exactly another's bytes in another folder, under another name and time (a copy made with a
 * cable, or the same photo on another phone), so its id is another and only its hash can find the copy.
 */
class DuplicatesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val day = 24L * 3_600_000

    @After
    fun stop() = rig.close()

    private fun engine(target: KeyedTarget, ledger: BackupLedger = this.ledger, reader: SourceReader = phone) =
        BackupEngine(target, ledger, reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    /** A run with "Skip files already backed up" on, as a phone's: three uploads at once and the library's index over a session of its own. */
    private fun skipping(uploads: Int = BucketBackupTarget.DEFAULT_UPLOADS) = rig.target(uploads = uploads, contents = rig.contents())

    private fun twin(id: Long, of: BackupSource, path: String = "Download/") =
        phone.add(id, name = "copy_$id.jpg", path = path, size = of.sizeBytes.toInt()).also { phone.put(id, phone.content(of.mediaId)) }

    private fun rows(l: BackupLedger = ledger) = l.records(rig.targetId)

    private fun pathOf(s: BackupSource, l: BackupLedger = ledger) = rows(l).getValue(s.key).destPath

    private fun requestsNaming(id: String) = rig.server.requests.filter { id in it.key }

    private fun await(latch: CountDownLatch) = latch.await(10, TimeUnit.SECONDS)

    // ------------------------------------------------------------------------------------------------------------- across runs

    @Test
    fun aNewPhoneWithTheSameFilesUploadsNoneOfThemAndOneListingAnswersForEvery() {
        val sources = (1L..4L).map { phone.add(it, size = 1000 + it.toInt()) }
        engine(skipping()).run(sources)
        val objects = rig.objectKeys()
        // The second phone: its own ledger, the same photos copied over (other folder, name and time).
        val copies = sources.mapIndexed { i, s -> twin(10L + i, s, path = "DCIM/FromOldPhone/") }
        val second = MemoryLedger()
        val heads = rig.server.requests("HEAD", "o/").size
        val progress = java.util.concurrent.CopyOnWriteArrayList<com.markfoundry.sealedbucket.backup.BackupProgress>()
        val r = engine(skipping(), second).run(copies, com.markfoundry.sealedbucket.backup.BackupControl(progress = { progress += it }))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(4, r.duplicates)
        assertEquals(0, r.copied)
        // The bar moves for a file that is skipped; the progress also says how much of it was not sent, so a count of the network's use can leave it out.
        assertEquals("the bar ends full", r.duplicateBytes, progress.last().bytesDone)
        assertEquals(sources.sumOf { it.sizeBytes }, progress.last().bytesSkipped)
        assertTrue("nothing was sent at any point of the run", progress.all { it.bytesDone - it.bytesSkipped == 0L })
        assertEquals(objects, rig.objectKeys())
        assertEquals("a phone with no rows lists the objects once: no HEAD for its own ids nor for the copies", heads, rig.server.requests("HEAD", "o/").size)
        for ((s, c) in sources.zip(copies)) assertEquals("o/" + rig.idOf(s), pathOf(c, second))
    }

    // ------------------------------------------------------------------------------------------------------------- in one run

    @Test
    fun identicalFilesInOneRunAtThreeUploadsWaitForTheFirstOffTheSlotsAndMakeOneObject() {
        val a = phone.add(1, size = 5000)
        val twins = listOf(a, twin(2, a), twin(3, a, path = "Pictures/"))
        val other = phone.add(4, size = 4000)
        val twinObjects = twins.map { "o/" + rig.idOf(it) }.toSet()
        val held = AtomicBoolean(false)
        val otherIn = CountDownLatch(1)
        val otherWhileHeld = AtomicBoolean(false)
        // The first twin's object is held at the bucket until the other file is in: the two twins that wait must have given their slots back.
        rig.server.onRequest = { s ->
            if (s.method == "HEAD" && s.key == "o/" + rig.idOf(other)) otherIn.countDown()
            if (s.method == "PUT" && s.key in twinObjects && held.compareAndSet(false, true)) otherWhileHeld.set(await(otherIn))
        }
        val sent = java.util.concurrent.CopyOnWriteArrayList<com.markfoundry.sealedbucket.backup.BackupProgress>()
        val r = engine(skipping(uploads = 3)).run(twins + other, com.markfoundry.sealedbucket.backup.BackupControl(progress = { sent += it }))
        assertEquals(BackupEnd.Complete, r.end)
        assertTrue("the other file went while the first twin was held", otherWhileHeld.get())
        assertEquals(2, r.copied)
        assertEquals(2, r.duplicates)
        assertEquals(10_000L, r.duplicateBytes)
        assertEquals("what was sent is the two files that went up", 9_000L, sent.last().let { it.bytesDone - it.bytesSkipped })
        assertEquals(10_000L, sent.last().bytesSkipped)
        assertTrue("never more than was sent", sent.all { it.bytesDone - it.bytesSkipped in 0..9_000L })
        assertEquals(2, rig.objectKeys().size)
        val paths = twins.map { pathOf(it) }.toSet()
        assertEquals("every twin's row names the one object", 1, paths.size)
        assertTrue(paths.single() in twinObjects)
        assertArrayEquals(phone.content(1), rig.openOriginal(paths.single().removePrefix("o/")))
        assertEquals("one object and one thumbnail for the three", 1, rig.server.requests("PUT", "t/").count { it.key.removePrefix("t/") in twinObjects.map { o -> o.removePrefix("o/") } })
    }

    @Test
    fun aTwinWhoseFirstCopyFailsIsUploadedItself() {
        val a = phone.add(1, size = 2000)
        val b = twin(2, a)
        // Every write of the first object asked for fails, so that file fails; its twin then finds no copy and goes itself.
        val objects = setOf("o/" + rig.idOf(a), "o/" + rig.idOf(b))
        val first = AtomicReference<String>()
        rig.server.onRequest = { s -> if (s.method == "PUT" && s.key in objects) first.compareAndSet(null, s.key) }
        rig.server.inject(times = 1000, fault = Fault.Status(500, "InternalError")) { it.method == "PUT" && it.key == first.get() }
        val r = engine(skipping(uploads = 2)).run(listOf(a, b))
        assertEquals(1, r.failed)
        assertEquals(1, r.copied)
        assertEquals(0, r.duplicates)
        assertEquals(1, rig.objectKeys().size)
        val done = listOf(a, b).single { it.key in rows() }
        assertEquals("o/" + rig.idOf(done), pathOf(done))
    }

    // ------------------------------------------------------------------------------------------------------------- the safety rules

    @Test
    fun anObjectTheWeeklyCheckFindsLostPutsItsDuplicateRowsBackAndTheyAreUploadedUnderTheirOwnId() {
        // The first phone backs up a photo and is gone; the second has a copy, recorded as held by that object.
        val a = phone.add(1, size = 2500)
        engine(skipping(), MemoryLedger()).run(listOf(a))
        val idA = rig.idOf(a)
        val b = twin(2, a)
        assertEquals(1, engine(skipping()).run(listOf(b)).duplicates)
        assertEquals("o/$idA", pathOf(b))
        // The object goes (deleted in the provider's console); a week later the check finds it missing.
        rig.server.objects.remove("o/$idA")
        rig.nowMs += 8 * day
        val opens = phone.opens.count { it == 2L }
        val r = engine(skipping()).run(listOf(b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals("the row is not believed over the check", 1, r.copied)
        assertEquals("hashed again, never by what it was: read for its hash, then for the upload", opens + 2, phone.opens.count { it == 2L })
        assertEquals("the lost object is never taken as a copy again", 0, r.duplicates)
        val idB = rig.idOf(b)
        assertEquals("o/$idB", pathOf(b))
        assertArrayEquals(phone.content(2), rig.openOriginal(idB))
        assertEquals("what is still missing (the first phone's file) is still said", 1, r.lost)
    }

    @Test
    fun aDuplicateWhoseObjectWasFoundLostStaysQueuedInTheRunsAfterTheCheckAndThatObjectIsNotAskedForAgain() {
        val a = phone.add(1, size = 2400)
        engine(skipping(), MemoryLedger()).run(listOf(a))
        val idA = rig.idOf(a)
        val b = twin(2, a)
        assertEquals(1, engine(skipping()).run(listOf(b)).duplicates)
        rig.server.objects.remove("o/$idA")
        rig.nowMs += 8 * day
        // The run of the check cannot read the file; the next one has no listing to go by, only what the check found.
        phone.unreadable = setOf(2L)
        assertEquals(1, engine(skipping()).run(listOf(b)).failed)
        phone.unreadable = emptySet()
        val heads = rig.server.requests("HEAD", "o/$idA").size
        val r = engine(skipping()).run(listOf(b))
        assertEquals("the row is still not believed", 1, r.copied)
        assertEquals(0, r.duplicates)
        assertEquals("o/" + rig.idOf(b), pathOf(b))
        assertEquals("an object known lost is not looked at for a copy", heads, rig.server.requests("HEAD", "o/$idA").size)
    }

    @Test
    fun anIdThisRunWritesAgainIsNeverTakenForWhatTheListSaidItHeldBefore() {
        // a and its twin b: b is recorded as held by a's object. a is then written over in place (same size and time) and its object goes;
        // the run of the check reads neither file, so both wait for a run with no listing, whose list still says a's object holds the old bytes.
        val a = phone.add(1, size = 2300)
        val b = twin(2, a)
        engine(skipping()).run(listOf(a))
        assertEquals(1, engine(skipping()).run(listOf(a, b)).duplicates)
        val idA = rig.idOf(a)
        phone.edit(1, phone.content(1).copyOf().also { it[0] = (it[0] + 1).toByte() })
        rig.server.objects.remove("o/$idA")
        rig.nowMs += 8 * day
        phone.unreadable = setOf(1L, 2L)
        assertEquals(2, engine(skipping()).run(listOf(a, b)).failed)
        phone.unreadable = emptySet()
        // One upload at a time, so a (the newer, first in the plan) has written its id again with its new bytes before b is looked up.
        val r = engine(skipping(uploads = 1)).run(listOf(a, b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals("b is not held by a's object, which now holds a's new bytes", 0, r.duplicates)
        assertEquals(2, r.copied)
        assertArrayEquals(phone.content(1), rig.openOriginal(idA))
        assertEquals("o/" + rig.idOf(b), pathOf(b))
        assertArrayEquals(phone.content(2), rig.openOriginal(rig.idOf(b)))
    }

    @Test
    fun aFileWhoseOwnObjectIsLostIsUploadedUnderItsOwnIdEvenWithAnotherCopyThere() {
        val a = phone.add(1, size = 2600)
        engine(skipping()).run(listOf(a))
        val idA = rig.idOf(a)
        // Another phone, with the switch off, stored the same bytes under its own id.
        val b = twin(2, a)
        engine(rig.target(contents = null), MemoryLedger()).run(listOf(b))
        rig.server.objects.remove("o/$idA")
        rig.nowMs += 8 * day
        val r = engine(skipping()).run(listOf(a))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals("the loss is put right, not covered by the other copy", 1, r.copied)
        assertEquals(0, r.duplicates)
        assertEquals(0, r.lost)
        assertEquals("o/$idA", pathOf(a))
        assertArrayEquals(phone.content(1), rig.openOriginal(idA))
    }

    @Test
    fun aDuplicateIsRecordedOnlyWhileItsObjectIsWholeAndAMissingOrCutOneMakesTheFileUploadAgain() {
        for (cut in listOf(false, true)) {
            CloudRig(tmp.newFolder()).use { rig ->
                rig.writeRepo()
                val l = MemoryLedger()
                val a = phone.add(1, size = 3000)
                BackupEngine(rig.target(contents = rig.contents()), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(a))
                val idA = rig.idOf(a)
                // The second phone has a row already (so no listing of the objects answers for it): only a HEAD can say the object is whole.
                BackupEngine(rig.target(contents = null), l, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(phone.add(9, size = 50)))
                val stored = rig.server.objects.getValue("o/$idA")
                if (cut) rig.server.objects["o/$idA"] = FakeS3Server.Stored(stored.bytes.copyOf(stored.bytes.size - 16), stored.meta) else rig.server.objects.remove("o/$idA")
                val b = twin(2, a)
                val r = BackupEngine(rig.target(contents = rig.contents()), l, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(b))
                assertEquals("cut=$cut", 0, r.duplicates)
                assertEquals(1, r.copied)
                assertTrue("its object was asked for", rig.server.requests("HEAD", "o/$idA").isNotEmpty())
                assertEquals("o/" + rig.idOf(b), l.records(rig.targetId).getValue(b.key).destPath)
            }
        }
    }

    @Test
    fun aLookAtTheHoldingObjectThatFailsIsNoMatch() {
        val a = phone.add(1, size = 2100)
        engine(skipping(), MemoryLedger()).run(listOf(a))
        val idA = rig.idOf(a)
        // A phone with rows already, so no listing answers for the object: only its HEAD can, and every try of it fails.
        engine(rig.target(contents = null)).run(listOf(phone.add(9, size = 60)))
        rig.server.inject(times = 1000, fault = Fault.Status(500, "InternalError")) { it.method == "HEAD" && it.key == "o/$idA" }
        val b = twin(2, a)
        val r = engine(skipping()).run(listOf(b))
        assertEquals(BackupEnd.Complete, r.end)
        assertTrue("its object was asked for", rig.server.requests("HEAD", "o/$idA").isNotEmpty())
        assertEquals(0, r.duplicates)
        assertEquals(1, r.copied)
        assertEquals("o/" + rig.idOf(b), pathOf(b))
    }

    @Test
    fun aListingThatHasTheObjectShortIsNoMatch() {
        val a = phone.add(1, size = 2500)
        engine(skipping(), MemoryLedger()).run(listOf(a))
        val idA = rig.idOf(a)
        // Cut after the last check, which is not due again. A phone with no rows lists the objects: the listing has it, short.
        val st = rig.server.objects.getValue("o/$idA")
        rig.server.objects["o/$idA"] = FakeS3Server.Stored(st.bytes.copyOf(st.bytes.size - 16), st.meta)
        val b = twin(2, a)
        val heads = rig.server.requests("HEAD", "o/$idA").size
        val r = engine(skipping()).run(listOf(b))
        assertEquals(0, r.duplicates)
        assertEquals(1, r.copied)
        assertEquals("the listing answered for it: no HEAD", heads, rig.server.requests("HEAD", "o/$idA").size)
    }

    @Test
    fun aTwinIsVouchedForOnlyByAnObjectWhoseLengthItsCommitChecked() {
        val a = phone.add(1, size = 2700)
        val b = twin(2, a)
        val twinObjects = setOf("o/" + rig.idOf(a), "o/" + rig.idOf(b))
        val first = AtomicReference<String>()
        // The first twin's PUT is taken, but every look at it after gives a cut object (a provider that lost its tail): it fails, and the other
        // goes itself.
        rig.server.onRequest = { s ->
            if (s.method == "PUT" && s.key in twinObjects) first.compareAndSet(null, s.key)
            if (s.method == "HEAD" && s.key == first.get()) {
                rig.server.objects[s.key]?.let { st -> rig.server.objects[s.key] = FakeS3Server.Stored(st.bytes.copyOf(st.bytes.size - 16), st.meta) }
            }
        }
        val r = engine(skipping(uploads = 2)).run(listOf(a, b))
        assertEquals(1, r.failed)
        assertEquals(1, r.copied)
        assertEquals("not held by the object that failed its check", 0, r.duplicates)
        val done = listOf(a, b).single { it.key in rows() }
        assertEquals("o/" + rig.idOf(done), pathOf(done))
        assertTrue("o/" + rig.idOf(done) != first.get())
    }

    @Test
    fun theVaultHoldDuringAHashEndsItAtTheNextReadAndRecordsNothing() {
        val big = phone.add(1, size = 3 * 1024 * 1024)
        engine(skipping(), MemoryLedger()).run(listOf(big))
        // The bucket holds its bytes, so a whole hash would find them; the Vault import opens at the first read.
        val copy = twin(2, big)
        val held = AtomicBoolean(false)
        val reader = Watched(phone) { held.set(true) }
        val r = engine(skipping(), reader = reader).run(listOf(copy), BackupControl(hold = { held.get() }))
        assertEquals(BackupEnd.Held, r.end)
        assertEquals("stopped after its first 1 MiB", 1, reader.reads.get())
        assertEquals(1, reader.closed.get())
        assertTrue("no row written during the hold", rows().isEmpty())
    }

    @Test
    fun aFileEditedWhileItWaitsForItsTwinIsNeverRecordedOnTheOldHashAndIsHashedAgainNextRun() {
        val a = phone.add(1, size = 4000)
        val b = twin(2, a)
        val ids = mapOf("o/" + rig.idOf(a) to b, "o/" + rig.idOf(b) to a)
        val edited = AtomicReference<BackupSource>()
        // The first twin's object is held; meanwhile the other one (hashed, waiting) is edited on the phone: bigger, newer.
        rig.server.onRequest = { s ->
            val waiter = ids[s.key]
            if (s.method == "PUT" && waiter != null && edited.compareAndSet(null, waiter)) {
                val until = System.currentTimeMillis() + 5_000
                while (phone.opens.count { it == waiter.mediaId } < 1 && System.currentTimeMillis() < until) Thread.sleep(5)
                Thread.sleep(200)
                phone.edit(waiter.mediaId, phone.content(waiter.mediaId) + byteArrayOf(7, 7, 7), waiter.modifiedMs + 60_000)
            }
        }
        val r = engine(skipping(uploads = 2)).run(listOf(a, b))
        val w = edited.get()
        assertEquals(1, r.copied)
        assertEquals("the edited file is not taken for its twin", 0, r.duplicates)
        assertEquals("it no longer matches what the library said: it fails, as a file changed during a run always did", 1, r.failed)
        assertNull(rows()[w.key])
        // The next run sees it as it is now, hashes it again, finds no copy of the new bytes and uploads it.
        rig.server.onRequest = null
        val now = w.copy(sizeBytes = w.sizeBytes + 3, modifiedMs = w.modifiedMs + 60_000)
        val opens = phone.opens.count { it == w.mediaId }
        val next = engine(skipping()).run(listOf(now))
        assertEquals(1, next.copied)
        assertTrue("read again for its hash, then for the upload", phone.opens.count { it == w.mediaId } >= opens + 2)
        assertArrayEquals("its bytes as they are now", phone.content(w.mediaId), rig.openOriginal(rig.idOf(now)))
        assertEquals("o/" + rig.idOf(now), pathOf(now))
    }

    @Test
    fun aWaitingTwinWrittenOverInPlaceIsHashedAgainAndUploadedAsItIsNow() {
        val a = phone.add(1, size = 4000)
        val b = twin(2, a)
        val ids = mapOf("o/" + rig.idOf(a) to b, "o/" + rig.idOf(b) to a)
        val edited = AtomicReference<BackupSource>()
        // The first twin's object is held; meanwhile the other one (hashed, waiting) is written over with the same size and time.
        rig.server.onRequest = { s ->
            val waiter = ids[s.key]
            if (s.method == "PUT" && waiter != null && edited.compareAndSet(null, waiter)) {
                val until = System.currentTimeMillis() + 5_000
                while (phone.opens.count { it == waiter.mediaId } < 1 && System.currentTimeMillis() < until) Thread.sleep(5)
                Thread.sleep(200)
                phone.edit(waiter.mediaId, phone.content(waiter.mediaId).copyOf().also { it[0] = (it[0] + 1).toByte() })
            }
        }
        val r = engine(skipping(uploads = 2)).run(listOf(a, b))
        val w = edited.get()
        assertEquals("its hash of before is not used: read again, no copy of the new bytes, uploaded", 2, r.copied)
        assertEquals(0, r.duplicates)
        assertEquals(0, r.failed)
        assertEquals("o/" + rig.idOf(w), pathOf(w))
        assertArrayEquals(phone.content(w.mediaId), rig.openOriginal(rig.idOf(w)))
    }

    @Test
    fun aFileWrittenOverWhileItIsHashedIsNeverTakenForACopyOfWhatWasRead() {
        val a = phone.add(1, size = 2048)
        engine(skipping()).run(listOf(a))
        // The read has the old bytes (a's); the file is written over as it is read: in place (same size and time), or a minute newer.
        for ((id, later) in listOf(2L to 0L, 3L to 60_000L)) {
            val b = twin(id, a)
            val once = AtomicBoolean(false)
            val reader = Watched(phone) {
                if (once.compareAndSet(false, true)) phone.edit(id, phone.content(id).copyOf().also { it[0] = (it[0] + 1).toByte() }, b.modifiedMs + later)
            }
            val r = engine(skipping(), reader = reader).run(listOf(b))
            assertEquals("later=$later", 0, r.duplicates)
            assertEquals("it goes as before", 1, r.copied)
            assertEquals("o/" + rig.idOf(b), pathOf(b))
            assertArrayEquals(phone.content(id), rig.openOriginal(rig.idOf(b)))
        }
    }

    @Test
    fun aFileTouchedAfterThePlanWasMadeIsNotHashedForIt() {
        val a = phone.add(1, size = 1600)
        engine(skipping()).run(listOf(a))
        // The plan has b as it was; before its turn its time moves on (same bytes, a's): what is read now is not the plan's file.
        val b = twin(2, a)
        phone.edit(2, phone.content(2), b.modifiedMs + 60_000)
        val r = engine(skipping()).run(listOf(b))
        assertEquals(0, r.duplicates)
        assertEquals("it goes as before", 1, r.copied)
    }

    @Test
    fun aFileWrittenOverBetweenItsHashAndItsUploadNeverVouchesForItsTwin() {
        val a = phone.add(1, size = 3000)
        val b = twin(2, a)
        // The first of the two to be read a second time is the one uploading (its twin cannot start until it ends): it is written over in place
        // just before that read, so it sends other bytes than the ones it was hashed by.
        val uploader = AtomicReference<Long>()
        val reader = object : SourceReader {
            override fun stat(source: BackupSource) = phone.stat(source)

            override fun open(source: BackupSource): InputStream? {
                val id = source.mediaId
                if (phone.opens.count { it == id } == 1 && uploader.compareAndSet(null, id)) phone.edit(id, phone.content(id).copyOf().also { it[0] = (it[0] + 1).toByte() })
                return phone.open(source)
            }
        }
        val r = engine(skipping(uploads = 2), reader = reader).run(listOf(a, b))
        assertEquals(2, r.copied)
        assertEquals(0, r.failed)
        assertEquals("the twin is not recorded as held by an object of other bytes", 0, r.duplicates)
        for (s in listOf(a, b)) {
            assertEquals("o/" + rig.idOf(s), pathOf(s))
            assertArrayEquals(phone.content(s.mediaId), rig.openOriginal(rig.idOf(s)))
        }
    }

    @Test
    fun aDuplicateEditedLaterIsHashedAgainAndUploadedAsItIsNow() {
        val a = phone.add(1, size = 1500)
        engine(skipping()).run(listOf(a))
        val b = twin(2, a)
        assertEquals(1, engine(skipping()).run(listOf(a, b)).duplicates)
        phone.edit(2, phone.content(2).copyOf().also { it[0] = (it[0] + 1).toByte() }, b.modifiedMs + 5_000)
        val now = b.copy(modifiedMs = b.modifiedMs + 5_000)
        val r = engine(skipping()).run(listOf(a, now))
        assertEquals(1, r.copied)
        assertEquals(0, r.duplicates)
        assertEquals("o/" + rig.idOf(now), pathOf(now))
        assertArrayEquals(phone.content(2), rig.openOriginal(rig.idOf(now)))
    }

    @Test
    fun aDuplicateWrittenOverInPlaceWhoseObjectIsThenLostIsReadAgainAndNotTakenForASurvivingCopyOfItsOldBytes() {
        val a = phone.add(1, size = 1700)
        engine(skipping(), MemoryLedger()).run(listOf(a))
        val idA = rig.idOf(a)
        val b = twin(2, a)
        assertEquals(1, engine(skipping()).run(listOf(b)).duplicates)
        // Another phone, switch off, keeps a copy of the old bytes; b is then written over with the same size and time, and a's object goes.
        engine(rig.target(contents = null), MemoryLedger()).run(listOf(twin(3, a, path = "Pictures/")))
        phone.edit(2, phone.content(2).copyOf().also { it[0] = (it[0] + 1).toByte() })
        rig.server.objects.remove("o/$idA")
        rig.nowMs += 8 * day
        val r = engine(skipping()).run(listOf(b))
        assertEquals(0, r.duplicates)
        assertEquals(1, r.copied)
        assertEquals("o/" + rig.idOf(b), pathOf(b))
        assertArrayEquals(phone.content(2), rig.openOriginal(rig.idOf(b)))
    }

    @Test
    fun aFileWhoseUploadFailedAndThatIsWrittenOverBeforeTheNextRunIsReadAgain() {
        val c = phone.add(4, size = 1900)
        // Hashed, then every write of its object fails: nothing of the hash outlives the run.
        val failing = AtomicBoolean(true)
        rig.server.inject(times = 1000, fault = Fault.Status(500, "InternalError")) { failing.get() && it.method == "PUT" && it.key == "o/" + rig.idOf(c) }
        assertEquals(1, engine(skipping()).run(listOf(c)).failed)
        failing.set(false)
        assertTrue(rig.objectKeys().isEmpty())
        // Another phone stores c's bytes as they were; c is written over in place.
        val old = twin(5, c, path = "Pictures/")
        engine(rig.target(contents = null), MemoryLedger()).run(listOf(old))
        phone.edit(4, phone.content(4).copyOf().also { it[0] = (it[0] + 1).toByte() })
        val r = engine(skipping()).run(listOf(c))
        assertEquals(0, r.duplicates)
        assertEquals(1, r.copied)
        assertArrayEquals(phone.content(4), rig.openOriginal(rig.idOf(c)))
    }

    @Test
    fun aKeyThatAnotherFileTakesOverIsNeverAnsweredByWhatWasReadOfTheFirst() {
        // A file alone under its key is read for its hash and its upload fails; another phone then stores its bytes. A different file comes to
        // have that key with the same size and time (a file of the same folder and name copied in, its time kept): it is read for itself.
        val first = phone.add(5, name = "IMG_same.jpg", path = "DCIM/", size = 1500)
        val failing = AtomicBoolean(true)
        rig.server.inject(times = 1000, fault = Fault.Status(500, "InternalError")) { failing.get() && it.method == "PUT" && it.key == "o/" + rig.idOf(first) }
        assertEquals(1, engine(skipping()).run(listOf(first)).failed)
        failing.set(false)
        engine(rig.target(contents = null), MemoryLedger()).run(listOf(twin(7, first, path = "Pictures/")))
        val other = phone.add(6, name = "IMG_same.jpg", path = "DCIM/", size = 1500, modifiedMs = first.modifiedMs)
        assertEquals(first.key, other.key)
        val r = engine(skipping()).run(listOf(other))
        assertEquals(0, r.duplicates)
        assertEquals(1, r.copied)
        assertArrayEquals(phone.content(6), rig.openOriginal(rig.idOf(other)))
    }

    @Test
    fun aLostLedgerReadsAndHashesAgainAndFindsTheSameDuplicatesWithNoNewObject() {
        val a = phone.add(1, size = 2200)
        val b = twin(2, a)
        engine(skipping()).run(listOf(a))
        assertEquals(1, engine(skipping()).run(listOf(a, b)).duplicates)
        val objects = rig.objectKeys()
        val writes = rig.server.requests.count { it.method == "PUT" && it.key.startsWith("o/") }
        val opens = phone.opens.count { it == 2L }
        val fresh = MemoryLedger()
        val r = engine(skipping(), fresh).run(listOf(a, b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.alreadyThere)
        assertEquals(1, r.duplicates)
        assertEquals(0, r.copied)
        assertEquals(objects, rig.objectKeys())
        assertEquals(writes, rig.server.requests.count { it.method == "PUT" && it.key.startsWith("o/") })
        assertEquals("o/" + rig.idOf(a), pathOf(b, fresh))
        assertEquals("one more read of the file, for its hash", opens + 1, phone.opens.count { it == 2L })
    }

    @Test
    fun aStopWhileAFileIsHashedLeavesItClosedAndNothingOfItRecorded() {
        val big = phone.add(1, size = 3 * 1024 * 1024)
        val stopped = AtomicBoolean(false)
        val reader = Watched(phone) { stopped.set(true) }
        val r = engine(skipping(), reader = reader).run(listOf(big), BackupControl(stop = { stopped.get() }))
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals("the hash read was the only open", 1, reader.opened.get())
        assertEquals("and it is closed", 1, reader.closed.get())
        assertEquals("stopped after its first 1 MiB", 1, reader.reads.get())
        assertTrue(rows().isEmpty())
        assertTrue("nothing of it was sent", requestsNaming(rig.idOf(big)).none { it.method != "HEAD" })
        assertTrue(rig.objectKeys().isEmpty())
    }

    // ------------------------------------------------------------------------------------------------------------- as before

    @Test
    fun aListThatCannotBeReadThroughItsSavedCopiesHashesNoFileAndOneThatCannotBeFetchedAtAllSendsNone() {
        for (how in listOf("offline", "segments fail")) {
            CloudRig(tmp.newFolder()).use { rig ->
                rig.writeRepo()
                val a = phone.add(1, size = 1200)
                BackupEngine(rig.target(contents = null), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(a))
                // The list was saved by an earlier read, and a later backup added a segment it has not seen: what was saved is not used alone.
                rig.contents().read()
                BackupEngine(rig.target(contents = null), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(phone.add(3, size = 700)))
                val b = twin(2, a)
                val contents = if (how == "offline") rig.contents(link = { Link.NONE }) else rig.contents()
                if (how != "offline") rig.server.inject(times = 1000, fault = Fault.Status(500, "InternalError")) { it.method == "GET" && it.key.startsWith("x/") && !it.has("list-type") }
                val l = MemoryLedger()
                val opens = phone.opens.size
                val r = BackupEngine(rig.target(contents = contents), l, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(b))
                assertEquals(0, r.duplicates)
                if (how == "offline") {
                    // The library's session has no network; the run's own client reads the list for what was deleted, and uploads as before.
                    assertEquals(how, BackupEnd.Complete, r.end)
                    assertEquals(1, r.copied)
                    assertEquals(3, rig.objectKeys().size)
                    assertEquals("read once, for the upload: none hashed", opens + 1, phone.opens.size)
                } else {
                    // No part of the list can be downloaded: a file deleted on another device could be sent again, so nothing is (spec/CLOUD_DELETE.md 5.3).
                    assertEquals(how, BackupEnd.Cloud(CloudWhy.NO_CONNECTION), r.end)
                    assertEquals(0, r.copied)
                    assertEquals(2, rig.objectKeys().size)
                    assertEquals("not opened at all", opens, phone.opens.size)
                }
            }
        }
    }

    @Test
    fun anEntryWithoutAHashNeverMatches() {
        val a = phone.add(1, size = 1800)
        engine(skipping(), MemoryLedger()).run(listOf(a))
        // The bucket's list names the object without its hash (an entry rebuilt from its own block, or written for a file found again).
        val entry = rig.indexEntries().single()
        for (key in rig.segments()) rig.server.objects.remove(key)
        rig.index().apply {
            add(entry.copy(sha256 = null))
            flush()
        }
        assertNull(rig.indexEntries().single().sha256)
        val b = twin(2, a)
        val r = engine(skipping()).run(listOf(b))
        assertEquals(1, r.copied)
        assertEquals(0, r.duplicates)
        assertEquals("o/" + rig.idOf(b), pathOf(b))
    }

    @Test
    fun withTheSwitchOffNothingIsHashedAndEveryFileIsUploaded() {
        val a = phone.add(1, size = 1300)
        engine(rig.target(contents = null)).run(listOf(a))
        val b = twin(2, a)
        val r = engine(rig.target(contents = null)).run(listOf(a, b))
        assertEquals(1, r.copied)
        assertEquals(0, r.duplicates)
        assertEquals(2, rig.objectKeys().size)
        assertEquals("each file read once, for its upload", listOf(1L, 2L), phone.opens)
        // The list is read all the same, for what was deleted from the backup: never to look for copies.
        assertTrue(rig.server.requests("GET").any { it.key.startsWith("x/") && !it.has("list-type") })
    }

    @Test
    fun withoutPhotoLocationsWhatTheUploadSendsIsHashedSoCopiesOnThisPhoneAreStillSkipped() {
        phone.locationAllowed = false
        val a = phone.add(1, size = 1400)
        val twins = listOf(a, twin(2, a))
        val r = engine(skipping(uploads = 2)).run(twins)
        assertEquals(1, r.copied)
        assertEquals(1, r.duplicates)
        val paths = twins.map { pathOf(it) }.toSet()
        assertEquals("both rows name one object", 1, paths.size)
        assertArrayEquals("it holds the view that was sent, location blanked", phone.blankedContent(1), rig.openOriginal(paths.single().removePrefix("o/")))
        // And in the next run, a third copy.
        val third = twin(3, a, path = "Pictures/")
        val next = engine(skipping()).run(twins + third)
        assertEquals(1, next.duplicates)
        assertEquals(0, next.copied)
        assertEquals(paths.single(), pathOf(third))
    }

    @Test
    fun withoutPhotoLocationsAnOriginalStoredByAPhoneThatHasThemIsNotTakenForACopy() {
        val a = phone.add(1, size = 1400)
        engine(skipping(), MemoryLedger()).run(listOf(a))
        phone.locationAllowed = false
        val b = twin(2, a)
        val r = engine(skipping()).run(listOf(b))
        assertEquals("its bytes as sent are not the original's", 0, r.duplicates)
        assertEquals(1, r.copied)
        assertArrayEquals(phone.blankedContent(2), rig.openOriginal(rig.idOf(b)))
    }

    @Test
    fun aFileWhoseSizeAndTimeTheLibraryCannotSayIsUploadedAsBefore() {
        val a = phone.add(1, size = 1600)
        engine(skipping()).run(listOf(a))
        val b = twin(2, a)
        phone.unknown = setOf(2L)
        val r = engine(skipping()).run(listOf(b))
        assertEquals(1, r.copied)
        assertEquals(0, r.duplicates)
    }

    /** Reads [phone], counting opens, reads and closes, and calling [onRead] at each read. */
    private class Watched(private val phone: MemoryPhone, private val onRead: () -> Unit) : SourceReader {
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        val reads = AtomicInteger()

        override fun stat(source: BackupSource): FileStat? = phone.stat(source)

        override fun open(source: BackupSource): InputStream? = phone.open(source)?.let { inner ->
            opened.incrementAndGet()
            object : FilterInputStream(inner) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    reads.incrementAndGet()
                    onRead()
                    return super.read(b, off, len)
                }

                override fun close() {
                    closed.incrementAndGet()
                    super.close()
                }
            }
        }
    }
}
