@file:OptIn(SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud.removal

import androidx.work.BackoffPolicy
import androidx.work.NetworkType
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.PurgePause
import com.markfoundry.sealedbucket.backup.cloud.PurgeResult
import com.markfoundry.sealedbucket.backup.cloud.RemovalAction
import com.markfoundry.sealedbucket.backup.cloud.RemovalEnd
import com.markfoundry.sealedbucket.backup.cloud.RemovalItem
import com.markfoundry.sealedbucket.backup.cloud.RemovalRow
import com.markfoundry.sealedbucket.backup.cloud.RemovalRun
import com.markfoundry.sealedbucket.backup.cloud.RemovalStep
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.Tombstone
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of the work that applies deletes: when it runs, when it looks for items to erase, what its end means, and what it tells the phone. */
class CloudDeleteGateTest {
    private val day = 86_400_000L
    private val now = 1_800_000_000_000L
    private fun id(n: Int) = n.toString(16).padStart(64, '0')

    @Test
    fun nothingRunsWithoutACloudItsKeyAndAnUnmeteredNetwork() {
        assertNull(CloudDeleteGate.skip(isCloud = true, hasKey = true, link = Link.UNMETERED))
        assertEquals("a delete never uses mobile data", CloudDeleteGate.Skip.NOT_UNMETERED, CloudDeleteGate.skip(true, true, Link.METERED))
        assertEquals(CloudDeleteGate.Skip.NOT_UNMETERED, CloudDeleteGate.skip(true, true, Link.NONE))
        assertEquals(CloudDeleteGate.Skip.NOT_SET_UP, CloudDeleteGate.skip(false, true, Link.UNMETERED))
        assertEquals(CloudDeleteGate.Skip.NOT_SET_UP, CloudDeleteGate.skip(true, false, Link.UNMETERED))
    }

    @Test
    fun aRunStopsBetweenItemsWhenTheWorkIsStoppedOrTheWifiIsGone() {
        assertFalse(CloudDeleteGate.stops(workStopped = false, link = Link.UNMETERED))
        assertTrue(CloudDeleteGate.stops(true, Link.UNMETERED))
        assertTrue(CloudDeleteGate.stops(false, Link.METERED))
        assertTrue(CloudDeleteGate.stops(false, Link.NONE))
    }

    @Test
    fun theCloudIsLookedAtForItemsToEraseOnlyWhereDeletesWereSeenAndOnceADay() {
        assertFalse("a cloud nobody deleted from is never read for it", CloudDeleteGate.looks(sawFormat = 1, lookedAtMs = 0, nowMs = now))
        assertFalse(CloudDeleteGate.looks(0, 0, now))
        assertTrue("not known is not none", CloudDeleteGate.looks(null, 0, now))
        assertTrue(CloudDeleteGate.looks(2, 0, now))
        assertFalse(CloudDeleteGate.looks(2, now - day + 1, now))
        assertTrue(CloudDeleteGate.looks(2, now - day, now))
        assertTrue("a clock that went back does not hold it for ever", CloudDeleteGate.looks(2, now + 1, now))
    }

    @Test
    fun whatTheCardWaitsForFollowsTheRunsEnd() {
        assertEquals(DeleteWait.BUSY, CloudDeleteGate.waitOf(RemovalEnd.BUSY))
        assertEquals(DeleteWait.NETWORK, CloudDeleteGate.waitOf(RemovalEnd.UNREACHABLE))
        assertEquals(DeleteWait.NETWORK, CloudDeleteGate.waitOf(RemovalEnd.DONE))
        assertEquals(DeleteWait.CANNOT, CloudDeleteGate.waitOf(RemovalEnd.CANNOT))
        assertEquals(DeleteWait.TIME, CloudDeleteGate.waitOf(RemovalEnd.WAITING_FOR_TIME))
        assertEquals(DeleteWait.CONFIRM, CloudDeleteGate.waitOf(RemovalEnd.WAITING_FOR_MARKER))
    }

    @Test
    fun aRunBesideABackupOrARestoreIsAskedForAgainAndARefusalIsNot() {
        for (end in listOf(RemovalEnd.BUSY, RemovalEnd.UNREACHABLE, RemovalEnd.WAITING_FOR_TIME, RemovalEnd.WAITING_FOR_MARKER)) assertTrue(end.name, CloudDeleteGate.again(end, stopped = false, attempt = 0))
        assertFalse(CloudDeleteGate.again(RemovalEnd.DONE, false, 0))
        assertFalse("asking again does not change a refusal", CloudDeleteGate.again(RemovalEnd.CANNOT, false, 0))
        assertFalse("nothing to run", CloudDeleteGate.again(null, false, 0))
        assertTrue("a stop gets the back-off, whatever was done", CloudDeleteGate.again(RemovalEnd.DONE, stopped = true, attempt = 0))
        // It never spins: after its tries the work ends, and the next trigger asks for it afresh.
        assertTrue(CloudDeleteGate.again(RemovalEnd.BUSY, false, CloudDeleteGate.MAX_ATTEMPTS - 2))
        assertFalse(CloudDeleteGate.again(RemovalEnd.BUSY, false, CloudDeleteGate.MAX_ATTEMPTS - 1))
        assertFalse(CloudDeleteGate.again(RemovalEnd.BUSY, true, CloudDeleteGate.MAX_ATTEMPTS))
    }

    @Test
    fun theWorkWaitsForAnUnmeteredNetworkWithALinearBackOff() {
        val constraints = CloudDeleteScheduler.constraints()
        assertEquals(NetworkType.UNMETERED, constraints.requiredNetworkType)
        assertTrue(constraints.requiresBatteryNotLow())
        assertFalse("a delete the user asked for does not wait for the charger", constraints.requiresCharging())
        val spec = CloudDeleteScheduler.request().workSpec
        assertEquals(BackoffPolicy.LINEAR, spec.backoffPolicy)
        assertEquals(CloudDeleteScheduler.BACKOFF_SECONDS * 1000, spec.backoffDelayDuration)
        assertEquals(NetworkType.UNMETERED, spec.constraints.requiredNetworkType)
        assertEquals(CloudDeleteWorker::class.java.name, spec.workerClassName)
    }

    @Test
    fun theResultCallsHeldWhatIsHeldAndErasedOnlyWhatIsGone() {
        val sizes = mapOf(id(1) to 100L, id(2) to 200L, id(3) to 300L, id(4) to 400L)
        val purge = PurgeResult(erased = listOf(id(4)))
        val run = RemovalRun(RemovalEnd.DONE, marked = 3, putBack = 1, putBackElsewhere = 2, erasedElsewhere = 3, erasedBefore = 4, tooLate = 5, purge = purge)
        // Three deleted in this run: two held, one whose time has come (an erase now). The purge erased a fourth.
        val r = CloudDeleteGate.result(run, deleted = setOf(id(1), id(2), id(3)), gone = setOf(id(3), id(4)), holdDays = 30, sizeOf = sizes::get)
        assertEquals(DeleteResult(held = 2, heldBytes = 300, holdDays = 30, erasing = 1, erased = 1, erasedBytes = 400, putBack = 1, putBackElsewhere = 2, erasedElsewhere = 3, erasedBefore = 4, tooLate = 5), r)
        // A size this phone does not know is no size.
        assertNull(CloudDeleteGate.result(run, setOf(id(1), id(9)), emptySet(), 30, sizes::get).heldBytes)
    }

    @Test
    fun aKeyThatCannotEraseIsNeverSaidToHaveErased() {
        val run = RemovalRun(RemovalEnd.DONE, purge = PurgeResult(erased = listOf(id(1)), hidden = 1, cannotErase = true))
        val r = CloudDeleteGate.result(run, emptySet(), setOf(id(1)), 30) { 10L }
        assertEquals(0, r.erased)
        assertNull("nothing is freed", r.erasedBytes?.takeIf { it > 0 })
        assertTrue(r.cannotErase)
        assertFalse("it is said", r.nothing)
        val paused = CloudDeleteGate.result(RemovalRun(RemovalEnd.DONE, purge = PurgeResult(paused = PurgePause.INDEX)), emptySet(), emptySet(), 30) { null }
        assertTrue(paused.erasePaused)
        assertFalse("a marker or a clock not ready yet is no damage", CloudDeleteGate.result(RemovalRun(RemovalEnd.DONE, purge = PurgeResult(paused = PurgePause.MARKER)), emptySet(), emptySet(), 30) { null }.erasePaused)
        assertTrue(CloudDeleteGate.result(RemovalRun(RemovalEnd.BUSY), emptySet(), emptySet(), 30) { null }.nothing)
    }

    @Test
    fun cancelTakesBackOnlyWhatNoRunHasStartedOn() {
        val t = Tombstone(id(3), 1, 2)
        val rows = listOf(
            RemovalRow(1, RemovalAction.DELETE, 30, 0, mutableListOf(RemovalItem(id(1), null), RemovalItem(id(2), null, wrote = t), RemovalItem(id(3), null, step = RemovalStep.MARKED))),
            RemovalRow(2, RemovalAction.ERASE_NOW, 0, 0, mutableListOf(RemovalItem(id(4), t))),
            // Put backs: one that waits, one a run has begun (taken), one whose entry is stored.
            RemovalRow(3, RemovalAction.PUT_BACK, 0, 0, mutableListOf(RemovalItem(id(5), t), RemovalItem(id(6), t, claimed = true), RemovalItem(id(7), t, step = RemovalStep.MARKED))),
        )
        val s = CloudDeleteGate.state(rows, DeleteWait.BUSY, CloudWhy.NEWER_FORMAT, DeleteResult(held = 1))
        // Of the four deletes and erases, the two no run has touched. No put back is Cancel's, taken or not.
        // The two a run has taken (one line recorded, one stored) may be in the cloud already: counted apart, never as "not sent".
        assertEquals(DeletesState(waitingDeletes = 4, waitingPutBacks = 3, cancellable = 2, wait = DeleteWait.BUSY, refused = CloudWhy.NEWER_FORMAT, result = DeleteResult(held = 1), begunDeletes = 2), s)
        assertEquals(DeletesState(), CloudDeleteGate.state(emptyList(), DeleteWait.NETWORK, null, null))
        // Every item taken by a run: nothing to cancel, so the card offers no Cancel.
        val taken = listOf(RemovalRow(1, RemovalAction.DELETE, 30, 0, mutableListOf(RemovalItem(id(1), null, wrote = t))), RemovalRow(2, RemovalAction.PUT_BACK, 0, 0, mutableListOf(RemovalItem(id(2), t, claimed = true))))
        assertEquals(0, CloudDeleteGate.state(taken, DeleteWait.NETWORK, null, null).cancellable)
        assertEquals("a put back that only waits is not counted either", 0, CloudDeleteGate.state(listOf(RemovalRow(1, RemovalAction.PUT_BACK, 0, 0, mutableListOf(RemovalItem(id(1), t)))), DeleteWait.NETWORK, null, null).cancellable)
    }

    @Test
    fun aSettledRemovalEndsWaitingRestoresAndDropsSavedCopiesAndAFailureOfEitherUndoesNothing() {
        val ended = ArrayList<Set<String>>()
        val forgot = ArrayList<Set<String>>()
        val settled = DeleteSettled(endRestores = { ended += it }, forgetSaved = { forgot += it })
        settled.deleted(setOf(id(1), id(2)))
        settled.gone(setOf(id(2)))
        assertEquals("a restore that waits for them ends them as deleted", listOf(setOf(id(1), id(2))), ended)
        assertEquals("saved copies go only once the time has come", listOf(setOf(id(2))), forgot)
        assertEquals(setOf(id(1), id(2)), settled.deleted)
        assertEquals(setOf(id(2)), settled.gone)
        // The removal is done in the cloud by then: what this phone could not settle is found by the next read of the list.
        val failing = DeleteSettled(endRestores = { throw IOException("queue") }, forgetSaved = { throw IllegalStateException("cache") })
        failing.deleted(setOf(id(3)))
        failing.gone(setOf(id(3)))
        assertEquals(setOf(id(3)), failing.deleted)
        assertEquals(setOf(id(3)), failing.gone)
    }

    @Test
    fun aPutBackAndAnEraseHandBackExactlyTheLineThatWasShown() {
        val shown = listOf(
            HeldItem(id(1), atMs = 111, purgeAfterMs = 999, kind = HeldKind.HELD),
            HeldItem(id(2), atMs = 222, purgeAfterMs = 888, kind = HeldKind.KEPT, phoneKey = "k"),
        )
        assertEquals(mapOf(id(1) to Tombstone(id(1), 111, 999), id(2) to Tombstone(id(2), 222, 888)), seenOf(shown))
        assertEquals(emptyMap<String, Tombstone>(), seenOf(emptyList()))
        // The rows the sheet draws carry the very items of the list that was read: nothing is looked up again by id between the row and the request.
        val due = HeldItem(id(3), atMs = 333, purgeAfterMs = now - 2 * day, kind = HeldKind.DUE)
        val page = com.markfoundry.gallery.ui.cloudlib.HeldPage.of(HeldList(known = true, items = shown + due), now)
        assertEquals(3, page.rows.size)
        for ((row, item) in page.rows.zip(shown + due)) assertTrue("the row holds the item as it was read", row.item === item)
        val erasable = com.markfoundry.gallery.ui.cloudlib.DeletedGrid.toErase(shown + due)
        assertTrue("Erase now takes the same items", erasable.size == 2 && erasable.zip(shown).all { (a, b) -> a === b })
        // The grid hands exactly those items on, a put back at once and an erase through its confirm step...
        val sheets = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/DeleteSheets.kt").readText()
        val grid = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/DeletedScreen.kt").readText()
        assertTrue(grid.contains("{ putBack(back) }") && grid.contains("putBack(listOf(item))"))
        assertTrue(grid.contains("{ erasing = gone }") && grid.contains("erasing = listOf(item)"))
        assertTrue(grid.contains("deletes, chosen, cannotErase,"))
        assertTrue(Regex("""deletes\.eraseNow\(chosen\)""").findAll(sheets).count() == 1)
        assertEquals("no other put back is asked from the screens", 1, Regex("""\.putBack\(""").findAll(sheets + grid).count())
        // ...and the entry point asks the writer for the ids of the rows it was handed, each with the line that was shown, and for nothing else:
        // only the rows the list offered the action for, once each.
        val entry = java.io.File("src/main/kotlin/com/markfoundry/gallery/backup/cloud/removal/PhoneCloudDeletes.kt").readText()
        // The entry point hands the rows to DeleteRequests (the same file), whose save functions are the only place the request is made.
        for ((action, offered, mode) in listOf(Triple("savePutBack", "canPutBack", "PutBack"), Triple("saveErase", "canEraseNow", "EraseNow"))) {
            val body = entry.substringAfter("    fun $action(items: List<HeldItem>): DeleteAsked {").substringBefore("\n    }")
            assertTrue(action, body.contains("val chosen = items.filter { it.$offered }.distinctBy { it.id }"))
            assertTrue(action, body.contains("writer.request(chosen.map { it.id }, RemovalMode.$mode, seenOf(chosen))"))
            assertEquals("$action: one request, of the rows chosen", 1, Regex("""\.request\(""").findAll(body).count())
        }
        assertTrue("the entry point's put back and erase go through those two", entry.contains("requests.savePutBack(items)") && entry.contains("requests.saveErase(items)"))
        // What that request is made of, for rows as the list offers them: a row with no such action is left out, a row handed twice is asked once.
        val handed = listOf(shown[0], shown[1], due, shown[0])
        val putBack = handed.filter { it.canPutBack }.distinctBy { it.id }
        assertEquals(listOf(id(1), id(2)), putBack.map { it.id })
        assertEquals(mapOf(id(1) to Tombstone(id(1), 111, 999), id(2) to Tombstone(id(2), 222, 888)), seenOf(putBack))
        assertFalse("an item that is due is not put back or erased by a request", due.canPutBack || due.canEraseNow)
    }
}
