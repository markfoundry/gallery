package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The move to Trash for a bucket (docs/CLOUD_DELETE.md 11 and 12.1, guards 1, 6 and 7) against a fake session: the look before each
 * batch compares the hash the photo was checked with, the look after it files a copy gone meanwhile so Put them back takes exactly
 * those, and nothing but Trash, in batches of at most 200, is ever asked.
 */
class BucketMoverTest {
    @get:Rule val tmp = TemporaryFolder()

    private val clock = FakeClock()
    private val lib = FakeLibrary(clock)
    private val session = FakeBucketSession()
    private val dest = FakeBucketSession.DEST
    private val requests = FakeRequests(lib)
    private val store by lazy { storeIn(tmp.root) }
    private var current: Pair<FreeUpDestination?, FreeUpRefusal?> = dest to null

    private fun mover(batchSize: Int = FreeUpLimits.BATCH_SIZE) = FreeUpMover(
        store, lib, BucketCopyReader(dest, session), FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, batchSize = batchSize, current = { current },
    )

    private fun path(id: Long) = FakeBucketSession.pathOf(id)

    /** [ids] checked with the bucket at [at], under [stamp], with their objects in it. */
    private fun checked(ids: LongRange, at: Long = clock.t - 60_000, stamp: String = dest.stamp): List<FreeUpRecord> {
        val out = ids.map { id ->
            val bytes = FakeLibrary.bytesOf(id, 64)
            val item = lib.add(id, bytes)
            val row = lib.entries.getValue(id).row
            session.copies[path(id)] = bytes.copyOf()
            FreeUpRecord(
                dest.target, stamp, id, item.relativePath + item.name, item.name, item.relativePath, item.mime, false, false,
                row.sizeBytes, row.modifiedSec * 1000, row.generation, Fingerprint.of(bytes.inputStream()).sha256, path(id), false,
                item.takenMs, "", FreeUpState.VERIFIED, verifiedAt = at,
            )
        }
        store.put(out)
        return out
    }

    private fun move(m: FreeUpMover = mover()) = runBlocking { withTimeout(20_000) { m.move(requests, { false }) {} } }

    private fun stateOf(id: Long) = store.get(dest.target, id)?.state

    @Test
    fun aCheckedPhotoGoesToTrashAndBothLooksCompareTheHashItWasCheckedWith() {
        val records = checked(1L..2L)
        val r = move()
        assertEquals(MoveEnd.DONE, r.end)
        assertEquals(2, r.moved)
        assertEquals(listOf(listOf(1L, 2L)), requests.trashCalls)
        // One look before the batch and one after it, each with the size and hash of the check.
        val want = records.associate { it.destPath to Fingerprint(it.sizeBytes, it.sha256) }
        assertEquals(listOf(want, want), session.looks)
        assertEquals(0, r.copyGone)
        assertEquals("", r.goneBatch)
    }

    @Test
    fun guard6_aCopyChangedOrGoneBeforeTheBatchKeepsItsPhoto() {
        checked(1L..3L)
        session.copies[path(2)] = FakeLibrary.bytesOf(99, 64) // rewritten with another hash, same size
        session.copies.remove(path(3)) // deleted on another device
        val r = move()
        assertEquals(listOf(listOf(1L)), requests.trashCalls)
        assertFalse(lib.trashed(2) == true)
        assertFalse(lib.trashed(3) == true)
        assertEquals(1, r.moved)
        assertTrue(stateOf(2) != FreeUpState.IN_TRASH && stateOf(3) != FreeUpState.IN_TRASH)
    }

    @Test
    fun guard6_aLookThatProvesNothingOrALostUnmeteredNetworkMovesNothing() {
        checked(1L..2L)
        session.lookAnswers[path(1)] = CopyLook.NOT_CHECKED
        session.lookAnswers[path(2)] = CopyLook.NOT_CHECKED
        move()
        assertTrue(requests.trashCalls.isEmpty())
        session.lookAnswers.clear()
        session.metered = true
        assertEquals(MoveEnd.DESTINATION_GONE, move().end)
        assertTrue(requests.trashCalls.isEmpty())
    }

    @Test
    fun guard6_aCopyGoneAfterTheMoveIsFiledSoPutThemBackTakesExactlyThose() {
        checked(1L..3L)
        // The look before the batch finds all three; another device erases one while the dialog is up.
        session.onLook = { session.onLook = { session.copies.remove(path(2)) } }
        val r = move()
        assertEquals(MoveEnd.DONE, r.end)
        assertEquals(3, r.moved)
        assertEquals(1, r.copyGone)
        assertEquals(FreeUpMover.goneBatchOf(r.batch), r.goneBatch)
        assertEquals(r.goneBatch, store.get(dest.target, 2)!!.batch)
        // The journal says so after the screen is gone, so the offer is made again until they are back.
        val counted = FreeUpCounts.summary(store.all(), dest, clock.t)
        assertEquals(1, counted.copyGone)
        assertEquals(listOf(r.goneBatch), counted.goneBatches)
        val back = runBlocking { mover().putBack(requests, r.goneBatch) }
        assertEquals(1, back.back)
        assertEquals(listOf(listOf(2L)), requests.restoreCalls)
        assertFalse(lib.trashed(2) == true)
        assertTrue(lib.trashed(1) == true && lib.trashed(3) == true)
        assertEquals(0, FreeUpCounts.summary(store.all(), dest, clock.t).copyGone)
        // The move's own Put them back still takes the rest.
        runBlocking { mover().putBack(requests, r.batch) }
        assertFalse(lib.trashed(1) == true || lib.trashed(3) == true)
    }

    @Test
    fun guard6_aLookAfterTheMoveThatCannotBeMadeMarksNothing() {
        checked(1L..2L)
        session.onLook = { session.onLook = { session.metered = true } }
        val r = move()
        assertEquals(2, r.moved)
        assertEquals(0, r.copyGone)
        assertTrue(store.all().none { it.batch.endsWith("/gone") })
    }

    @Test
    fun guard1_aCheckOfAnotherStampOrOlderThanADayOrABucketNoLongerCurrentFreesNothing() {
        checked(1L..1L, stamp = FreeUpRules.BUCKET_STAMP + "cd".repeat(32))
        assertEquals(MoveEnd.DESTINATION_CHANGED, move().end)
        checked(2L..2L, at = clock.t - FreeUpLimits.VALID_MS - 1)
        assertEquals(MoveEnd.NOTHING_TO_MOVE, move().end)
        checked(3L..3L)
        current = null to FreeUpRefusal.CLOUD_DESTINATION
        assertEquals(MoveEnd.DESTINATION_CHANGED, move().end)
        current = dest.copy(stamp = FreeUpRules.BUCKET_STAMP + "ef".repeat(32)) to null
        assertEquals(MoveEnd.DESTINATION_CHANGED, move().end)
        assertTrue(requests.trashCalls.isEmpty())
        assertTrue((1L..3L).none { lib.trashed(it) == true })
    }

    @Test
    fun guard7_onlyTrashIsAskedForInBatchesOfAtMostTwoHundred() {
        checked(1L..450L)
        val r = move()
        assertEquals(MoveEnd.DONE, r.end)
        assertEquals(listOf(200, 200, 50), requests.trashCalls.map { it.size })
        assertEquals(200, FreeUpLimits.BATCH_SIZE)
        // What the engine can ask of Android: Trash and Restore, nothing that deletes or empties Trash.
        assertEquals(setOf("trash", "restore"), TrashRequests::class.java.declaredMethods.filterNot { it.isSynthetic || it.name.startsWith("get") }.map { it.name }.toSet())
    }
}
