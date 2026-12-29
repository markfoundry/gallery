package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.backup.BackupControl
import com.markfoundry.gallery.backup.BackupEnd
import com.markfoundry.gallery.backup.BackupEngine
import com.markfoundry.gallery.backup.BackupLedger
import com.markfoundry.gallery.backup.FileStat
import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.gallery.backup.KeyedTarget
import com.markfoundry.gallery.backup.MemoryLedger
import com.markfoundry.gallery.backup.Phone
import com.markfoundry.gallery.backup.SourceReader
import com.markfoundry.gallery.backup.cloud.library.Link
import com.markfoundry.gallery.domain.BackupArrangement
import com.markfoundry.gallery.domain.BackupSource
import com.markfoundry.gallery.net.FakeS3Server
import com.markfoundry.gallery.net.FakeS3Server.Fault
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.time.ZoneId
import java.util.Locale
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
 * Skipping files the bucket holds already (docs/DEDUP.md, docs/CLOUD_BACKUP.md 13.14): the real engine, target, client and library index against
 * the signature-checking fake. A "twin" is a file with exactly another's bytes in another folder, under another name and time (a copy made with a
 * cable, or the same photo on another phone), so its id is another and only its hash can find the copy.
 */
class DuplicatesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = Phone()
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

    private fun sha(b: ByteArray) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest(b))

    private fun rows(l: BackupLedger = ledger) = l.records(rig.targetId)

    private fun pathOf(s: BackupSource, l: BackupLedger = ledger) = rows(l).getValue(s.key).destPath

    private fun requestsNaming(id: String) = rig.server.requests.filter { id in it.key }

    private fun await(latch: CountDownLatch) = latch.await(10, TimeUnit.SECONDS)

    // ------------------------------------------------------------------------------------------------------------- across runs

    @Test
    fun aFileWhoseBytesTheBucketHoldsIsRecordedAsHeldByThatObjectAndNothingOfItIsSent() {
        val a = phone.add(1, size = 3000)
        assertEquals(1, engine(skipping()).run(listOf(a)).copied)
        val idA = rig.idOf(a)
        val b = twin(2, a)
        val heads = rig.server.requests("HEAD", "o/$idA").size
        val r = engine(skipping()).run(listOf(a, b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(0, r.copied)
        assertEquals(1, r.duplicates)
        assertEquals(3000L, r.duplicateBytes)
        assertEquals(0, r.remaining)
        assertEquals("one object, the first copy's", listOf("o/$idA"), rig.objectKeys())
        assertTrue("no thumbnail, no object, not even a look for its own id beyond the first", requestsNaming(rig.idOf(b)).all { it.method == "HEAD" })
        assertEquals("its row names the object that holds its bytes", "o/$idA", pathOf(b))
        assertEquals("the object was seen whole before the row was written", heads + 1, rig.server.requests("HEAD", "o/$idA").size)
        assertEquals("its hash is kept with its size and time", sha(phone.content(2)), ledger.hashes(rig.targetId).getValue(b.key).sha256)
        assertEquals("no index entry is added for it: the bucket's list names the first copy only", listOf(idA), rig.indexEntries().map { it.id })
        assertEquals("1 file was already in the bucket and was skipped (3.0 KB).", BackupMessages.finish(r, "", Locale.UK, cloud = true)!!.body)
        // Backed up as the ledger is read: the next run has nothing to do, and reads nothing of it.
        val opens = phone.opens.count { it == 2L }
        val again = engine(skipping()).run(listOf(a, b))
        assertEquals(0, again.copied + again.duplicates + again.remaining)
        assertEquals(opens, phone.opens.count { it == 2L })
    }

    @Test
    fun aNewPhoneWithTheSameFilesUploadsNoneOfThemAndOneListingAnswersForEvery() {
        val sources = (1L..4L).map { phone.add(it, size = 1000 + it.toInt()) }
        engine(skipping()).run(sources)
        val objects = rig.objectKeys()
        // The second phone: its own ledger, the same photos copied over (other folder, name and time).
        val copies = sources.mapIndexed { i, s -> twin(10L + i, s, path = "DCIM/FromOldPhone/") }
        val second = MemoryLedger()
        val heads = rig.server.requests("HEAD", "o/").size
        val r = engine(skipping(), second).run(copies)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(4, r.duplicates)
        assertEquals(0, r.copied)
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
        val r = engine(skipping(uploads = 3)).run(twins + other)
        assertEquals(BackupEnd.Complete, r.end)
        assertTrue("the other file went while the first twin was held", otherWhileHeld.get())
        assertEquals(2, r.copied)
        assertEquals(2, r.duplicates)
        assertEquals(10_000L, r.duplicateBytes)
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
        assertEquals("its kept hash is used: read once, for the upload", opens + 1, phone.opens.count { it == 2L })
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
    fun aFileWhoseOwnObjectIsLostIsUploadedUnderItsOwnIdEvenWithAnotherCopyThere() {
        val a = phone.add(1, size = 2600)
        engine(skipping()).run(listOf(a))
        val idA = rig.idOf(a)
        // Another phone, with the switch off, stored the same bytes under its own id.
        val b = twin(2, a)
        engine(rig.target(), MemoryLedger()).run(listOf(b))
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
                BackupEngine(rig.target(), l, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(phone.add(9, size = 50)))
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
        assertEquals(sha(phone.content(w.mediaId)), ledger.hashes(rig.targetId).getValue(w.key).sha256)
        assertEquals("o/" + rig.idOf(now), pathOf(now))
    }

    @Test
    fun aFileEditedWhileItIsHashedIsNeverTakenForACopyOfWhatWasRead() {
        val a = phone.add(1, size = 2048)
        engine(skipping()).run(listOf(a))
        val b = twin(2, a)
        // The read has the old bytes (a's); the file is written over, same size, a minute newer, as it is read.
        val once = AtomicBoolean(false)
        val reader = Watched(phone) {
            if (once.compareAndSet(false, true)) phone.edit(2, phone.content(2).copyOf().also { it[0] = (it[0] + 1).toByte() }, b.modifiedMs + 60_000)
        }
        val r = engine(skipping(), reader = reader).run(listOf(b))
        assertEquals(0, r.duplicates)
        assertEquals("it goes as before", 1, r.copied)
        assertTrue("no hash of it is kept", ledger.hashes(rig.targetId).keys.none { it == b.key })
        assertEquals("o/" + rig.idOf(b), pathOf(b))
    }

    @Test
    fun aDuplicateEditedLaterIsHashedAgainAndUploadedAsItIsNow() {
        val a = phone.add(1, size = 1500)
        engine(skipping()).run(listOf(a))
        val b = twin(2, a)
        assertEquals(1, engine(skipping()).run(listOf(a, b)).duplicates)
        val old = ledger.hashes(rig.targetId).getValue(b.key)
        phone.edit(2, phone.content(2).copyOf().also { it[0] = (it[0] + 1).toByte() }, b.modifiedMs + 5_000)
        val now = b.copy(modifiedMs = b.modifiedMs + 5_000)
        val r = engine(skipping()).run(listOf(a, now))
        assertEquals("the kept hash is of another size or time: never trusted", 1, r.copied)
        assertEquals(0, r.duplicates)
        val kept = ledger.hashes(rig.targetId).getValue(b.key)
        assertEquals(now.modifiedMs, kept.modifiedMs)
        assertEquals(sha(phone.content(2)), kept.sha256)
        assertTrue(kept.sha256 != old.sha256)
        assertEquals("o/" + rig.idOf(now), pathOf(now))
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
        assertEquals(sha(phone.content(2)), fresh.hashes(rig.targetId).getValue(b.key).sha256)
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
        assertTrue(ledger.hashes(rig.targetId).isEmpty())
        assertTrue("nothing of it was sent", requestsNaming(rig.idOf(big)).none { it.method != "HEAD" })
        assertTrue(rig.objectKeys().isEmpty())
    }

    // ------------------------------------------------------------------------------------------------------------- as before

    @Test
    fun aListThatCannotBeReadNowUploadsEveryFileAsBeforeAndHashesNone() {
        for (how in listOf("offline", "segments fail")) {
            CloudRig(tmp.newFolder()).use { rig ->
                rig.writeRepo()
                val a = phone.add(1, size = 1200)
                BackupEngine(rig.target(), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(a))
                // The list was saved by an earlier read, and a later backup added a segment it has not seen: what was saved is not used alone.
                rig.contents().read()
                BackupEngine(rig.target(), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(phone.add(3, size = 700)))
                val b = twin(2, a)
                val contents = if (how == "offline") rig.contents(link = { Link.NONE }) else rig.contents()
                if (how != "offline") rig.server.inject(times = 1000, fault = Fault.Status(500, "InternalError")) { it.method == "GET" && it.key.startsWith("x/") && !it.has("list-type") }
                val l = MemoryLedger()
                val opens = phone.opens.size
                val r = BackupEngine(rig.target(contents = contents), l, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(b))
                assertEquals(how, BackupEnd.Complete, r.end)
                assertEquals(1, r.copied)
                assertEquals(0, r.duplicates)
                assertEquals(3, rig.objectKeys().size)
                assertEquals("read once, for the upload", opens + 1, phone.opens.size)
                assertTrue(l.hashes(rig.targetId).isEmpty())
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
    fun withTheSwitchOffNothingIsReadOrHashedAndEveryFileIsUploaded() {
        val a = phone.add(1, size = 1300)
        engine(rig.target()).run(listOf(a))
        val b = twin(2, a)
        val r = engine(rig.target()).run(listOf(a, b))
        assertEquals(1, r.copied)
        assertEquals(0, r.duplicates)
        assertEquals(2, rig.objectKeys().size)
        assertEquals("each file read once, for its upload", listOf(1L, 2L), phone.opens)
        assertTrue(ledger.hashes(rig.targetId).isEmpty())
        assertTrue("the list is not read for it", rig.server.requests("GET").none { it.key.startsWith("x/") && !it.has("list-type") })
    }

    @Test
    fun aPhoneThatGivesOnlyAViewWithoutTheLocationHashesNothing() {
        val a = phone.add(1, size = 1400)
        engine(skipping()).run(listOf(a))
        val b = twin(2, a)
        phone.readsOriginals = false
        val reads = AtomicInteger()
        val list = rig.contents()
        val counted = object : ContentSource {
            override fun read() = list.read().also { reads.incrementAndGet() }

            override fun close() = list.close()
        }
        val r = engine(rig.target(contents = counted)).run(listOf(b))
        assertEquals(1, r.copied)
        assertEquals(0, r.duplicates)
        assertTrue(ledger.hashes(rig.targetId).keys.none { it == b.key })
        assertEquals("the bucket's list is not read for a run that cannot hash", 0, reads.get())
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
    private class Watched(private val phone: Phone, private val onRead: () -> Unit) : SourceReader {
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        val reads = AtomicInteger()

        override val readsOriginals = true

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
