package com.markfoundry.gallery.backup

import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupRemoved
import com.markfoundry.sealedbucket.domain.BackupRun
import com.markfoundry.sealedbucket.domain.BackupSkip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

/** The ledger a visit made on the main thread is given: opened at its first question, once, and every question passed on as it was asked. */
class LedgerOnUseTest {
    private val record = BackupRecord("DCIM/a.jpg", 1, 2, "2026/12/a.jpg", 3)
    private val run = BackupRun(4, 5, 6, 0, true)
    private val skip = BackupSkip("DCIM/b.mov", 7, 8, "too big", 9)
    private val gone = BackupRemoved("DCIM/d.jpg", 1, 2, "o/aa", 3)
    private val finish = BackupFinish(BackupResult(BackupEnd.Stopped, 1, 0, 0, 0, 0), 10)

    /** A ledger that writes down each question and what it was asked, answers with the values above and has no room. */
    private inner class Asked : BackupLedger {
        val calls = ArrayList<String>()

        override fun records(target: String): Map<String, BackupRecord> = mapOf(record.key to record).also { calls += "records $target" }

        override fun record(target: String, record: BackupRecord) {
            calls += "record $target ${record.key}"
        }

        override fun lastRun(target: String): BackupRun? = run.also { calls += "lastRun $target" }

        override fun setLastRun(target: String, run: BackupRun) {
            calls += "setLastRun $target ${run.finishedMs}"
        }

        override fun skipped(target: String): Map<String, BackupSkip> = mapOf(skip.key to skip).also { calls += "skipped $target" }

        override fun skip(target: String, skip: BackupSkip) {
            calls += "skip $target ${skip.key}"
        }

        override fun lastFinish(target: String): BackupFinish? = finish.also { calls += "lastFinish $target" }

        override fun setFinish(target: String, finish: BackupFinish) {
            calls += "setFinish $target ${finish.atMs}"
        }

        override fun markFinishShown(target: String, atMs: Long) {
            calls += "markFinishShown $target $atMs"
        }

        override fun hasRoom(): Boolean = false.also { calls += "hasRoom" }

        override fun clear(target: String) {
            calls += "clear $target"
        }

        override fun forget(target: String, key: String) {
            calls += "forget $target $key"
        }

        override fun removed(target: String): Map<String, BackupRemoved> = mapOf(gone.key to gone).also { calls += "removed $target" }

        override fun markRemoved(target: String, dest: String, atMs: Long): Int = 3.also { calls += "markRemoved $target $dest $atMs" }

        override fun recordRemoved(target: String, removed: BackupRemoved) {
            calls += "recordRemoved $target ${removed.key}"
        }

        override fun unremove(target: String, dest: String): Int = 2.also { calls += "unremove $target $dest" }
    }

    @Test
    fun theLedgerIsOpenedAtItsFirstQuestionOnceAndNotWhenItIsMade() {
        var opened = 0
        val real = Asked()
        val ledger = LedgerOnUse {
            opened++
            real
        }
        assertEquals("made, not opened", 0, opened)
        assertEquals(mapOf(record.key to record), ledger.records("t"))
        assertEquals(1, opened)
        ledger.lastRun("t")
        ledger.hasRoom()
        assertEquals("opened once", 1, opened)
    }

    @Test
    fun everyQuestionIsPassedOnAsItWasAskedTheDefaultToo() {
        val real = Asked()
        val ledger = LedgerOnUse { real }
        assertEquals(mapOf(record.key to record), ledger.records("t1"))
        ledger.record("t2", record)
        assertSame(run, ledger.lastRun("t3"))
        ledger.setLastRun("t4", run)
        assertEquals(mapOf(skip.key to skip), ledger.skipped("t5"))
        ledger.skip("t6", skip)
        assertSame(finish, ledger.lastFinish("t7"))
        ledger.setFinish("t8", finish)
        ledger.markFinishShown("t9", 11)
        assertFalse("the real ledger has no room", ledger.hasRoom())
        ledger.clear("t10")
        ledger.forget("t11", "DCIM/c.jpg")
        assertEquals(mapOf(gone.key to gone), ledger.removed("t12"))
        assertEquals(3, ledger.markRemoved("t13", "o/aa", 12))
        ledger.recordRemoved("t14", gone)
        assertEquals(2, ledger.unremove("t15", "o/bb"))
        val asked = listOf(
            "records t1", "record t2 DCIM/a.jpg", "lastRun t3", "setLastRun t4 4", "skipped t5", "skip t6 DCIM/b.mov", "lastFinish t7",
            "setFinish t8 10", "markFinishShown t9 11", "hasRoom", "clear t10", "forget t11 DCIM/c.jpg",
            "removed t12", "markRemoved t13 o/aa 12", "recordRemoved t14 DCIM/d.jpg", "unremove t15 o/bb",
        )
        assertEquals(asked, real.calls)
    }

    /** The app's stores make it over the process's one ledger, and the phone's library host is given it (it sees 1 match of each). */
    @Test
    fun theLibraryHostIsGivenTheLedgerAtItsFirstQuestion() {
        fun file(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)
        fun count(text: String, needle: String) = Regex(Regex.escape(needle)).findAll(text).count()
        assertEquals(1, count(file("backup/BackupStores.kt"), "return LedgerOnUse { ledger(app) }"))
        val phone = file("ui/cloudlib/PhoneLibrary.kt")
        assertEquals(1, count(phone, "ledger = BackupStores.ledgerOnUse(app),"))
        assertEquals(0, count(phone, "BackupStores.ledger("))
    }
}
