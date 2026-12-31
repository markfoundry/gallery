package com.markfoundry.gallery.perf

import com.markfoundry.gallery.SourceScan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A worker's step to the foreground: a stop is thrown on, a refusal is logged once and then counted. */
class ForegroundStartTest {
    private var now = 0L
    private val lines = ArrayList<String>()
    private val start = ForegroundStart({ now }) { tag, message, _ -> lines += "$tag $message" }

    private fun refuse(tag: String = "LiveText") = runBlocking { start.attempt(tag, "indexing in the background") { throw IllegalStateException("not allowed") } }

    @Test
    fun inTheForegroundIsTrueAndSaysNothing() {
        assertTrue(runBlocking { start.attempt("LiveText", "indexing in the background") { } })
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun aStopIsThrownOnNotLoggedAsARefusal() {
        // CancellationException is an IllegalStateException: the 1,234 "not allowed now" lines of 12-30 were stopped workers.
        val stop = CancellationException("stopped")
        try {
            runBlocking { start.attempt("LiveText", "indexing in the background") { throw stop } }
            fail("the stop was swallowed")
        } catch (e: CancellationException) {
            assertSame(stop, e)
        }
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun aRefusalIsFalseAndLoggedOnce() {
        assertFalse(refuse())
        assertFalse(refuse())
        assertFalse(refuse())
        assertEquals(listOf("LiveText goForeground: not allowed now, indexing in the background"), lines)
    }

    @Test
    fun aSecurityRefusalIsFalseAndLoggedToo() {
        assertFalse(runBlocking { start.attempt("PeopleScan", "scanning in the background") { throw SecurityException("no") } })
        assertEquals(listOf("PeopleScan goForeground: refused, scanning in the background"), lines)
    }

    @Test
    fun afterTheQuietTimeTheNextRefusalSaysHowManyWereLeftOut() {
        refuse()
        now = ForegroundStart.QUIET_MS - 1
        refuse()
        refuse()
        assertEquals(1, lines.size)
        now = ForegroundStart.QUIET_MS
        refuse()
        assertEquals("LiveText goForeground: not allowed now, indexing in the background (2 more since the last line)", lines.last())
        now = 2 * ForegroundStart.QUIET_MS
        refuse()
        assertEquals("LiveText goForeground: not allowed now, indexing in the background", lines.last())
        assertEquals(3, lines.size)
    }

    @Test
    fun eachWorkerHasItsOwnLine() {
        refuse("LiveText")
        refuse("SmartSearch")
        refuse("LiveText")
        assertEquals(2, lines.size)
    }

    @Test
    fun anythingElseIsNotARefusal() {
        try {
            runBlocking { start.attempt("LiveText", "indexing in the background") { throw IllegalArgumentException("a bug") } }
            fail("an error that is not a refusal was swallowed")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun everyWorkerGoesForegroundThroughThisOne() {
        val catches = Regex("""setForeground\([^\n]*\n[^\n]*\n\s*\} catch \(e: IllegalStateException\)""")
        val own = SourceScan.appFiles().filter { (_, f) -> catches.containsMatchIn(f.readText()) }.map { it.first }
        assertEquals("a worker catches a refused setForeground by hand (a stop would be swallowed): use ForegroundStart.shared.attempt", emptyList<String>(), own.sorted())
        val through = SourceScan.appFiles().filter { (_, f) -> "ForegroundStart.shared.attempt(" in f.readText() }.map { it.first }
        assertEquals(10, through.size)
        // The backup and the restore too: a stop while Android is asked must not go on as a run in the background, or as a refusal.
        assertTrue(through.containsAll(listOf("backup/BackupWorker.kt", "backup/cloud/restore/RestoreWorker.kt")))
    }

    @Test
    fun aStopWhileAskingEndsTheCopyAndTheConversionLikeAnyOtherStop() {
        // Asked inside the block whose handler ends the job (the request's list goes, the engine is told): asked before it, a stop skipped both.
        val copy = SourceScan.appFiles().first { it.first == "ui/drives/DriveCopyWorker.kt" }.second.readText()
        val job = copy.indexOf("DriveCopyJob.execute(")
        val asked = copy.indexOf("goForeground(notifier)")
        assertTrue(job in 0 until asked && asked < copy.indexOf("} catch (e: CancellationException)"))
        val single = SourceScan.appFiles().first { it.first == "convert/SingleWorker.kt" }.second.readText()
        val tried = single.indexOf("try {")
        val shown = single.indexOf("goForeground(null)")
        assertTrue(tried in 0 until shown && shown < single.indexOf("} catch (e: CancellationException)"))
    }
}
