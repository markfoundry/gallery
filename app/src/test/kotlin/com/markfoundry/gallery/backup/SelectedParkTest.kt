package com.markfoundry.gallery.backup

import androidx.work.WorkInfo
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.selected.MemorySelectedStore
import com.markfoundry.gallery.backup.selected.SelectedItem
import com.markfoundry.gallery.backup.selected.SelectedQueue
import com.markfoundry.gallery.backup.selected.SelectedRequest
import com.markfoundry.gallery.backup.selected.SelectedText
import com.markfoundry.sealedbucket.domain.BackupSource
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A selection ("Back up" on chosen files) that runs without the foreground must not send a file that cannot finish in ten minutes again in
 * every slice ([SelectedPark]). The slices are driven by a fake clock through the steps the run takes for a selection: [BigFiles.forRun],
 * [SelectedPark.before], the slice, [BigFiles.afterSlice], [SliceEnd.afterStop], [SelectedPark.afterStop].
 */
class SelectedParkTest {
    @get:org.junit.Rule val tmp = org.junit.rules.TemporaryFolder()

    private val start = 1_800_000_000_000L
    private val mb = 1_000_000L
    private val bucket = "cloud:host/bucket/"

    private fun file(id: Long, sizeMb: Long) = BackupSource("DCIM/Camera/F$id", "F$id", "DCIM/Camera/", sizeMb * mb, 1_700_000_000_000L + id, start - id * 1000, id, "video/mp4")

    /** The selection's work in the background, one file at a time (a selection of videos), at [mbPerSecond] in slices of [sliceSeconds]. */
    private inner class Work(val files: List<BackupSource>, val mbPerSecond: Double = 2.5, val sliceSeconds: Long = 600) {
        var state = BackupWatchState()
        var now = start
        val done = LinkedHashSet<Long>()
        var slices = 0
        var sentMb = 0.0
        var parkedWith = -1

        /** True while WorkManager runs the work again; false once it has ended (done, or parked). */
        fun slice(background: Boolean): Boolean {
            val waiting = files.filter { it.mediaId !in done }
            if (waiting.isEmpty()) return false
            val taken = BigFiles.forRun(waiting, state, background, now)
            val leftOut = waiting.size - taken.size
            if (SelectedPark.before(taken.size, leftOut)) {
                parkedWith = leftOut
                return false
            }
            slices++
            var t = 0.0
            val limit = if (background) sliceSeconds.toDouble() else Double.MAX_VALUE
            val copied = HashSet<Long>()
            var cut: BigFiles.Cut? = null
            for (f in taken) {
                val needs = f.sizeBytes.toDouble() / mb / mbPerSecond
                if (t + needs <= limit) {
                    t += needs
                    sentMb += f.sizeBytes.toDouble() / mb
                    copied += f.mediaId
                } else {
                    sentMb += (limit - t) * mbPerSecond
                    cut = BigFiles.Cut(f.mediaId, f.sizeBytes, (limit - t).toLong(), (limit - t).toLong())
                    t = limit
                    break
                }
            }
            done += copied
            now += (t * 1000).toLong() + 30_000
            val timedOut = cut != null
            val code = if (timedOut) WorkInfo.STOP_REASON_TIMEOUT else null
            val after = BigFiles.afterSlice(state, listOfNotNull(cut), copied, background, BackupWhy.isTimeLimit(code), now)
            state = after.state
            if (!timedOut) {
                if (SelectedPark.afterEnd(leftOut)) parkedWith = leftOut
                return false
            }
            val next = SliceEnd.afterStop(byUser = false, stopCode = code, background = background, copied = copied.size, counted = after.counted)
            if (SelectedPark.afterStop(next)) {
                parkedWith = files.count { it.mediaId !in done }
                return false
            }
            return true
        }

        fun runInBackground(max: Int = 500) {
            var n = 0
            while (n++ < max && slice(background = true)) Unit
        }
    }

    @Test
    fun aSelectedVideoThatCannotFinishInASliceIsSentTwiceAndThenItsWorkEnds() {
        // 2 GB at 2.5 MB/s needs 800 seconds; a slice is 600. Without a rule this was ~1.5 GB sent again in every slice, for days.
        val work = Work(listOf(file(1, 2_000)))
        work.runInBackground()
        assertEquals("two slices, then the work ends", 2, work.slices)
        assertEquals("parked with the one file", 1, work.parkedWith)
        assertTrue("three gigabytes in vain at most, not forty a night: ${work.sentMb.toLong()} MB", work.sentMb <= 2 * 1_500 + 1)
        assertTrue(work.done.isEmpty())
        // Started again in the background (the charger came back at night): it ends at once and sends nothing.
        val sent = work.sentMb
        assertFalse(work.slice(background = true))
        assertEquals(2, work.slices)
        assertEquals(sent, work.sentMb, 0.0)
        // With the app open (the foreground) every file is taken, and it goes through.
        assertEquals(1, BigFiles.forRun(work.files, work.state, background = false, nowMs = work.now).size)
        assertFalse(work.slice(background = false))
        assertEquals(setOf(1L), work.done)
    }

    @Test
    fun theFilesThatFitAreCopiedFirstAndOnlyTheRestWaitsForTheApp() {
        val work = Work(listOf(file(1, 2_000), file(2, 700), file(3, 900)))
        work.runInBackground()
        assertEquals(setOf(2L, 3L), work.done)
        assertEquals(1, work.parkedWith)
        assertTrue("a few slices: ${work.slices}", work.slices <= 4)
    }

    @Test
    fun aSliceThatCopiedNothingAndProvedNothingEndsTheWorkToo() {
        // Slices too short for a cut to count: one slice, then the work ends. For the library's run this is the hold of six hours; a
        // selection never holds the automatic backup.
        val work = Work(listOf(file(1, 2_000)), sliceSeconds = BigFiles.CUT_SECONDS - 10)
        work.runInBackground()
        assertEquals(1, work.slices)
        assertEquals(1, work.parkedWith)
        assertEquals(0L, work.state.noProgressAtMs)
        assertTrue(SelectedPark.afterStop(SliceEnd.Next.HOLD))
        for (next in SliceEnd.Next.entries - SliceEnd.Next.HOLD) assertFalse("$next", SelectedPark.afterStop(next))
        assertTrue(SelectedPark.before(taken = 0, leftOut = 2))
        assertFalse("something may be taken: it runs", SelectedPark.before(taken = 1, leftOut = 2))
        assertFalse("nothing waits at all", SelectedPark.before(taken = 0, leftOut = 0))
        assertTrue(SelectedPark.afterEnd(1) && !SelectedPark.afterEnd(0))
    }

    @Test
    fun theRunEndsTheWorkSaysSoAndNeverHoldsTheAutomaticBackup() {
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val run = worker.substringAfter("private suspend fun runBackup(): RunNext {").substringBefore("internal object SliceEnd")
        val park = run.substringAfter("fun park(files: Int): RunNext {").substringBefore("if (picked != null) {")
        assertTrue("remembered for the card", park.contains("watch.update { it.copy(selectedParkedAtMs = now) }"))
        assertTrue("told", park.contains("BackupTell.tell(app, BackupAlerts.selectedWaiting(files), now)"))
        assertTrue("and the work ends: nothing is queued again", park.contains("return RunNext.DONE") && !park.contains("startSelected") && !park.contains("continueSoon"))
        val before = run.substringAfter("if (leftOut > 0) picked.notGiven(sources - taken.toSet())").substringBefore("val engine =")
        assertTrue("with the foreground the mark and its notice go", before.contains("if (watch.flow.value.selectedParkedAtMs != 0L) watch.update { it.copy(selectedParkedAtMs = 0) }") && before.contains("BackupAlertPoster.clearSelected(app)"))
        assertTrue(before.contains("if (SelectedPark.before(taken.size, leftOut)) return park(leftOut)"))
        val hold = run.substringAfter("SliceEnd.Next.HOLD -> {").substringBefore("SliceEnd.Next.RUN_AGAIN")
        assertTrue(
            "a selection's slice that copied nothing never writes the library's hold",
            hold.contains("if (picked != null && SelectedPark.afterStop(next)) park(result.remaining) else watch.update { it.copy(noProgressAtMs = System.currentTimeMillis()) }"),
        )
        assertTrue("the stopped work is taken out", hold.contains("host.retire()") && hold.contains("RunNext.DONE"))
        assertTrue(run.contains("if (picked != null && result.end == BackupEnd.Complete && SelectedPark.afterEnd(leftOut)) park(leftOut)"))
        // The notice, with its count, under an id of its own.
        val one = BackupAlerts.selectedWaiting(1, Locale.UK)
        assertEquals(BackupAlert.Kind.SELECTED_WAITING, one.kind)
        assertEquals("1 selected file needs the app open to back up", one.title)
        assertEquals("Too big for a backup in the background. Open Back up photos, tap Back up and keep the app open.", one.text)
        assertEquals("1,234 selected files need the app open to back up", BackupAlerts.selectedWaiting(1234, Locale.UK).title)
        assertEquals(BackupAlerts.SELECTED_NOTIFICATION_ID, BackupAlerts.idOf(BackupAlert.Kind.SELECTED_WAITING))
    }

    @Test
    fun aSelectionThatOnlyWaitsDoesNotKeepTheAutomaticBackupFromStarting() {
        val waiting = WorkInfo.State.ENQUEUED
        assertFalse("parked: no work at all", BackupScheduler.holdsAutomatic(emptyList()))
        assertFalse("a selection that waits for the charger or Wi-Fi", BackupScheduler.holdsAutomatic(listOf(waiting to true, WorkInfo.State.BLOCKED to true)))
        assertFalse(BackupScheduler.holdsAutomatic(listOf(WorkInfo.State.SUCCEEDED to false, WorkInfo.State.CANCELLED to true)))
        assertTrue("a selection that is running: one run at a time", BackupScheduler.holdsAutomatic(listOf(WorkInfo.State.RUNNING to true)))
        assertTrue("the library's own work, waiting or going", BackupScheduler.holdsAutomatic(listOf(waiting to false)) && BackupScheduler.holdsAutomatic(listOf(WorkInfo.State.RUNNING to false)))
        val auto = SourceScan.code(SourceScan.files().first { it.first == "backup/CloudAuto.kt" }.second)
        assertTrue(auto.contains("override fun active(): Boolean = BackupScheduler.holdsAutomaticNow(app)"))
        // And a slice of the library's run that finds a selection's run going is run again, not dropped.
        assertEquals(RunNext.AGAIN, RunGuard.whenBusy(restoreActive = false, behindSelection = true))
        assertEquals(RunNext.DONE, RunGuard.whenBusy(restoreActive = false, behindSelection = false))
    }

    @Test
    fun openingTheAppStartsAParkedSelectionAgainAndItsCardSaysWhatItNeeds() {
        val store = MemorySelectedStore()
        val started = ArrayList<Pair<String, Boolean>>()
        val queue = SelectedQueue(store, { target, mobileData -> started += target to mobileData }, { start })
        assertTrue(store.add(SelectedRequest("r1", bucket, 1, 0, false, start), listOf(SelectedItem(1, "DCIM/Camera/F1", 2_000 * mb, 5))))
        // Parked: the file waits in the set and no work is queued for it.
        assertTrue(queue.onAppOpened(bucket, workActive = false))
        assertEquals(listOf(bucket to false), started)
        val card = SelectedText.card(store.set.value, bucket, running = false, queued = false, locale = Locale.UK, parked = true)!!
        assertEquals("1 selected item is too big for a backup in the background. Tap Back up and keep the app open until it is done.", card.line)
        assertEquals(SelectedText.BACK_UP, card.action)
        assertEquals("while its work waits or runs the card says that", "1 selected item is waiting to be backed up", SelectedText.card(store.set.value, bucket, running = false, queued = true, locale = Locale.UK, parked = true)!!.line)
        assertEquals("1 selected item is not backed up yet", SelectedText.card(store.set.value, bucket, running = false, queued = false, locale = Locale.UK)!!.line)
    }

    @Test
    fun aStopThatOnlyMeetsASelectionDoesNotHoldTheAutomaticBackup() {
        assertFalse(BackupStops.holdsAutomatic(activeSelected = listOf(true), job = false))
        assertFalse(BackupStops.holdsAutomatic(activeSelected = listOf(true, true), job = false))
        assertTrue("the library's work was there too", BackupStops.holdsAutomatic(activeSelected = listOf(true, false), job = false))
        assertTrue("a transfer job is a run over the library", BackupStops.holdsAutomatic(activeSelected = listOf(true), job = true))
        assertTrue("nothing was active: taken as the library's", BackupStops.holdsAutomatic(activeSelected = emptyList(), job = false))
        // Through the scheduler's own Stop, on a real file.
        val store = BackupWatch.storeAt(tmp.newFile(), java.util.concurrent.Executor { it.run() })
        BackupScheduler.stopWith(store, start, holdsAutomatic = false, cancelWork = {}, cancelJob = {}, clearLine = {})
        assertEquals("the selection's Stop leaves the automatic backup alone", 0L, store.flow.value.userStopAtMs)
        BackupScheduler.stopWith(store, start, holdsAutomatic = true, cancelWork = {}, cancelJob = {}, clearLine = {})
        assertEquals(start, store.flow.value.userStopAtMs)
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        assertTrue(worker.contains("holdsAutomatic = BackupStops.holdsAutomatic(activeSelected, BackupJobs.active(context)),"))
        // Stopped in Android's own list of running apps: the selection's set is marked, the library's hold is not written.
        assertTrue(worker.contains("if (picked != null) SelectedBackups.stopped(app) else BackupStops.user(watch, System.currentTimeMillis())"))
    }
}
