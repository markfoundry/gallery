package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.restore.FakeRestorePhone
import com.markfoundry.sealedbucket.backup.cloud.restore.LocalMatch
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneRow
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneSide
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone's own copy of a bucket object (docs/CLOUD_BACKUP.md section 13.9): found by the ledger (a restored file) or by the id a backup would give
 * a library file now, then checked again (gone, edited, in Trash: not the object), and the same as LocalMatch's cheap tiers on random libraries.
 */
class PhoneCopiesTest {
    private val keys = CloudKeys(CloudRepo.newMaster())
    private val idOf: (BackupSource) -> String = { CloudKeys.hex(keys.id(it.key, it.sizeBytes, it.modifiedMs)) }
    private val phone = FakeRestorePhone()
    private val records = HashMap<String, BackupRecord>()
    private var recordReads = 0

    private fun copies(p: FakeRestorePhone = phone) = PhoneCopies(p, { recordReads++; HashMap(records) }, idOf) { "content://media/external/images/media/${it.mediaId}" }

    private fun sourceOf(mediaId: Long): BackupSource = phone.sources().single { it.mediaId == mediaId }

    private fun bytes(n: Int, size: Int = 100) = Random(n).nextBytes(size)

    @Test
    fun aFileABackupWouldFileUnderTheIdIsItsCopy() {
        val row = phone.add("IMG_1.jpg", bytes(1))
        val id = idOf(sourceOf(row.mediaId))
        assertEquals("content://media/external/images/media/${row.mediaId}", copies().uriOf(id))
        assertNull("another id", copies().uriOf("%064x".format(7)))
    }

    @Test
    fun aRestoredFileIsFoundByItsLedgerRowThoughItsOwnIdIsAnother() {
        // A restore gives a file today's modified time: its own id is not the object's, its ledger row names the object.
        val row = phone.add("IMG_2.jpg", bytes(2), modifiedMs = 1_800_000_000_000L)
        val s = sourceOf(row.mediaId)
        val objectId = "%064x".format(42)
        records[s.key] = BackupRecord(s.key, s.sizeBytes, s.modifiedMs, "o/$objectId", 1L)
        assertEquals("content://media/external/images/media/${row.mediaId}", copies().uriOf(objectId))
        // Edited since (another size or time): the ledger row is of the file as it was, so the object is not this file any more.
        phone.edit(row.mediaId, bytes(3, size = 120), modifiedMs = 1_800_000_100_000L)
        assertNull(copies().uriOf(objectId))
    }

    @Test
    fun aFileThatWentOrChangedOrWentToTrashSinceTheLibraryWasReadIsNotTheObject() {
        val row = phone.add("IMG_3.jpg", bytes(4))
        val id = idOf(sourceOf(row.mediaId))
        val c = copies()
        assertEquals("content://media/external/images/media/${row.mediaId}", c.uriOf(id))
        // The library was read once; each look reads the row again.
        phone.item(row.mediaId).row = row.copy(modifiedMs = row.modifiedMs + 1000)
        assertNull("its time changed", c.uriOf(id))
        phone.item(row.mediaId).row = row.copy(sizeBytes = row.sizeBytes + 1)
        assertNull("its size changed", c.uriOf(id))
        phone.item(row.mediaId).row = row.copy(trashed = true)
        assertNull("in Trash", c.uriOf(id))
        phone.item(row.mediaId).row = row
        assertEquals("back as it was", "content://media/external/images/media/${row.mediaId}", c.uriOf(id))
        phone.items.remove(row.mediaId)
        assertNull("gone", c.uriOf(id))
    }

    @Test
    fun aSessionLooksAtTheLibraryOnceAndMakesEachIdOnceForItsCopiesAndItsMarks() {
        val rows = (1..5).map { phone.add("IMG_$it.jpg", bytes(10 + it)) }
        var reads = 0
        var ids = 0
        val counting = object : PhoneSide by phone {
            override fun library(): List<BackupSource> = phone.library().also { reads++ }
        }
        val session = SessionPhone({ counting }, { HashMap(records) }, { ids++; idOf(it) }, { "content://media/external/images/media/${it.mediaId}" }, clock = { 0L })
        val id = idOf(sourceOf(rows[2].mediaId))
        assertEquals("content://media/external/images/media/${rows[2].mediaId}", session.copies.uriOf(id))
        val match = session.match()!!
        assertTrue(match.isHereCheaply(id))
        assertEquals("one read of the library a look", 1, reads)
        assertEquals("one id a file", 5, ids)
    }

    /** Reads again only when the test runs them. */
    private class Later : (Runnable) -> Unit {
        val queue = ArrayList<Runnable>()

        override fun invoke(work: Runnable) {
            queue += work
        }

        fun runAll() {
            val now = queue.toList()
            queue.clear()
            now.forEach { it.run() }
        }
    }

    /** A file a restore put on the phone with today's modified time, and the ledger row naming [objectId]. */
    private fun restore(name: String, n: Int, objectId: String): PhoneRow {
        val row = phone.add(name, bytes(n), modifiedMs = 1_800_000_000_000L + n * 1000L)
        val s = sourceOf(row.mediaId)
        records[s.key] = BackupRecord(s.key, s.sizeBytes, s.modifiedMs, "o/$objectId", 1L)
        return row
    }

    @Test
    fun anAgedLookStillAnswersAtOnceWhileOneReadAgainReplacesIt() {
        val kept = phone.add("IMG_1.jpg", bytes(31))
        val keptId = idOf(sourceOf(kept.mediaId))
        var clock = 1_000L
        var ids = 0
        var reads = 0
        val counting = object : PhoneSide by phone {
            override fun library(): List<BackupSource> = phone.library().also { reads++ }
        }
        val later = Later()
        val session = SessionPhone({ counting }, { HashMap(records) }, { ids++; idOf(it) }, { "content://media/external/images/media/${it.mediaId}" }, { clock }, later)
        val objectId = "%064x".format(77)
        assertNull(session.copies.uriOf(objectId))
        assertFalse(session.match()!!.isHereCheaply(objectId))
        val restored = restore("IMG_2.jpg", 32, objectId)
        clock += SessionPhone.FRESH_MS - 1
        assertNull("the look is not 20 s old yet", session.copies.uriOf(objectId))
        assertTrue(later.queue.isEmpty())
        clock += 1
        // Due: the question answers from the look in use, at once, and one read again is started elsewhere.
        assertNull(session.copies.uriOf(objectId))
        assertEquals("content://media/external/images/media/${kept.mediaId}", session.copies.uriOf(keptId))
        assertEquals("one read again", 1, later.queue.size)
        // The marks never wait for a read they did not start: the look in use answers.
        assertFalse(session.match()!!.isHereCheaply(objectId))
        // A read again that takes longer than another 20 s is still the one.
        clock += SessionPhone.FRESH_MS
        assertNull(session.copies.uriOf(objectId))
        assertEquals(1, later.queue.size)
        assertEquals("nothing read on the questions' threads", 1, reads)
        later.runAll()
        assertEquals("content://media/external/images/media/${restored.mediaId}", session.copies.uriOf(objectId))
        assertTrue(session.match()!!.isHereCheaply(objectId))
        assertEquals(2, reads)
        assertEquals("each file's id is made once across the looks", 2, ids)
    }

    @Test
    fun theMarksReadADueLookAgainThemselvesAndTheCopiesShareIt() {
        phone.add("IMG_1.jpg", bytes(41))
        var clock = 1_000L
        val later = Later()
        val session = SessionPhone({ phone }, { HashMap(records) }, idOf, { "content://media/external/images/media/${it.mediaId}" }, { clock }, later)
        val objectId = "%064x".format(78)
        assertFalse(session.match()!!.isHereCheaply(objectId))
        val restored = restore("IMG_2.jpg", 42, objectId)
        clock += SessionPhone.FRESH_MS
        assertTrue("the phone as it is now", session.match()!!.isHereCheaply(objectId))
        assertTrue("on the marks' own thread", later.queue.isEmpty())
        assertEquals("content://media/external/images/media/${restored.mediaId}", session.copies.uriOf(objectId))
        assertTrue(later.queue.isEmpty())
    }

    @Test
    fun aReadAgainThatFailsKeepsTheLookInUseAndIsTriedOnceDueAgain() {
        val kept = phone.add("IMG_1.jpg", bytes(51))
        val keptId = idOf(sourceOf(kept.mediaId))
        var clock = 1_000L
        val later = Later()
        val session = SessionPhone({ phone }, { HashMap(records) }, idOf, { "content://media/external/images/media/${it.mediaId}" }, { clock }, later)
        assertEquals("content://media/external/images/media/${kept.mediaId}", session.copies.uriOf(keptId))
        phone.libraryFails = true
        clock += SessionPhone.FRESH_MS
        session.copies.uriOf(keptId)
        later.runAll()
        assertEquals("the look in use stays", "content://media/external/images/media/${kept.mediaId}", session.copies.uriOf(keptId))
        assertTrue("not tried again before it is due again", later.queue.isEmpty())
        // The marks' own read again fails the same way: the look in use answers, never null.
        clock += SessionPhone.FRESH_MS
        assertTrue(session.match()!!.isHereCheaply(keptId))
        val objectId = "%064x".format(79)
        phone.libraryFails = false
        val restored = restore("IMG_2.jpg", 52, objectId)
        clock += SessionPhone.FRESH_MS
        assertNull(session.copies.uriOf(objectId))
        assertEquals("tried again once due", 1, later.queue.size)
        later.runAll()
        assertEquals("content://media/external/images/media/${restored.mediaId}", session.copies.uriOf(objectId))
    }

    @Test
    fun aReadAgainThatThrowsAnythingKeepsTheLookAndNeverThrowsOnItsThread() {
        // On the phone a throw on the read again's own thread would end the app: a ledger that fails (LedgerFull) and a phone that refuses.
        val kept = phone.add("IMG_1.jpg", bytes(71))
        val keptId = idOf(sourceOf(kept.mediaId))
        var ledgerReads = 0
        var refuse = false
        val refusing = object : PhoneSide by phone {
            override fun library(): List<BackupSource> = if (refuse) throw SecurityException("no access") else phone.library()
        }
        var clock = 1_000L
        val later = Later()
        val session = SessionPhone({ refusing }, { if (++ledgerReads > 1 && !refuse) throw LedgerFull() else HashMap(records) }, idOf, { "content://media/external/images/media/${it.mediaId}" }, { clock }, later)
        assertEquals("content://media/external/images/media/${kept.mediaId}", session.copies.uriOf(keptId))
        for (round in 1..2) {
            refuse = round == 2
            clock += SessionPhone.FRESH_MS
            session.copies.uriOf(keptId)
            assertEquals("round $round", 1, later.queue.size)
            later.runAll()
            assertEquals("round $round: the look in use stays", "content://media/external/images/media/${kept.mediaId}", session.copies.uriOf(keptId))
            clock += SessionPhone.FRESH_MS
            assertTrue("round $round: the marks' own read too", session.match()!!.isHereCheaply(keptId))
        }
    }

    @Test
    fun aSlowReadAgainHoldsNoQuestionAndTheFirstLookIsReadOnce() {
        val kept = phone.add("IMG_1.jpg", bytes(61))
        val keptId = idOf(sourceOf(kept.mediaId))
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val stuck = java.util.concurrent.CountDownLatch(1)
        val inRead = java.util.concurrent.CountDownLatch(1)
        val slow = object : PhoneSide by phone {
            override fun library(): List<BackupSource> {
                reads.incrementAndGet()
                inRead.countDown()
                stuck.await(10, java.util.concurrent.TimeUnit.SECONDS)
                return phone.library()
            }
        }
        var clock = 1_000L
        val session = SessionPhone({ slow }, { HashMap(records) }, idOf, { "content://media/external/images/media/${it.mediaId}" }, { clock }, { r -> kotlin.concurrent.thread { r.run() } })
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            // Two first questions at once: one read, the other waits for it (the one wait there is).
            val a = pool.submit<String?> { session.copies.uriOf(keptId) }
            assertTrue(inRead.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val b = pool.submit<String?> { session.copies.uriOf(keptId) }
            Thread.sleep(100)
            assertFalse(b.isDone)
            stuck.countDown()
            assertEquals("content://media/external/images/media/${kept.mediaId}", a.get(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("content://media/external/images/media/${kept.mediaId}", b.get(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(1, reads.get())
        } finally {
            stuck.countDown()
            pool.shutdownNow()
        }
        // A read again stuck in the phone: the questions and the marks answer from the look in use meanwhile.
        val held = java.util.concurrent.CountDownLatch(1)
        val inHeld = java.util.concurrent.CountDownLatch(1)
        val holding = object : PhoneSide by phone {
            var calls = 0
            override fun library(): List<BackupSource> {
                if (++calls > 1) {
                    inHeld.countDown()
                    held.await(10, java.util.concurrent.TimeUnit.SECONDS)
                }
                return phone.library()
            }
        }
        val third = SessionPhone({ holding }, { HashMap(records) }, idOf, { "content://media/external/images/media/${it.mediaId}" }, { clock }, { r -> kotlin.concurrent.thread { r.run() } })
        val questions = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            assertEquals("content://media/external/images/media/${kept.mediaId}", third.copies.uriOf(keptId))
            clock += SessionPhone.FRESH_MS
            assertEquals("content://media/external/images/media/${kept.mediaId}", questions.submit<String?> { third.copies.uriOf(keptId) }.get(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(inHeld.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("content://media/external/images/media/${kept.mediaId}", questions.submit<String?> { third.copies.uriOf(keptId) }.get(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(questions.submit<Boolean> { third.match()!!.isHereCheaply(keptId) }.get(2, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            held.countDown()
            questions.shutdownNow()
        }
    }

    @Test
    fun aReadAgainRunsOnADaemonThreadOfLowPriorityNeverTheCallers() {
        val seen = java.util.concurrent.CompletableFuture<Thread>()
        SessionPhone.onLowThread { seen.complete(Thread.currentThread()) }
        val t = seen.get(5, java.util.concurrent.TimeUnit.SECONDS)
        assertFalse(t === Thread.currentThread())
        assertTrue(t.isDaemon)
        assertEquals(Thread.MIN_PRIORITY, t.priority)
        assertEquals("cloud-phone-look", t.name)
        // A session's own read again goes there.
        var clock = 0L
        val readers = java.util.concurrent.CopyOnWriteArrayList<Thread>()
        val watching = object : PhoneSide by phone {
            override fun library(): List<BackupSource> = phone.library().also { readers += Thread.currentThread() }
        }
        val session = SessionPhone({ watching }, { emptyMap() }, idOf, { "x" }, { clock })
        session.copies.uriOf("%064x".format(1))
        clock += SessionPhone.FRESH_MS
        session.copies.uriOf("%064x".format(1))
        val until = System.currentTimeMillis() + 5_000
        while (readers.size < 2 && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(2, readers.size)
        assertEquals("cloud-phone-look", readers[1].name)
    }

    @Test
    fun aSessionsMarksAskThePhoneAgainAfterAFailureAndAFailingLedgerIsNoMatch() {
        val row = phone.add("IMG_6.jpg", bytes(16))
        phone.libraryFails = true
        var clock = 1_000L
        val session = SessionPhone({ phone }, { HashMap(records) }, idOf, { "x" }, { clock })
        assertNull(session.match())
        phone.libraryFails = false
        clock += SessionPhone.FRESH_MS
        assertTrue(session.match()!!.isHereCheaply(idOf(sourceOf(row.mediaId))))
        assertNull(SessionPhone({ phone }, { throw LedgerFull() }, idOf, { "x" }).match())
    }

    @Test
    fun aFirstLookThatFailedIsNotAskedAgainForTwentySecondsAndABrokenLedgerFailsBeforeTheLibrary() {
        val row = phone.add("IMG_7.jpg", bytes(17))
        val id = idOf(sourceOf(row.mediaId))
        var libraryReads = 0
        var ledgerReads = 0
        var broken = true
        val counting = object : PhoneSide by phone {
            override fun library(): List<BackupSource> = phone.library().also { libraryReads++ }
        }
        var clock = 1_000L
        val session = SessionPhone({ counting }, { ledgerReads++; if (broken) throw LedgerFull() else HashMap(records) }, idOf, { "content://media/external/images/media/${it.mediaId}" }, { clock })
        // Every tile of the visit asks: one read of the ledger, none of the library, and the rest answer at once (not known).
        repeat(5) { assertNull(session.copies.uriOf(id)) }
        assertNull(session.match())
        assertEquals(1, ledgerReads)
        assertEquals("a broken ledger fails before the library is read", 0, libraryReads)
        broken = false
        clock += SessionPhone.FRESH_MS - 1
        assertNull(session.copies.uriOf(id))
        assertEquals(1, ledgerReads)
        clock += 1
        assertEquals("content://media/external/images/media/${row.mediaId}", session.copies.uriOf(id))
        assertEquals(2, ledgerReads)
        assertEquals(1, libraryReads)
    }

    @Test
    fun aReadAgainThatRunsOutOfMemoryOrCannotStartLeavesTheSessionAbleToReadAgain() {
        val kept = phone.add("IMG_8.jpg", bytes(18))
        val keptId = idOf(sourceOf(kept.mediaId))
        val address = "content://media/external/images/media/${kept.mediaId}"
        var clock = 1_000L
        var ledgerReads = 0
        val later = Later()
        // The maps of a big library do not fit once: on the read again's own thread that must not end the app.
        val session = SessionPhone({ phone }, { if (++ledgerReads == 2) throw OutOfMemoryError("maps") else HashMap(records) }, idOf, { "content://media/external/images/media/${it.mediaId}" }, { clock }, later)
        assertEquals(address, session.copies.uriOf(keptId))
        clock += SessionPhone.FRESH_MS
        assertEquals(address, session.copies.uriOf(keptId))
        later.runAll()
        assertEquals("the look in use stays", address, session.copies.uriOf(keptId))
        clock += SessionPhone.FRESH_MS
        session.copies.uriOf(keptId)
        assertEquals("read again once due", 1, later.queue.size)
        later.runAll()
        assertEquals(3, ledgerReads)
        // A thread that cannot start: the question still answers, and the next due one starts a read again.
        var starts = 0
        val failingFirst: (Runnable) -> Unit = { r -> if (++starts == 1) throw OutOfMemoryError("unable to create native thread") else later(r) }
        val other = SessionPhone({ phone }, { HashMap(records) }, idOf, { "content://media/external/images/media/${it.mediaId}" }, { clock }, failingFirst)
        assertEquals(address, other.copies.uriOf(keptId))
        clock += SessionPhone.FRESH_MS
        assertEquals(address, other.copies.uriOf(keptId))
        clock += SessionPhone.FRESH_MS
        other.copies.uriOf(keptId)
        assertEquals(1, later.queue.size)
    }

    @Test
    fun aReadAgainMakesTheCopiesMapsOnItsThreadNeverOnTheFirstQuestionAfter() {
        val kept = phone.add("IMG_9.jpg", bytes(19))
        val keptId = idOf(sourceOf(kept.mediaId))
        // The library as each read gave it, and the threads that went through it.
        val walked = java.util.concurrent.CopyOnWriteArrayList<Pair<Int, Thread>>()
        var reads = 0
        val watching = object : PhoneSide by phone {
            override fun library(): List<BackupSource> {
                val n = ++reads
                val list = phone.library()
                return object : AbstractList<BackupSource>() {
                    override val size get() = list.size
                    override fun get(index: Int) = list[index]
                    override fun iterator(): Iterator<BackupSource> = list.iterator().also { walked += n to Thread.currentThread() }
                }
            }
        }
        var clock = 1_000L
        val later = Later()
        val session = SessionPhone({ watching }, { HashMap(records) }, idOf, { "content://media/external/images/media/${it.mediaId}" }, { clock }, later)
        assertEquals("content://media/external/images/media/${kept.mediaId}", session.copies.uriOf(keptId))
        clock += SessionPhone.FRESH_MS
        session.copies.uriOf(keptId)
        val reader = kotlin.concurrent.thread { later.runAll() }
        reader.join(5_000)
        walked.clear()
        assertEquals("content://media/external/images/media/${kept.mediaId}", session.copies.uriOf(keptId))
        assertTrue(session.match()!!.isHereCheaply(keptId))
        assertEquals(2, reads)
        assertEquals("no map of the new look made on a question's thread", emptyList<Pair<Int, Thread>>(), walked.filter { it.first == 2 })
    }

    @Test
    fun aSessionClosedDuringItsFirstLookIsNoMatchAndNoCopyNeverAThrow() {
        val rows = (1..4).map { phone.add("IMG_$it.jpg", bytes(20 + it)) }
        val id = idOf(sourceOf(rows[3].mediaId))
        // Home pressed during the first look: the reader closes, and every id made after the second throws as a closed reader does.
        fun closing(): (BackupSource) -> String {
            var made = 0
            return { s -> if (++made > 2) throw InterruptedIOException("the reader is closed") else idOf(s) }
        }
        val marksFirst = SessionPhone({ phone }, { HashMap(records) }, closing(), { "content://media/external/images/media/${it.mediaId}" })
        assertNull(marksFirst.match())
        assertNull(marksFirst.copies.uriOf(id))
        val copiesFirst = SessionPhone({ phone }, { HashMap(records) }, closing(), { "content://media/external/images/media/${it.mediaId}" })
        assertNull(copiesFirst.copies.uriOf(id))
        assertNull(copiesFirst.match())
        // A phone that refuses (its permission taken back meanwhile): not on the phone either.
        val refusing = object : FakeRestorePhone() {
            override fun library(): List<BackupSource> = throw SecurityException("no access")
        }
        val refused = SessionPhone({ refusing }, { HashMap(records) }, idOf, { "x" })
        assertNull(refused.match())
        assertNull(refused.copies.uriOf(id))
    }

    @Test
    fun aLedgerThatCannotBeReadMeansNothingIsOnThePhoneNotAFailureOfTheScreen() {
        val row = phone.add("IMG_5.jpg", bytes(6))
        val id = idOf(sourceOf(row.mediaId))
        val c = PhoneCopies(phone, { throw LedgerFull() }, idOf) { "content://media/external/images/media/${it.mediaId}" }
        assertNull(c.uriOf(id))
    }

    @Test
    fun aPhoneThatCannotBeAskedNowHasNothingOnItAndIsAskedAgainAtTheNextLook() {
        val row = phone.add("IMG_4.jpg", bytes(5))
        val id = idOf(sourceOf(row.mediaId))
        phone.libraryFails = true
        val c = copies()
        assertNull(c.uriOf(id))
        phone.libraryFails = false
        assertEquals("a failure is not kept (MediaStore busy a moment)", "content://media/external/images/media/${row.mediaId}", c.uriOf(id))
        // A row that cannot be read is not the file either.
        val failing = object : FakeRestorePhone() {
            override fun row(row: com.markfoundry.sealedbucket.backup.cloud.restore.PhoneRow) = throw IOException("no answer")
        }
        val r2 = failing.add("IMG_5.jpg", bytes(6))
        val id2 = idOf(failing.sources().single { it.mediaId == r2.mediaId })
        assertNull(copies(failing).uriOf(id2))
        // Once read, the library and the ledger are kept.
        recordReads = 0
        val once = copies()
        repeat(5) { once.uriOf(id) }
        assertEquals(1, recordReads)
    }

    @Test
    fun aFileOfAPrivateFolderIsItsOwnCopyAsAnyOther() {
        // The screens keep its tile and page covered whatever the source; the engine hands only its address, never its picture.
        val row = phone.add("IMG_6.jpg", bytes(7), folder = "Pictures/Hidden/")
        assertEquals("content://media/external/images/media/${row.mediaId}", copies().uriOf(idOf(sourceOf(row.mediaId))))
    }

    @Test
    fun theTiersAreLocalMatchsCheapOnesOnRandomLibrariesAndLedgers() {
        repeat(200) { round ->
            val rnd = Random(round)
            val p = FakeRestorePhone()
            records.clear()
            val n = 1 + rnd.nextInt(12)
            repeat(n) { i ->
                p.add(if (rnd.nextInt(4) == 0) "IMG_dup.jpg" else "IMG_$i.jpg", bytes(round * 100 + i, size = 10 + rnd.nextInt(3)), folder = if (rnd.nextBoolean()) "DCIM/Camera/" else "Pictures/", modifiedMs = 1_700_000_000_000L + rnd.nextInt(3) * 1000L)
            }
            val sources = p.sources()
            val ids = HashSet<String>()
            for (s in sources) {
                ids += idOf(s)
                when (rnd.nextInt(4)) {
                    // A row as the file is now, of its own object or of another one (a restored file).
                    0 -> records[s.key] = BackupRecord(s.key, s.sizeBytes, s.modifiedMs, "o/" + idOf(s), 1L)
                    1 -> records[s.key] = BackupRecord(s.key, s.sizeBytes, s.modifiedMs, "o/%064x".format(round * 1000 + rnd.nextInt(5)), 1L)
                    // A row of the file as it was before an edit.
                    2 -> records[s.key] = BackupRecord(s.key, s.sizeBytes + 1, s.modifiedMs, "o/%064x".format(round * 1000 + 10 + rnd.nextInt(5)), 1L)
                }
            }
            ids += records.values.map { it.destPath.removePrefix("o/") }
            ids += List(3) { "%064x".format(rnd.nextLong(1, Long.MAX_VALUE)) }
            val match = LocalMatch(p, HashMap(records), idOf)
            val c = copies(p)
            for (id in ids) assertEquals("round $round, $id", match.isHereCheaply(id), c.sourceOf(id) != null)
        }
    }
}
