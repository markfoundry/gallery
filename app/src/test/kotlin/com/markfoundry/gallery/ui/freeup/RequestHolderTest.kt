package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.gallery.actions.ProcessDialogs
import com.markfoundry.gallery.convert.TrashWait
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.freeup.FakeClock
import com.markfoundry.gallery.freeup.FakeCopies
import com.markfoundry.gallery.freeup.FakeLibrary
import com.markfoundry.gallery.freeup.FreeUpMover
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.freeup.FreeUpRunning
import com.markfoundry.gallery.freeup.FreeUpState
import com.markfoundry.gallery.freeup.MoveEnd
import com.markfoundry.gallery.freeup.MoveResult
import com.markfoundry.gallery.freeup.TrashRequests
import com.markfoundry.gallery.freeup.storeIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
    fun anActivityMadeAgainKeepsTheRequestsUntilTheNewScreenTakesThemOver() {
        val holder = RequestHolder()
        val engine = FakeFreeUpEngine()
        engine.summaryAnswer = aSummary(verified = 5, verifiedBytes = 5_000)
        val c = controller(engine, { holder.current })
        val old = Any()
        holder.take(old, shell)
        c.open()
        // A font or language change: the old composition is disposed first, and a batch is sent in the gap before the new one takes over.
        holder.release(old, changingConfigurations = true)
        engine.moveAnswer = { r, _, _ ->
            r.trash(listOf(anItem(1)))
            val next = FakeRequests()
            holder.take(Any(), next)
            r.trash(listOf(anItem(2)))
            MoveResult(MoveEnd.DONE, moved = 2, batch = "m1")
        }
        c.askMove()
        c.confirmMove()
        assertEquals("the batch in the gap still had the shell's requests", 1, shell.trashed.size)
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
        // The counts do not go back when the screen's real requests are put in their place: one count, the process's.
        val real: TrashRequests = object : TrashRequests {
            override val answered: Int get() = ProcessDialogs.ANSWERED.get()
            override val unasked: Int get() = ProcessDialogs.UNASKED.get()
            override fun trash(items: List<MediaItem>) = null
            override fun restore(items: List<MediaItem>) = null
        }
        assertTrue(real.unasked >= mid)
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
            )
        }
        store.put(records)
        val mover = FreeUpMover(store, lib, copies, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() })
        val start = clock.t
        val r = runBlocking { withTimeout(20_000) { mover.move(ForwardingRequests { NoRequests }, { false }) {} } }
        assertEquals(MoveEnd.COULD_NOT_ASK, r.end)
        assertTrue("no wait for an answer to a dialog that was never there", clock.t - start < TrashWait.TIMEOUT_MS)
        assertEquals(FreeUpState.VERIFIED, store.get(dest.target, 1)?.state)
        assertEquals(FreeUpState.VERIFIED, store.get(dest.target, 2)?.state)
    }
}
