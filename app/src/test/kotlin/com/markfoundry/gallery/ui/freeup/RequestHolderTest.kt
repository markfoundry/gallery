package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.gallery.actions.ProcessDialogs
import com.markfoundry.gallery.convert.TrashWait
import com.markfoundry.gallery.freeup.FakeClock
import com.markfoundry.gallery.freeup.FakeCopies
import com.markfoundry.gallery.freeup.FakeLibrary
import com.markfoundry.gallery.freeup.FreeUpMover
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.freeup.FreeUpRunning
import com.markfoundry.gallery.freeup.FreeUpState
import com.markfoundry.gallery.freeup.MoveEnd
import com.markfoundry.gallery.freeup.MoveResult
import com.markfoundry.gallery.freeup.ReadLevel
import com.markfoundry.gallery.freeup.storeIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Who holds the shell's requests for the host: Free up space and Freed up hand over the one `MediaActions` of the shell, the screens
 * come and go in either order, and a move must find real requests at each batch. (`FreeUpHost` itself is a view model with a context;
 * the logic is here, in [RequestHolder], so it runs in a plain JVM test.)
 */
class RequestHolderTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The shell's one set of requests, which both screens of the activity hand over. */
    private val shell = FakeRequests()

    // NoRequests counts in the process's counters, which other tests read: they are put back as found.
    private var answersBefore = 0
    private var unaskedBefore = 0

    @Before
    fun noteTheProcessCounters() {
        answersBefore = ProcessDialogs.ANSWERED.get()
        unaskedBefore = ProcessDialogs.UNASKED.get()
    }

    @After
    fun putTheProcessCountersBack() {
        ProcessDialogs.ANSWERED.set(answersBefore)
        ProcessDialogs.UNASKED.set(unaskedBefore)
    }

    @Test
    fun readyThenFreedUpThenBackThenMoveStillSendsTheRequestThroughTheShell() {
        val holder = RequestHolder()
        val engine = FakeFreeUpEngine()
        engine.summaryAnswer = aSummary(verified = 5, verifiedBytes = 5_000)
        val c = controller(engine, { holder.current })
        val freeUp = Any()
        val freed = Any()
        val freeUpAgain = Any()
        // Free up space is on screen with its requests.
        holder.take(freeUp, shell)
        c.open()
        // To Freed up: the new screen composes (takes them) before the old one is disposed (lets go).
        holder.take(freed, shell)
        holder.release(freeUp, changingConfigurations = false)
        assertSame("Freed up still holds the shell's requests", shell, holder.current)
        // Back: Free up space composes again before Freed up is disposed.
        holder.take(freeUpAgain, shell)
        holder.release(freed, changingConfigurations = false)
        assertSame("Free up space holds them after the way back", shell, holder.current)
        engine.moveAnswer = { r, _, _ ->
            r.trash(listOf(anItem(1)))
            MoveResult(MoveEnd.DONE, moved = 1, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        assertEquals("the request went to the shell, not into nothing", 1, shell.trashed.size)
    }

    @Test
    fun aScreenOnTopLettingGoLeavesTheScreenUnderneathItsRequests() {
        val holder = RequestHolder()
        val underneath = FakeRequests()
        val onTop = FakeRequests()
        val a = Any()
        val b = Any()
        // Free up space (a), Freed up on top (b); Back before the transition ends: a's composition is kept and takes nothing again.
        holder.take(a, underneath)
        holder.take(b, onTop)
        assertSame(onTop, holder.current)
        holder.release(b, changingConfigurations = false)
        assertSame("the screen underneath has them back, not nothing", underneath, holder.current)
        holder.release(a, changingConfigurations = false)
        assertSame(NoRequests, holder.current)
    }

    @Test
    fun aScreenUnderneathLettingGoLeavesTheOneOnTopItsRequests() {
        val holder = RequestHolder()
        val underneath = FakeRequests()
        val onTop = FakeRequests()
        val a = Any()
        val b = Any()
        holder.take(a, underneath)
        holder.take(b, onTop)
        holder.release(a, changingConfigurations = false)
        assertSame(onTop, holder.current)
        // The screen underneath comes back and takes its requests again, over the one on top: a late release of it leaves the one on
        // top live. With one owner only, a's second take would have made it the owner and its release the last one: none.
        val again = FakeRequests()
        holder.take(a, again)
        assertSame(again, holder.current)
        holder.release(a, changingConfigurations = false)
        assertSame("the one on top has them, not nothing", onTop, holder.current)
        holder.release(b, changingConfigurations = false)
        assertSame(NoRequests, holder.current)
    }

    @Test
    fun theLatestHoldThatIsStillThereIsTheLiveOneWhateverTheOrderOfLeaving() {
        val holder = RequestHolder()
        val ra = FakeRequests()
        val rb = FakeRequests()
        val rc = FakeRequests()
        val a = Any()
        val b = Any()
        val c = Any()
        holder.take(a, ra)
        holder.take(b, rb)
        holder.take(c, rc)
        holder.release(c, changingConfigurations = false)
        assertSame("b, the latest left", rb, holder.current)
        // a takes its requests again (a screen composed again): it is now the latest.
        val ra2 = FakeRequests()
        holder.take(a, ra2)
        assertSame(ra2, holder.current)
        holder.take(c, rc)
        holder.release(c, changingConfigurations = false)
        assertSame("a took them again after b, so a is the latest left", ra2, holder.current)
        holder.release(a, changingConfigurations = false)
        assertSame(rb, holder.current)
    }

    @Test
    fun aHoldComposeForgetsLetsGoAndOneItAbandonsLetsGoToo() {
        val holder = RequestHolder()
        val first = FakeRequests()
        val second = FakeRequests()
        val a = ShellHold(holder, first) { false }
        assertSame("taken the moment it is made, while the screen composes", first, holder.current)
        a.onRemembered()
        val b = ShellHold(holder, second) { false }
        assertSame(second, holder.current)
        // The composition of b was thrown away before it was applied: it is never remembered, so never forgotten, and still lets go.
        b.onAbandoned()
        assertSame("the screen underneath has them back", first, holder.current)
        a.onForgotten()
        assertSame(NoRequests, holder.current)
    }

    @Test
    fun anAbandonedHoldNeverComesBackFromUnderneathAfterTheScreenOnTopLeaves() {
        val holder = RequestHolder()
        val abandoned = ShellHold(holder, FakeRequests()) { false }
        val live = ShellHold(holder, shell) { false }
        live.onRemembered()
        abandoned.onAbandoned()
        assertSame(shell, holder.current)
        live.onForgotten()
        assertSame("a dead composition's requests are not a hold underneath", NoRequests, holder.current)
    }

    @Test
    fun aHoldAsksWhetherTheActivityIsBeingMadeAgainWhenItLetsGoNotWhenItIsMade() {
        val holder = RequestHolder()
        var changing = false
        val hold = ShellHold(holder, shell) { changing }
        hold.onRemembered()
        changing = true
        hold.onForgotten()
        assertSame("kept until the new screen takes over", shell, holder.current)
        // Abandoned in a configuration change is kept the same way: nothing is underneath, so they stay as they were.
        val nextRequests = FakeRequests()
        val next = ShellHold(holder, nextRequests) { changing }
        next.onAbandoned()
        assertSame(nextRequests, holder.current)
        changing = false
        val last = ShellHold(holder, shell) { false }
        last.onForgotten()
        assertSame("neither of the gone holds comes back", NoRequests, holder.current)
    }

    @Test
    fun aGoneActivitysHoldNeverComesBackUnderneath() {
        val holder = RequestHolder()
        val old = FakeRequests()
        val oldToken = Any()
        holder.take(oldToken, old)
        // The activity is made again: the old composition lets go in the gap (kept), the new one takes over.
        holder.release(oldToken, changingConfigurations = true)
        val fresh = FakeRequests()
        val freshToken = Any()
        holder.take(freshToken, fresh)
        holder.release(freshToken, changingConfigurations = false)
        assertSame("not the old activity's requests", NoRequests, holder.current)
    }

    @Test
    fun aScreenLetsGoOnlyOfWhatItHandedOverItself() {
        val holder = RequestHolder()
        val a = Any()
        val b = Any()
        holder.take(a, shell)
        holder.take(b, shell)
        holder.release(a, changingConfigurations = false)
        assertSame(shell, holder.current)
        holder.release(b, changingConfigurations = false)
        assertSame("the last screen to leave lets them go", NoRequests, holder.current)
        // A late release of a token that no longer holds anything changes nothing.
        holder.take(Any(), shell)
        holder.release(a, changingConfigurations = false)
        assertSame(shell, holder.current)
    }

    @Test
    fun aScreenLeavingWhileAMoveRunsLeavesTheMoveItsRequests() {
        var moveRuns = true
        val holder = RequestHolder { moveRuns }
        val a = Any()
        holder.take(a, shell)
        holder.release(a, changingConfigurations = false)
        assertSame("a move is sending through them", shell, holder.current)
        // The move is over: the next screen to leave lets them go as ever.
        moveRuns = false
        holder.release(a, changingConfigurations = false)
        assertSame(NoRequests, holder.current)
    }

    @Test
    fun aScreenOnTopLeavingWhileAMoveRunsLeavesTheScreenUnderneathItsRequests() {
        val holder = RequestHolder { true }
        val underneath = FakeRequests()
        val onTop = FakeRequests()
        val a = Any()
        val b = Any()
        holder.take(a, underneath)
        holder.take(b, onTop)
        holder.release(b, changingConfigurations = false)
        // Not the gone screen's requests: the live ones are the screen underneath's.
        assertSame(underneath, holder.current)
        // Nothing left to take over: the move is not left with none.
        holder.release(a, changingConfigurations = false)
        assertSame(underneath, holder.current)
    }

    @Test
    fun anActivityMadeAgainKeepsTheRequestsUntilTheNewScreenTakesThemOver() {
        val holder = RequestHolder()
        val engine = FakeFreeUpEngine()
        engine.summaryAnswer = aSummary(verified = 5, verifiedBytes = 5_000)
        val c = controller(engine, { holder.current })
        val old = Any()
        val next = FakeRequests()
        holder.take(old, shell)
        c.open()
        // A font or language change: the old composition is disposed first, and a batch is sent in the gap before the new one takes over.
        holder.release(old, changingConfigurations = true)
        engine.moveAnswer = { r, _, _ ->
            r.trash(listOf(anItem(1)))
            holder.take(Any(), next)
            r.trash(listOf(anItem(2)))
            MoveResult(MoveEnd.DONE, moved = 2, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        assertEquals("the batch in the gap still had the shell's requests", 1, shell.trashed.size)
        assertEquals("and the next batch, after the new screen took over, went to the new screen's", 1, next.trashed.size)
    }

    @Test
    fun withNoScreenARequestIsCountedAsNotAskedAndSendsNothing() {
        val answers = ProcessDialogs.ANSWERED.get()
        val before = NoRequests.unasked
        assertNull(NoRequests.trash(listOf(anItem(1))))
        assertTrue("a trash request with nowhere to go counts as not asked", NoRequests.unasked > before)
        val mid = NoRequests.unasked
        assertNull(NoRequests.restore(listOf(anItem(1))))
        assertTrue("so does a restore", NoRequests.unasked > mid)
        ProcessDialogs.ANSWERED.incrementAndGet()
        assertEquals("the answers are the process's, as the real requests' are", ProcessDialogs.ANSWERED.get(), NoRequests.answered)
        assertTrue(NoRequests.answered > answers)
        // What the engine reads is the count of whatever the screen holds at that moment: through the forwarder over NoRequests, each
        // call is exactly one more not asked, in the process's own counter.
        val through = ForwardingRequests { NoRequests }
        val read = through.unasked
        assertNull(through.trash(listOf(anItem(1))))
        assertEquals(read + 1, through.unasked)
        assertEquals(ProcessDialogs.UNASKED.get(), through.unasked)
    }

    @Test
    fun aMoveWithNoRequestsEndsAsCouldNotAskAtOnceAndMovesNothing() {
        val clock = FakeClock()
        val lib = FakeLibrary(clock)
        val copies = FakeCopies()
        val dest = FakeCopies.DEST
        val store = storeIn(tmp.root)
        val records = (1L..2L).map { id ->
            val bytes = FakeLibrary.bytesOf(id, 64)
            val item = lib.add(id, bytes)
            val row = lib.entries.getValue(id).row
            val path = "2025/11/${item.name}"
            copies.files[path] = bytes.copyOf()
            FreeUpRecord(
                dest.target, dest.stamp, id, item.relativePath + item.name, item.name, item.relativePath, item.mime, false, false,
                row.sizeBytes, row.modifiedSec * 1000, row.generation, Fingerprint.of(bytes.inputStream()).sha256, path, false,
                item.takenMs, "", FreeUpState.VERIFIED, verifiedAt = clock.t - 60_000, groupSize = 1,
                readLevel = ReadLevel.WHOLE,
            )
        }
        store.put(records)
        val mover = FreeUpMover(store, lib, copies, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, inFull = false)
        val start = clock.t
        val r = runBlocking { withTimeout(20_000) { mover.move(ForwardingRequests { NoRequests }, { false }) {} } }
        assertEquals(MoveEnd.COULD_NOT_ASK, r.end)
        assertTrue("no wait for an answer to a dialog that was never there", clock.t - start < TrashWait.TIMEOUT_MS)
        assertEquals(FreeUpState.VERIFIED, store.get(dest.target, 1)?.state)
        assertEquals(FreeUpState.VERIFIED, store.get(dest.target, 2)?.state)
    }
}
