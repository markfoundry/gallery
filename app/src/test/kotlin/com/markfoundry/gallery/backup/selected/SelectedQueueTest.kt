package com.markfoundry.gallery.backup.selected

import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.workDataOf
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupScheduler.ReapplyPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the work for a selection is queued, waits or is left alone ([SelectedQueue], [SelectedWork]), with the queue's start recorded in place of WorkManager. */
class SelectedQueueTest {
    private val bucket = "cloud:host/bucket/"
    private val store = MemorySelectedStore()
    private val started = ArrayList<Pair<String, Boolean>>()
    private var clock = 1_800_000_000_000L
    private val queue = SelectedQueue(store, { target, mobileData -> started += target to mobileData }, { clock })

    private fun item(id: Long) = SelectedItem(id, "DCIM/Camera/IMG_$id.jpg", 100 + id, 1_700_000_000_000L + id)

    private fun add(id: String, vararg ids: Long, mobileData: Boolean = false, target: String = bucket) =
        assertTrue(store.add(SelectedRequest(id, target, ids.size, 0, mobileData, clock), ids.map(::item)))

    @Test
    fun aSelectionThatFindsARunGoingIsTriedAgainAndFoldersWorkHasNothingToDo() {
        assertEquals(ListenableWorker.Result.retry(), SelectedWork.whenARunIsGoing(workDataOf(SelectedWork.KEY to SelectedWork.WIFI)))
        assertEquals(ListenableWorker.Result.retry(), SelectedWork.whenARunIsGoing(workDataOf(SelectedWork.KEY to SelectedWork.MOBILE, "auto" to false)))
        assertEquals("as before for a run over the folders", ListenableWorker.Result.success(), SelectedWork.whenARunIsGoing(workDataOf("auto" to true)))
        assertEquals(ListenableWorker.Result.success(), SelectedWork.whenARunIsGoing(workDataOf()))
    }

    @Test
    fun workIsQueuedPerKindOfNetworkAndOnlyForWhatWaits() {
        queue.queue(bucket)
        assertTrue("nothing waits: nothing is queued", started.isEmpty())
        add("r1", 1, 2)
        queue.queue(bucket)
        assertEquals(listOf(bucket to false), started)
        started.clear()
        add("r2", 3, mobileData = true)
        queue.queue(bucket)
        assertEquals(listOf(bucket to false, bucket to true), started)
        started.clear()
        store.failed(bucket, 3, SelectedFailure.NOT_COPIED)
        store.done(bucket, listOf(1L))
        queue.queue(bucket)
        assertEquals("a failed file does not start work", listOf(bucket to false), started)
        started.clear()
        queue.queue("saf:other")
        assertTrue(started.isEmpty())
    }

    @Test
    fun aSetLeftWithoutWorkIsQueuedAgainWhenTheAppOpens() {
        // The request was written and the process died before its work was queued.
        add("r1", 1, 2)
        assertTrue(queue.onAppOpened(bucket, workActive = false))
        assertEquals(listOf(bucket to false), started)
        started.clear()
        assertFalse("its work is there: nothing more is queued", queue.onAppOpened(bucket, workActive = true))
        assertFalse("another destination is chosen now", queue.onAppOpened("saf:other", workActive = false))
        store.stop(bucket)
        assertFalse("the user stopped it: it waits for him", queue.onAppOpened(bucket, workActive = false))
        assertTrue(started.isEmpty())
        queue.resume(bucket)
        assertEquals("Back up on the card", listOf(bucket to false), started)
        assertTrue(bucket !in store.set.value.held)
        started.clear()
        store.done(bucket, listOf(1L, 2L))
        assertFalse("nothing waits", queue.onAppOpened(bucket, workActive = false))
        assertTrue(started.isEmpty())
    }

    @Test
    fun aSetThatOnlyWaitsForTheIndexIsTriedAtMostEveryQuarterOfAnHour() {
        add("r1", 1, 2)
        store.uploaded(bucket, listOf(1L, 2L))
        assertTrue(queue.onAppOpened(bucket, workActive = false))
        clock += 60_000
        assertFalse("a minute later the app is opened again", queue.onAppOpened(bucket, workActive = false))
        clock += SelectedQueue.LISTING_GAP_MS - 60_001
        assertFalse(queue.onAppOpened(bucket, workActive = false))
        assertEquals(1, started.size)
        clock += 1
        assertTrue(queue.onAppOpened(bucket, workActive = false))
        assertEquals(2, started.size)
        // A file that still has to be copied is not held back by that gap.
        add("r2", 3)
        clock += 1_000
        assertTrue(queue.onAppOpened(bucket, workActive = false))
        assertEquals(3, started.size)
    }

    @Test
    fun retryMakesTheFailedFilesWaitAndQueuesThem() {
        add("r1", 1)
        store.failed(bucket, 1, SelectedFailure.NOT_COPIED)
        queue.queue(bucket)
        assertTrue(started.isEmpty())
        queue.retry(bucket)
        assertEquals(listOf(bucket to false), started)
        assertEquals(SelectedOutcome.Pending, store.set.value.progress("r1")!!.outcomeOf(1))
    }

    @Test
    fun afterTheRulesChangedOnlyASelectionWhoseWorkWasCancelledIsQueuedAgain() {
        add("r1", 1)
        queue.afterRulesChanged(bucket, wasActive = false)
        assertTrue("its work was not active: nothing is started", started.isEmpty())
        queue.afterRulesChanged(bucket, wasActive = true)
        assertEquals(listOf(bucket to false), started)
        started.clear()
        store.stop(bucket)
        queue.afterRulesChanged(bucket, wasActive = true)
        assertTrue("stopped meanwhile", started.isEmpty())
    }

    @Test
    fun changingTheRulesStartsAgainOnlyTheKindOfWorkThatWasActive() {
        val running = listOf(WorkInfo.State.RUNNING)
        val waiting = listOf(WorkInfo.State.ENQUEUED)
        val over = listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED)
        // Only a selection's work was active when "Only while charging" was turned on: no run over the folders is started.
        BackupScheduler.reapplyStarts(ReapplyPlan.STOP_ALL, folders = over, selection = running).let {
            assertFalse("nobody asked for a run over the folders", it.folders)
            assertTrue(it.selection)
        }
        BackupScheduler.reapplyStarts(ReapplyPlan.STOP_ALL, folders = emptyList(), selection = waiting).let {
            assertFalse(it.folders)
            assertTrue(it.selection)
        }
        BackupScheduler.reapplyStarts(ReapplyPlan.STOP_ALL, folders = running, selection = over).let {
            assertTrue(it.folders)
            assertFalse(it.selection)
        }
        BackupScheduler.reapplyStarts(ReapplyPlan.STOP_ALL, folders = running, selection = listOf(WorkInfo.State.BLOCKED)).let { assertTrue(it.folders && it.selection) }
        // A looser rule cancels only what waits: a kind that is running goes on and is not started a second time.
        BackupScheduler.reapplyStarts(ReapplyPlan.CANCEL_WAITING, folders = running, selection = waiting).let {
            assertFalse(it.folders)
            assertTrue(it.selection)
        }
        BackupScheduler.reapplyStarts(ReapplyPlan.CANCEL_WAITING, folders = waiting, selection = running).let {
            assertTrue(it.folders)
            assertFalse(it.selection)
        }
        BackupScheduler.reapplyStarts(ReapplyPlan.NOTHING, folders = running, selection = waiting).let { assertFalse(it.folders || it.selection) }
    }

    @Test
    fun aFailedReadOfTheLibraryIsCountedByItselfAndAGoodOneStartsTheCountAgain() {
        val misses = SelectedWork.Misses()
        assertEquals("three tries, then it gives up", listOf(true, true, true, false), List(4) { misses.tryAgain(3) })
        assertEquals("giving up starts the count again: the next work has its own three tries", listOf(true, true, true, false), List(4) { misses.tryAgain(3) })
        misses.tryAgain(3)
        misses.tryAgain(3)
        misses.read()
        assertEquals("and so does a good read", listOf(true, true, true, false), List(4) { misses.tryAgain(3) })
    }

    @Test
    fun forgettingTheDestinationForgetsItsSelectionsAndLeavesAnothers() {
        add("r1", 1, 2)
        store.done(bucket, listOf(1L))
        add("r2", 3, target = "saf:other")
        store.forget(bucket)
        assertTrue(store.set.value.rowsOf(bucket).isEmpty())
        assertFalse("nothing of it starts again if the same place is set up later", queue.onAppOpened(bucket, workActive = false))
        assertEquals(1, store.set.value.rowsOf("saf:other").size)
    }
}
