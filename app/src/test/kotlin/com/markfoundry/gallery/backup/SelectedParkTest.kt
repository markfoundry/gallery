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

    private val worker by lazy { SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second) }
    private val run by lazy { worker.substringAfter("private suspend fun runBackup(): RunNext {").substringBefore("internal object SliceEnd") }

    private fun store() = BackupWatch.storeAt(tmp.newFile(), java.util.concurrent.Executor { it.run() })

    @Test
    fun theRunEndsTheWorkSaysSoAndNeverHoldsTheAutomaticBackup() {
        val park = run.substringAfter("fun park(files: Int): RunNext {").substringBefore("val shownEarly")
        assertTrue("remembered for the card, for this kind of the work", park.contains("host.selected?.let { kind -> watch.update { SelectedPark.parked(it, kind, now) } }"))
        assertTrue("told", park.contains("BackupTell.tell(app, BackupAlerts.selectedWaiting(files), now)"))
        assertTrue("and the work ends: nothing is queued again", park.contains("return RunNext.DONE") && !park.contains("startSelected") && !park.contains("continueSoon"))
        val before = run.substringAfter("if (leftOut > 0) picked.notGiven(sources - taken.toSet())").substringBefore("val engine =")
        assertTrue("with the foreground the mark and its notice go", before.contains("if (!background) SelectedPark.clearOnPhone(app, host.selected, picked::waitsFor)"))
        assertTrue(before.contains("if (SelectedPark.before(taken.size, leftOut)) return park(leftOut)"))
        val hold = run.substringAfter("SliceEnd.Next.HOLD -> {").substringBefore("SliceEnd.Next.RUN_AGAIN")
        assertTrue(
            "a selection's slice that copied nothing never writes the library's hold",
            hold.contains("if (picked != null && SelectedPark.afterStop(next)) park(result.remaining) else watch.update { it.copy(noProgressAtMs = System.currentTimeMillis()) }"),
        )
        assertTrue("the stopped work is taken out", hold.contains("host.retire()") && hold.contains("RunNext.DONE"))
        assertTrue(run.contains("if (SelectedPark.afterEnd(leftOut)) park(leftOut) else SelectedPark.clearOnPhone(app, host.selected, picked::waitsFor)"))
        // The notice, with its count, under an id of its own. Its words name no cause: too big, a stalled line, files the bucket had.
        val one = BackupAlerts.selectedWaiting(1, Locale.UK)
        assertEquals(BackupAlert.Kind.SELECTED_WAITING, one.kind)
        assertEquals("1 selected file needs the app open to back up", one.title)
        assertEquals("They could not finish in a backup in the background. Open Back up photos, tap Back up and keep the app open.", one.text)
        assertEquals("1,234 selected files need the app open to back up", BackupAlerts.selectedWaiting(1234, Locale.UK).title)
        assertEquals(BackupAlerts.SELECTED_NOTIFICATION_ID, BackupAlerts.idOf(BackupAlert.Kind.SELECTED_WAITING))
        assertFalse((one.title + one.text).contains("big", ignoreCase = true))
    }

    @Test
    fun aSetThatCouldOnlyParkAgainIsDecidedBeforeTheBucketIsAskedAnything() {
        // Started again in the background with every file left out: whether it has the foreground is found out first, and without it the
        // run ends before the cloud session is opened.
        val early = run.indexOf("val shownEarly = if (picked != null && SelectedPark.before(BigFiles.forRun(sources, watch.flow.value, true, System.currentTimeMillis()).size, sources.size)) host.show(BackupNotices.of(null)) else null")
        val parks = run.indexOf("if (shownEarly == false) return park(sources.size)")
        val session = run.indexOf("CloudSession.target(app, stop)")
        assertTrue(early in 0 until parks && parks < session)
        assertTrue("and the foreground is not asked for twice", run.contains("val shown = shownEarly ?: host.show(BackupNotices.of(null))"))
    }

    @Test
    fun theCutsOfASelectionsRunAreCountedByTheSameCallAsEveryRuns() {
        // One statement for both kinds of run, with no condition before it.
        assertTrue(run.contains("\n        val cutCounted = BigFiles.remember(watch, runLog.cut, runLog.copiedIds, background && !mobile, BackupWhy.isTimeLimit(stoppedBy), System.currentTimeMillis())\n"))
        assertFalse(run.contains("BigFiles.afterSlice("))
        // The call itself, on a real file.
        val store = store()
        val cut = listOf(BigFiles.Cut(7, 2_000 * mb, 600))
        assertTrue(BigFiles.remember(store, cut, emptySet(), background = true, timeLimit = true, nowMs = start))
        assertEquals(1, store.flow.value.cuts[7L])
        assertTrue(BigFiles.remember(store, cut, emptySet(), background = true, timeLimit = true, nowMs = start + 1))
        assertEquals("the second cut leaves it out", emptyList<BackupSource>(), BigFiles.forRun(listOf(file(7, 2_000)), store.flow.value, background = true, nowMs = start + 2))
        assertFalse("a Stop or a pause counts nothing", BigFiles.remember(store(), cut, emptySet(), background = true, timeLimit = false, nowMs = start))
        assertFalse("nor a run with the foreground", BigFiles.remember(store(), cut, emptySet(), background = false, timeLimit = true, nowMs = start))
        // A file that got through is no longer counted.
        assertFalse(BigFiles.remember(store, emptyList(), setOf(7L), background = false, timeLimit = false, nowMs = start + 3))
        assertTrue(store.flow.value.cuts.isEmpty())
    }

    private fun piece(state: WorkInfo.State, selected: Boolean, starts: Int = 0) = BackupScheduler.Piece(state, selected, starts)

    @Test
    fun aSelectionThatWaitsKeepsTheAutomaticBackupFromStartingAndAParkedOneDoesNot() {
        // Between two slices a selection's work is only queued. The automatic backup must not start in that gap: it would take the one
        // run at a time and the selection the user asked for would wait behind the whole library.
        assertTrue(BackupScheduler.anyActive(listOf(WorkInfo.State.ENQUEUED)))
        assertTrue(BackupScheduler.anyActive(listOf(WorkInfo.State.BLOCKED)))
        assertFalse("parked: its work has ended, there is none", BackupScheduler.anyActive(emptyList()))
        assertFalse("work that ended (WorkManager keeps it a day) holds nothing", BackupScheduler.anyActive(listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED, WorkInfo.State.FAILED)))
        val active = worker.substringAfter("fun activeNow(context: Context): Boolean {").substringBefore("\n    }\n")
        assertTrue("every piece of backup work counts, a selection's too", active.contains("anyActive(WorkManager.getInstance(app).getWorkInfosByTag(TAG).get().map { it.state }) || BackupJobs.active(app)"))
        val auto = SourceScan.code(SourceScan.files().first { it.first == "backup/CloudAuto.kt" }.second)
        assertTrue(auto.contains("override fun active(): Boolean = BackupScheduler.activeNow(app)"))
        // A slice of the library's run that finds a selection's run going is run again, not dropped.
        assertEquals(RunNext.AGAIN, RunGuard.whenBusy(restoreActive = false, behindSelection = true))
        assertEquals(RunNext.DONE, RunGuard.whenBusy(restoreActive = false, behindSelection = false))
        assertTrue(BackupScheduler.selectionRuns(listOf(piece(WorkInfo.State.ENQUEUED, false), piece(WorkInfo.State.RUNNING, true))))
        assertFalse("the library's own run is not a selection's", BackupScheduler.selectionRuns(listOf(piece(WorkInfo.State.RUNNING, false), piece(WorkInfo.State.ENQUEUED, true))))
        assertFalse(BackupScheduler.selectionRuns(listOf(piece(WorkInfo.State.SUCCEEDED, true))))
        assertTrue(worker.contains("fun selectionRunning(context: Context): Boolean = try {\n        selectionRuns(pieces(WorkManager.getInstance(context.applicationContext).getWorkInfosByTag(TAG).get()))\n    } catch"))
    }

    @Test
    fun aSelectionThatWaitedBehindARunOverTheLibraryGoesNextAndAtOnce() {
        // It found the run going, was told to come again, and waits out a back-off that grows with every such wait: once the library's run
        // has left, its work is queued afresh.
        assertTrue(BackupScheduler.waitsOutBackOff(listOf(piece(WorkInfo.State.ENQUEUED, true, starts = 3))))
        assertFalse("never started: it waits for the charger or Wi-Fi, not for a back-off", BackupScheduler.waitsOutBackOff(listOf(piece(WorkInfo.State.ENQUEUED, true, starts = 0))))
        assertFalse("it is running", BackupScheduler.waitsOutBackOff(listOf(piece(WorkInfo.State.RUNNING, true, starts = 2), piece(WorkInfo.State.ENQUEUED, true, starts = 1))))
        assertFalse("no work (parked, stopped, done)", BackupScheduler.waitsOutBackOff(emptyList()))
        assertFalse(BackupScheduler.waitsOutBackOff(listOf(piece(WorkInfo.State.CANCELLED, true, starts = 4), piece(WorkInfo.State.SUCCEEDED, true, starts = 1))))
        val guarded = worker.substringAfter("suspend fun guarded(): RunNext {").substringBefore("private fun crashed(")
        assertTrue("asked when a run over the library leaves", guarded.substringAfter("} finally {").contains("if (host.selected == null) BackupScheduler.nudgeSelection(app)"))
        val nudge = worker.substringAfter("internal fun nudgeSelection(context: Context) {").substringBefore("fun stopOffMain(")
        assertTrue("both kinds of the selection's work", nudge.contains("for (kind in listOf(SelectedWork.WIFI, SelectedWork.MOBILE)) {"))
        assertTrue(nudge.contains("if (!waitsOutBackOff(pieces(wm.getWorkInfosForUniqueWork(uniqueSelected(kind)).get()))) continue"))
        assertTrue("through the gate a Stop holds, as work for the selection", nudge.contains("retryGate.enqueue(seen, target,") && nudge.contains("ExistingWorkPolicy.REPLACE, request(app, auto = false, forTarget = target, selected = kind)"))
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
        assertEquals("1 selected item is not backed up yet: a backup in the background could not finish. Tap Back up and keep the app open until it is done.", card.line)
        assertEquals(SelectedText.BACK_UP, card.action)
        assertEquals("while its work waits or runs the card says that", "1 selected item is waiting to be backed up", SelectedText.card(store.set.value, bucket, running = false, queued = true, locale = Locale.UK, parked = true)!!.line)
        assertEquals("1 selected item is not backed up yet", SelectedText.card(store.set.value, bucket, running = false, queued = false, locale = Locale.UK)!!.line)
    }

    @Test
    fun theMarkIsKeptForEachKindOfWorkAndGoesWhenThatWorkNeedsNothingMore() {
        val store = store()
        store.update { SelectedPark.parked(it, "wifi", start) }
        store.update { SelectedPark.parked(it, "mobile", start + 1) }
        assertEquals(mapOf("wifi" to start, "mobile" to start + 1), store.flow.value.selectedParked)
        // A run of one kind with the foreground (or its end) takes only its own mark, and the notice stays for the other.
        assertFalse("one kind is still marked: the notice stays", SelectedPark.clear(store, "wifi"))
        assertEquals(mapOf("mobile" to start + 1), store.flow.value.selectedParked)
        assertFalse(SelectedPark.clear(store, "wifi"))
        assertTrue("none left: the notice goes", SelectedPark.clear(store, "mobile"))
        // Stop and "Remove from list" take every mark.
        store.update { SelectedPark.parked(SelectedPark.parked(it, "wifi", start), "mobile", start) }
        assertTrue(SelectedPark.clear(store, null))
        assertTrue(store.flow.value.selectedParked.isEmpty())
        val same = BackupWatchState()
        assertTrue("nothing to take away: nothing is written", SelectedPark.cleared(same, null) === same && SelectedPark.cleared(same, "wifi") === same)
        // Kept across a restart.
        assertEquals(mapOf("wifi" to 5L), BackupWatchState.fromJsonObject(org.json.JSONObject(BackupWatchState(selectedParked = mapOf("wifi" to 5L)).toJson())).selectedParked)
        // Where it is taken away: a set with nothing waiting, one that finished, a Stop, Remove from list.
        assertTrue(run.contains("if (picked.isEmpty()) SelectedPark.clearOnPhone(app, host.selected, picked::waitsFor)"))
        // Every file of the set was settled without a copy: nothing waits for the app either.
        assertTrue(Regex("""if \(picked != null && sources\.isEmpty\(\)\) \{\s*SelectedPark\.clearOnPhone\(app, host\.selected, picked::waitsFor\)\s*return RunNext\.DONE""").containsMatchIn(run))
        val facade = SourceScan.code(SourceScan.files().first { it.first == "backup/selected/SelectedBackups.kt" }.second)
        assertTrue(facade.substringAfter("fun stopped(context: Context) {").substringBefore("\n    }\n").contains("SelectedPark.clearOnPhone(app, null)"))
        assertTrue(facade.substringAfter("    fun forget(context: Context) {").substringBefore("\n    }\n").contains("SelectedPark.clearOnPhone(app, null)"))
        val park = SourceScan.code(SourceScan.files().first { it.first == "backup/BigFiles.kt" }.second).substringAfter("fun clearOnPhone(")
        assertTrue(park.contains("if (clear(BackupWatch.store(app), kind, waits)) BackupAlertPoster.clearSelected(app)"))
        val page = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        assertTrue(page.contains("parked = watch.selectedParked.isNotEmpty()"))
    }

    @Test
    fun aMarkOfOneKindGoesWhenAnotherKindsRunCopiedWhatItWasFor() {
        // Request A waits for Wi-Fi, request B may use mobile data and holds a big video. The run for the Wi-Fi requests takes every
        // request's files: it copies A, B's video is cut twice, and the work is parked under its own kind.
        val set = MemorySelectedStore()
        assertTrue(set.add(SelectedRequest("a", bucket, 1, 0, false, start), listOf(SelectedItem(1, "DCIM/Camera/F1", 5 * mb, 5))))
        val onlyA = com.markfoundry.gallery.backup.selected.SelectedRun.of(set, bucket, mobileDataOnly = false, bucket = false)
        assertTrue("a Wi-Fi request waits for the Wi-Fi kind", onlyA.waitsFor("wifi"))
        assertFalse("and the mobile-data kind has nothing of it to take", onlyA.waitsFor("mobile"))
        assertTrue(set.add(SelectedRequest("b", bucket, 1, 0, true, start), listOf(SelectedItem(2, "DCIM/Camera/F2", 2_000 * mb, 6))))
        val wifiRun = com.markfoundry.gallery.backup.selected.SelectedRun.of(set, bucket, mobileDataOnly = false, bucket = false)
        val mobileRun = com.markfoundry.gallery.backup.selected.SelectedRun.of(set, bucket, mobileDataOnly = true, bucket = false)
        assertTrue("the Wi-Fi kind takes both requests' files", wifiRun.waitsFor("wifi") && wifiRun.waitsFor("mobile"))
        set.done(bucket, listOf(1L))
        val store = store()
        store.update { SelectedPark.parked(it, "wifi", start) }
        // The app is opened: only the mobile kind's work is queued (B is a mobile-data request). It has the foreground: its own mark
        // goes, and the Wi-Fi kind still has B's video waiting, so its mark stays for now.
        assertFalse(SelectedPark.clear(store, "mobile", mobileRun::waitsFor))
        assertEquals(mapOf("wifi" to start), store.flow.value.selectedParked)
        // It copies the video. Nothing waits for either kind, nothing is queued again: the Wi-Fi mark and the notice go with it.
        set.done(bucket, listOf(2L))
        assertFalse(mobileRun.waitsFor("wifi") || mobileRun.waitsFor("mobile"))
        assertTrue("no kind is marked any more: the notice is taken down", SelectedPark.clear(store, "mobile", mobileRun::waitsFor))
        assertTrue(store.flow.value.selectedParked.isEmpty())
        // A kind that still has files waiting keeps its mark when another kind is cleared.
        val both = BackupWatchState(selectedParked = mapOf("wifi" to 1L, "mobile" to 2L))
        assertEquals(mapOf("wifi" to 1L), SelectedPark.cleared(both, "mobile") { true }.selectedParked)
        assertEquals(emptyMap<String, Long>(), SelectedPark.cleared(both, "mobile") { false }.selectedParked)
        assertTrue(SelectedPark.cleared(BackupWatchState(selectedParked = mapOf("wifi" to 1L)), "mobile") { true }.selectedParked.isNotEmpty())
    }

    @Test
    fun aStopThatOnlyMeetsASelectionDoesNotHoldTheAutomaticBackup() {
        assertFalse(BackupStops.holdsAutomatic(activeSelected = listOf(true), job = false))
        assertFalse(BackupStops.holdsAutomatic(activeSelected = listOf(true, true), job = false))
        assertTrue("the library's work was there too", BackupStops.holdsAutomatic(activeSelected = listOf(true, false), job = false))
        assertTrue("a transfer job is a run over the library", BackupStops.holdsAutomatic(activeSelected = listOf(true), job = true))
        assertTrue("nothing was active: taken as the library's", BackupStops.holdsAutomatic(activeSelected = emptyList(), job = false))
        // What the Stop meets: only work that is queued, blocked or going. WorkManager keeps finished work for about a day, and a run of
        // the library that ended this morning must not make this evening's Stop of a selection hold the library.
        val met = BackupScheduler.activeSelected(
            listOf(piece(WorkInfo.State.SUCCEEDED, false), piece(WorkInfo.State.CANCELLED, false), piece(WorkInfo.State.FAILED, false), piece(WorkInfo.State.RUNNING, true), piece(WorkInfo.State.BLOCKED, true)),
        )
        assertEquals(listOf(true, true), met)
        assertFalse(BackupStops.holdsAutomatic(met, job = false))
        assertEquals(listOf(false, true), BackupScheduler.activeSelected(listOf(piece(WorkInfo.State.ENQUEUED, false), piece(WorkInfo.State.RUNNING, true))))
        // Through the scheduler's own Stop, on a real file.
        val store = store()
        BackupScheduler.stopWith(store, start, holdsAutomatic = false, cancelWork = {}, cancelJob = {}, clearLine = {})
        assertEquals("the selection's Stop leaves the automatic backup alone", 0L, store.flow.value.userStopAtMs)
        BackupScheduler.stopWith(store, start, holdsAutomatic = true, cancelWork = {}, cancelJob = {}, clearLine = {})
        assertEquals(start, store.flow.value.userStopAtMs)
        assertTrue(worker.contains("activeSelected(pieces(WorkManager.getInstance(context).getWorkInfosByTag(TAG).get()))"))
        assertTrue(worker.contains("holdsAutomatic = BackupStops.holdsAutomatic(activeSelected, BackupJobs.active(context)),"))
        // Stopped in Android's own list of running apps: the selection's set is marked, the library's hold is not written.
        assertTrue(worker.contains("if (picked != null) SelectedBackups.stopped(app) else BackupStops.user(watch, System.currentTimeMillis())"))
    }

    @Test
    fun aStopInAndroidsListOfRunningAppsIsNotAskedForAgainAndAStoppedSetDoesNotRun() {
        // The system only stopped the work and would run it again: for the user's own Stop it is taken out, for every kind of run.
        for (background in listOf(true, false)) for (copied in listOf(0, 4)) {
            assertEquals(SliceEnd.Next.DONE, SliceEnd.afterStop(byUser = false, stopCode = WorkInfo.STOP_REASON_USER, background = background, copied = copied))
        }
        assertEquals("any other stop of the system's is run again", SliceEnd.Next.RUN_AGAIN, SliceEnd.afterStop(byUser = false, stopCode = WorkInfo.STOP_REASON_CONSTRAINT_CHARGING))
        val done = run.substringAfter("SliceEnd.Next.DONE -> {").substringBefore("SliceEnd.Next.HOLD")
        assertTrue(done.contains("if (BackupStops.isUsers(stoppedBy)) host.retire()") && done.contains("RunNext.DONE"))
        // And work that still comes for a set the user stopped does nothing until Back up on its card.
        assertTrue(run.contains("if (picked != null && (picked.isEmpty() || picked.stopped())) {"))
        val set = MemorySelectedStore()
        assertTrue(set.add(SelectedRequest("r1", bucket, 1, 0, false, start), listOf(SelectedItem(1, "DCIM/Camera/F1", 2_000 * mb, 5))))
        val picked = com.markfoundry.gallery.backup.selected.SelectedRun.of(set, bucket, mobileDataOnly = false, bucket = true)
        assertFalse(picked.stopped())
        set.stop(bucket)
        assertTrue(picked.stopped())
        assertFalse("the file still waits", picked.isEmpty())
        set.release(bucket)
        assertFalse("Back up on the card lets it run again", picked.stopped())
    }

    @Test
    fun stopIsTakenOffTheMainThreadByEveryCaller() {
        val receiver = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupStopReceiver.kt" }.second)
        assertTrue(
            "the broadcast is held open until the Stop is done",
            Regex("""stopFor\(intent\?\.action\) \{\s*val pending = goAsync\(\)\s*BackupScheduler\.stopOffMain\(app\) \{ pending\.finish\(\) \}\s*\}""").containsMatchIn(receiver),
        )
        val callers = SourceScan.files().filter { it.first != "backup/BackupWorker.kt" }.map { it.first to SourceScan.code(it.second) }.filter { "BackupScheduler.stop(" in it.second }.map { it.first }
        assertEquals("no caller outside the scheduler calls the blocking Stop", emptyList<String>(), callers)
        val off = worker.substringAfter("fun stopOffMain(context: Context, done: () -> Unit = {}) {").substringBefore("fun stop(context: Context) {")
        assertTrue(
            "the Stop itself, on the scheduler's own thread, and done is said whatever the Stop did",
            Regex("""scope\.launch \{\s*try \{\s*stop\(app\)\s*\} finally \{\s*done\(\)\s*\}\s*\}""").containsMatchIn(off),
        )
    }
}
