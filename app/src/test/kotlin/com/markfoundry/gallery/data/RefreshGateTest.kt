package com.markfoundry.gallery.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshGateTest {
    private fun stamp(generation: Long, access: Access = Access.FULL) = LibraryStamp(access, listOf("external_primary:v1:$generation"))

    @Test
    fun aRequestWhileLoadingRunsOnceMoreInsteadOfRestarting() {
        val gate = RefreshGate()
        assertTrue(gate.request())
        assertFalse(gate.request())
        assertFalse(gate.request())
        // Two requests while it ran: exactly one more load.
        assertTrue(gate.finished(stamp(1)))
        assertFalse(gate.finished(stamp(2)))
        assertTrue(gate.request())
    }

    /** A full load per camera shot in an app nobody is looking at: nothing loads off screen, and coming back loads once. */
    @Test
    fun changesHeardOffScreenLoadNothingUntilTheAppIsBack() {
        val gate = RefreshGate()
        gate.request()
        gate.started(Access.FULL)
        gate.read(stamp(1))
        gate.finished(stamp(1))
        var loads = 0
        // What the observer does with a change, and what resume does with the store's stamp.
        fun change(visible: Boolean) {
            if (gate.heard(visible) && gate.request()) loads++
        }
        fun resume(now: LibraryStamp) {
            if (!gate.covers(now) && gate.request()) {
                loads++
                gate.started(Access.FULL)
                gate.read(now)
                gate.finished(now)
            }
        }
        change(visible = false)
        change(visible = false)
        assertEquals(0, loads)
        // Back in the app: one load, even if the store's stamp reads the same as before.
        resume(stamp(1))
        assertEquals(1, loads)
        // And that load settles it: the next resume with nothing new loads nothing.
        resume(stamp(1))
        assertEquals(1, loads)
    }

    @Test
    fun aChangeHeardOnScreenLoads() {
        val gate = RefreshGate()
        assertTrue(gate.heard(visible = true))
        gate.request()
        gate.started(Access.FULL)
        gate.read(stamp(1))
        gate.finished(stamp(1))
        assertTrue("nothing was missed", gate.covers(stamp(1)))
    }

    /** A change heard off screen while a load runs: that load may have read the store before it, so resume still loads. */
    @Test
    fun aChangeMissedDuringALoadIsNotCoveredByThatLoad() {
        val gate = RefreshGate()
        gate.request()
        gate.started(Access.FULL)
        gate.read(stamp(1))
        assertFalse(gate.heard(visible = false))
        assertFalse(gate.finished(stamp(1)))
        assertFalse(gate.covers(stamp(1)))
        // The load resume asks for starts fresh and covers it.
        assertTrue(gate.request())
        gate.started(Access.FULL)
        gate.read(stamp(1))
        gate.finished(stamp(1))
        assertTrue(gate.covers(stamp(1)))
    }

    @Test
    fun theSameStoreNeedsNoLoad() {
        val gate = RefreshGate()
        assertFalse(gate.covers(stamp(1)))
        gate.request()
        gate.started(Access.FULL)
        gate.read(stamp(1))
        gate.finished(stamp(1))
        assertTrue(gate.covers(stamp(1)))
        assertFalse(gate.covers(stamp(2)))
        assertFalse(gate.covers(null))
    }

    @Test
    fun partialAccessAlwaysLoads() {
        val gate = RefreshGate()
        gate.request()
        gate.started(Access.PARTIAL)
        gate.finished(stamp(1, Access.PARTIAL))
        assertFalse(gate.covers(stamp(1, Access.PARTIAL)))
    }

    @Test
    fun aRunningLoadCoversTheResumeThatFollowsIt() {
        val gate = RefreshGate()
        gate.request()
        gate.started(Access.FULL)
        // Its stamp is not read yet: it started a moment ago, so it sees at least as much.
        assertTrue(gate.covers(stamp(5)))
        gate.read(stamp(5))
        assertTrue(gate.covers(stamp(5)))
        assertFalse(gate.covers(stamp(6)))
        // Another access level is another library.
        assertFalse(gate.covers(stamp(5, Access.PARTIAL)))
    }

    @Test
    fun aFailedLoadForgetsWhatItRead() {
        val gate = RefreshGate()
        gate.request()
        gate.started(Access.FULL)
        gate.finished(stamp(1))
        gate.request()
        gate.started(Access.FULL)
        gate.failed()
        assertFalse(gate.covers(stamp(1)))
        assertTrue(gate.request())
    }

    @Test
    fun aStateIsConfirmedOnlyWhileTheLatestTrashReadSucceeded() {
        val trash = TrashGate()
        val synced = IndexSnapshot(emptyList(), 3, confirmed = true, complete = true)
        assertFalse("nothing read yet", trash.allows(synced))
        trash.loading()
        trash.trashRead(ok = true)
        assertTrue(trash.allows(synced))
        assertFalse("the saved copy at start", trash.allows(IndexSnapshot(emptyList(), 4, confirmed = false, complete = true)))
        assertFalse("a first build's first rows", trash.allows(IndexSnapshot(emptyList(), 5, confirmed = true, complete = false)))
        // The next load's Trash read fails: later publishes (EXIF, date edits, verify) confirm nothing until one succeeds.
        trash.loading()
        assertFalse(trash.allows(synced))
        trash.trashRead(ok = false)
        assertFalse(trash.allows(IndexSnapshot(emptyList(), 6, confirmed = true, complete = true)))
        trash.loading()
        trash.trashRead(ok = true)
        assertTrue(trash.allows(IndexSnapshot(emptyList(), 7, confirmed = true, complete = true)))
    }
}
