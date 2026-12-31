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
 * The move to Trash for a bucket (sealed-bucket/spec/CLOUD_DELETE.md 11 and 12.1, guards 1, 6 and 7) against a fake session: the look before each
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

    /** The object ids being deleted from the cloud, as the reader is told at each read and look (null: not known now). */
    private var leaving: Set<String>? = emptySet()
    private var current: Pair<FreeUpDestination?, FreeUpRefusal?> = dest to null

    /** No other Trash request of the app since any request of these tests: a late Allow can be told from another feature's trash. */
    private val noneSince: () -> Long = { 0L }

    private fun mover(batchSize: Int = FreeUpLimits.BATCH_SIZE, otherTrashAt: () -> Long = { Long.MAX_VALUE }) = FreeUpMover(
        store, lib, BucketCopyReader(dest, session) { leaving }, FreeUpRunning(), clock::now, pause = { clock.t += it; yield() }, batchSize = batchSize, current = { current },
        inFull = false, otherTrashAt = otherTrashAt,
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
                readLevel = ReadLevel.WHOLE,
            )
        }
        store.put(out)
        return out
    }

    private fun move(m: FreeUpMover = mover(), otherTrashAt: (() -> Long)? = null) =
        runBlocking { withTimeout(20_000) { (if (otherTrashAt == null) m else mover(otherTrashAt = otherTrashAt)).move(requests, { false }) {} } }

    private fun stateOf(id: Long) = store.get(dest.target, id)?.state

    @Test
    fun aCheckedPhotoGoesToTrashAndBothLooksCompareTheHashItWasCheckedWith() {
        val records = checked(1L..2L)
        val r = move()
        assertEquals(MoveEnd.DONE, r.end)
        assertEquals(2, r.moved)
        assertEquals(listOf(listOf(1L, 2L)), requests.trashCalls)
        // A look before the batch, one right before Android is asked and one after, each with the size and hash of the check.
        val want = records.associate { it.destPath to Fingerprint(it.sizeBytes, it.sha256) }
        assertEquals(listOf(want, want), session.looks)
        assertEquals(listOf(want), session.afterLooks)
        assertEquals(0, r.copyGone)
        assertEquals(0, r.notLookedAfter)
        assertEquals("", r.goneBatch)
        assertTrue("looked at after the move", records.all { store.get(dest.target, it.mediaId)!!.lookedAfter })
    }

    @Test
    fun guard6_everyLookComparesTheTagEachReadBackGaveAndAnotherTagBeforeTheDialogKeepsThePhoto() {
        val records = checked(1L..3L).map { it.copy(copyTag = "w${it.mediaId}") }
        store.put(records)
        // Photo 3's check was made before tags were kept, or with a provider that gives none: its copy is looked at without one.
        store.put(listOf(records[2].copy(copyTag = "")))
        records.take(2).forEach { session.etags[it.destPath] = it.copyTag }
        // Photo 2's copy is written again after the batch's first look (its list entry as it was): the last look, right before the dialog, sees it.
        session.onLook = { session.onLook = { session.etags[path(2)] = "w2-again" } }
        val r = move()
        assertEquals(listOf(listOf(1L, 3L)), requests.trashCalls)
        assertEquals(FreeUpState.NO_MATCH to FreeUpWhy.COPY_DIFFERENT, store.get(dest.target, 2)!!.let { it.state to it.why })
        val tags = mapOf(path(1) to "w1", path(2) to "w2")
        assertEquals("the look before the batch and the last one before the dialog", listOf(tags, tags), session.lookTags)
        assertEquals(listOf(mapOf(path(1) to "w1")), session.afterLookTags)
        assertEquals(2, r.moved)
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
        // The looks before the batch find all three; another device erases one while the dialog is up.
        requests.onAsk = { session.copies.remove(path(2)) }
        val r = move()
        assertEquals(MoveEnd.DONE, r.end)
        assertEquals(3, r.moved)
        assertEquals(1, r.copyGone)
        assertEquals(FreeUpMover.goneBatchOf(r.batch), r.goneBatch)
        assertEquals(r.goneBatch, store.get(dest.target, 2)!!.batch)
        // The journal says so after the screen is gone, so the offer is made again until they are back.
        val counted = FreeUpCounts.summary(store.all(), dest, clock.t, inFull = false)
        assertEquals(1, counted.copyGone)
        assertEquals(listOf(r.goneBatch), counted.goneBatches)
        val back = runBlocking { mover().putBack(requests, r.goneBatch) }
        assertEquals(1, back.back)
        assertEquals(listOf(listOf(2L)), requests.restoreCalls)
        assertFalse(lib.trashed(2) == true)
        assertTrue(lib.trashed(1) == true && lib.trashed(3) == true)
        assertEquals(0, FreeUpCounts.summary(store.all(), dest, clock.t, inFull = false).copyGone)
        // The move's own Put them back still takes the rest.
        runBlocking { mover().putBack(requests, r.batch) }
        assertFalse(lib.trashed(1) == true || lib.trashed(3) == true)
    }

    @Test
    fun guard6_aLookAfterTheMoveThatCannotBeMadeIsCountedAndMadeByTheNextSession() {
        checked(1L..2L)
        // Off Wi-Fi while the dialog is up: no HEAD can go after the move.
        requests.onAsk = { session.metered = true }
        val r = move()
        assertEquals(2, r.moved)
        assertEquals(0, r.copyGone)
        assertEquals(2, r.notLookedAfter)
        assertTrue(store.all().none { it.batch.endsWith("/gone") || it.lookedAfter })
        assertEquals(2, FreeUpCounts.summary(store.all(), dest, clock.t, inFull = false).notLookedAfter)
        // The next session (a check's, or a move's) looks: one gone meanwhile is filed under its own move's gone batch.
        session.metered = false
        session.copies.remove(path(1))
        assertEquals(AfterLookCount(gone = 1, there = 1, pending = 0), AfterMoveLook.run(store, BucketCopyReader(dest, session) { leaving }))
        assertEquals(FreeUpMover.goneBatchOf(r.batch), store.get(dest.target, 1)!!.batch)
        assertTrue(store.get(dest.target, 2)!!.lookedAfter)
        val after = FreeUpCounts.summary(store.all(), dest, clock.t, inFull = false)
        assertEquals(0, after.notLookedAfter)
        assertEquals(listOf(FreeUpMover.goneBatchOf(r.batch)), after.goneBatches)
    }

    @Test
    fun guard6_lookAgainLooksAtThisBucketsOwnAndCountsTheRestAsElsewhereWithoutVouching() {
        checked(1L..3L)
        requests.onAsk = { session.metered = true }
        move()
        session.metered = false
        // One moved against another key of this bucket: not this session's to speak for.
        store.put(listOf(store.get(dest.target, 3)!!.copy(stamp = "another-key")))
        session.copies.remove(path(1))
        val asked = mutableListOf<Set<String>>()
        // No session could be opened, for whatever reason: nothing is written, and the reason is what is said, as it was given.
        for (why in listOf(LookAgain(refusal = FreeUpRefusal.BUCKET_LIST_DAMAGED), LookAgain(refusal = FreeUpRefusal.BUCKET_WRONG_KEY), LookAgain(busy = true), LookAgain(refusal = FreeUpRefusal.BUCKET_OFFLINE))) {
            assertEquals(why, runBlocking { AfterMoveLook.again(store, dest) { _, paths -> asked += paths; why } })
        }
        // A list it cannot write: no room, said as that, and nothing marked.
        assertEquals(LookAgain(noRoom = true), runBlocking { AfterMoveLook.again(store, dest) { _, paths -> asked += paths; throw FreeUpStoreFull() } })
        assertEquals(3, FreeUpCounts.summary(store.all(), dest, clock.t, inFull = false).notLookedAfter)
        asked.clear()
        val r = runBlocking { AfterMoveLook.again(store, dest) { _, paths -> asked += paths; LookAgain(AfterMoveLook.run(store, BucketCopyReader(dest, session) { leaving })) } }
        assertEquals(LookAgain(AfterLookCount(gone = 1, there = 1, pending = 0, elsewhere = 1)), r)
        assertEquals(listOf(setOf(path(1), path(2))), asked)
        assertTrue(FreeUpMover.isGoneBatch(store.get(dest.target, 1)!!.batch))
        assertFalse(store.get(dest.target, 3)!!.lookedAfter)
        // The backup goes to a drive now: none can be looked at, and no session is asked for.
        asked.clear()
        val drive = FreeUpDestination(target = "saf:tree", stamp = "vol:1", treeUri = "tree", name = "Stick", volumeId = "1")
        assertEquals(LookAgain(AfterLookCount(elsewhere = 1)), runBlocking { AfterMoveLook.again(store, drive) { _, paths -> asked += paths; LookAgain(AfterLookCount()) } })
        assertEquals(LookAgain(AfterLookCount(elsewhere = 1)), runBlocking { AfterMoveLook.again(store, null) { _, paths -> asked += paths; LookAgain(AfterLookCount()) } })
        assertTrue(asked.isEmpty())
    }

    @Test
    fun guard6_lookAgainForTheBackupsOwnBucketThatCannotBeUsedNowSaysWhyAndNeverCallsItAnotherOne() {
        checked(1L..2L)
        requests.onAsk = { session.metered = true }
        move()
        session.metered = false
        // Besides this bucket's two: one moved against another bucket, and one under another key of this one (no key is known now).
        val other = FreeUpDestination.BUCKET_PREFIX + "s3.example.invalid/other/"
        store.put(listOf(store.get(dest.target, 2)!!.copy(target = other, mediaId = 9), store.get(dest.target, 2)!!.copy(mediaId = 8, stamp = "another-key")))
        val asked = mutableListOf<Set<String>>()
        fun again(refused: RefusedBucket?) = runBlocking { AfterMoveLook.again(store, null, refused) { _, paths -> asked += paths; LookAgain(AfterLookCount()) } }
        // Consent off, the saved key, the place: the backup's own bucket says why, as the phone gave it, with the other bucket's among them.
        for (why in listOf(FreeUpRefusal.BUCKET_NO_CONSENT, FreeUpRefusal.BUCKET_WRONG_KEY, FreeUpRefusal.CLOUD_DESTINATION)) {
            assertEquals("$why", LookAgain(refusal = why), again(RefusedBucket(dest.target, why)))
        }
        // No backup, or a refused bucket none of them was moved against: none can be looked at from here.
        assertEquals(LookAgain(AfterLookCount(elsewhere = 4)), again(null))
        assertEquals(LookAgain(AfterLookCount(elsewhere = 4)), again(RefusedBucket(FreeUpDestination.BUCKET_PREFIX + "s3.example.invalid/empty/", FreeUpRefusal.BUCKET_NO_CONSENT)))
        // Nothing was asked, and nothing written.
        assertTrue(asked.isEmpty())
        assertEquals(4, AfterMoveLook.pending(store.all()).size)
    }

    @Test
    fun putThemBackForTheNotLookedTakesExactlyThoseEvenFromAMixedBatch() {
        checked(1L..2L)
        // The look after the move: photo 1's HEAD answers, photo 2's does not (a mixed batch).
        requests.onAsk = { session.lookAfterAnswers[path(2)] = CopyLook.NOT_CHECKED }
        val r = move()
        assertEquals(1, r.notLookedAfter)
        assertTrue(store.get(dest.target, 1)!!.lookedAfter)
        assertEquals(listOf(2L), AfterMoveLook.pending(store.all()).map { it.mediaId })
        val back = runBlocking { mover().putBackNotLooked(requests) }
        assertEquals(1, back.back)
        assertEquals(listOf(listOf(2L)), requests.restoreCalls)
        assertTrue(lib.trashed(1) == true)
        assertFalse(lib.trashed(2) == true)
        assertEquals(0, FreeUpCounts.summary(store.all(), dest, clock.t, inFull = false).notLookedAfter)
    }

    @Test
    fun guard6_aCopyGoneOrALostNetworkRightBeforeTheDialogKeepsItsPhoto() {
        checked(1L..3L)
        // After the look before the batch and the photos' second read, right before Android is asked: one erased.
        session.onLook = { session.onLook = { session.copies.remove(path(2)) } }
        val r = move()
        assertEquals(listOf(listOf(1L, 3L)), requests.trashCalls)
        assertEquals(FreeUpState.NO_MATCH, stateOf(2))
        assertEquals(FreeUpWhy.COPY_MISSING, store.get(dest.target, 2)!!.why)
        assertEquals(2, r.moved)
        // Off Wi-Fi there instead: nothing is asked.
        checked(4L..5L)
        session.onLook = { session.metered = true }
        val gone = move()
        assertEquals(MoveEnd.DESTINATION_GONE, gone.end)
        assertEquals(1, requests.trashCalls.size)
        assertEquals(2, gone.notMoved)
        assertTrue(stateOf(4) == FreeUpState.VERIFIED && stateOf(5) == FreeUpState.VERIFIED)
    }

    @Test
    fun guard1_aMoveThatCrossesTheTwentyFourHoursOfItsCheckStopsSending() {
        checked(1L..3L, at = clock.t - FreeUpLimits.VALID_MS + 60_000)
        // The first batch's dialog stays up for two minutes: the check is then more than a day old.
        requests.onAsk = { clock.t += 120_000 }
        val r = move(mover(batchSize = 1))
        assertEquals(listOf(listOf(1L)), requests.trashCalls)
        assertEquals(1, r.moved)
        assertEquals(2, r.expired)
        assertEquals(0, r.notMoved)
        assertTrue(stateOf(2) == FreeUpState.VERIFIED && stateOf(3) == FreeUpState.VERIFIED)
    }

    @Test
    fun guard1_aBucketThatIsAnotherAfterTheFirstBatchGetsNothingMore() {
        checked(1L..2L)
        requests.onAsk = { current = dest.copy(stamp = FreeUpRules.BUCKET_STAMP + "ef".repeat(32)) to null }
        val r = move(mover(batchSize = 1))
        assertEquals(MoveEnd.DESTINATION_CHANGED, r.end)
        assertEquals(1, r.moved)
        assertEquals(listOf(listOf(1L)), requests.trashCalls)
        assertFalse(lib.trashed(2) == true)
    }

    @Test
    fun guard6_photosThatReachedTrashOutsideTheirBatchAreLookedAtToo() {
        // A late Allow found at the gate: photo 1 of an earlier request, in Trash with its checked bytes; its copy erased since.
        checked(1L..2L)
        store.put(store.get(dest.target, 1)!!.copy(batch = "m0/0", sentAt = clock.t - 60_000))
        lib.trash(1)
        requests.onAsk = { session.copies.remove(path(1)) }
        val r = move(otherTrashAt = noneSince)
        assertEquals(1, r.landedEarlier)
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
        assertEquals(FreeUpMover.goneBatchOf("m0"), store.get(dest.target, 1)!!.batch)
        assertEquals(1, r.copyGone)
        assertTrue(store.get(dest.target, 2)!!.lookedAfter)
        // One a kill left, settled into Trash before this move: looked at first, filed under its own move.
        checked(3L..4L)
        store.put(store.get(dest.target, 3)!!.copy(state = FreeUpState.IN_TRASH, batch = "m7/0", sentAt = clock.t - 60_000))
        lib.trash(3)
        session.copies.remove(path(3))
        move(otherTrashAt = noneSince)
        assertEquals(FreeUpMover.goneBatchOf("m7"), store.get(dest.target, 3)!!.batch)
        assertEquals(listOf(FreeUpMover.goneBatchOf("m0"), FreeUpMover.goneBatchOf("m7")), FreeUpCounts.summary(store.all(), null, clock.t, inFull = false).goneBatches)
    }

    @Test
    fun guard6_aPhotoMovedAgainHasNoLookAfterUntilItsNewMoveIsLookedAt() {
        checked(1L..1L)
        move()
        assertTrue(store.get(dest.target, 1)!!.lookedAfter)
        runBlocking { mover().putBack(requests, store.get(dest.target, 1)!!.batch) }
        // Checked again and moved again, and the look after this move cannot be made: it is pending again.
        val row = lib.entries.getValue(1).row
        store.put(
            store.get(dest.target, 1)!!.copy(
                state = FreeUpState.VERIFIED, verifiedAt = clock.t - 1_000, why = null, sizeBytes = row.sizeBytes, modifiedMs = row.modifiedSec * 1000, generation = row.generation,
            ),
        )
        requests.onAsk = { session.metered = true }
        val r = move()
        assertEquals(1, r.moved)
        assertFalse(store.get(dest.target, 1)!!.lookedAfter)
        assertEquals(1, r.notLookedAfter)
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

    // ------------------------------------------------------------------------ a delete from the cloud that waits

    private fun idOf(n: Long) = path(n).substringAfterLast('/')

    @Test
    fun aDeleteSavedAfterTheCheckKeepsThePhotoAtTheLastLookBeforeTheMove() {
        checked(1L..3L)
        // Checked and offered; then the user deleted 2 from the cloud, and the request has not been sent (the cloud still lists it).
        leaving = setOf(idOf(2))
        val r = move()
        assertEquals(listOf(listOf(1L, 3L)), requests.trashCalls)
        assertEquals(2, r.moved)
        assertEquals(FreeUpState.NO_MATCH, store.get(dest.target, 2)!!.state)
        assertEquals(FreeUpWhy.COPY_MISSING, store.get(dest.target, 2)!!.why)
    }

    @Test
    fun aDeleteSavedWhileTheCloudIsBeingLookedAtStillKeepsThePhoto() {
        checked(1L..2L)
        session.onLook = { leaving = setOf(idOf(1)) }
        move()
        assertEquals(listOf(listOf(2L)), requests.trashCalls)
    }

    @Test
    fun withTheSavedRequestsUnreadableNothingMoves() {
        checked(1L..2L)
        leaving = null
        val r = move()
        assertTrue(requests.trashCalls.isEmpty())
        assertEquals(0, r.moved)
    }

    @Test
    fun aDeleteSavedAfterTheMoveFilesThePhotoAsCopyGoneSoItCanBePutBack() {
        checked(1L..2L)
        requests.onAsk = { leaving = setOf(idOf(1)) }
        move()
        val one = store.get(dest.target, 1)!!
        assertEquals(FreeUpState.IN_TRASH, one.state)
        assertTrue("filed under its move's gone batch", FreeUpMover.isGoneBatch(one.batch))
        assertFalse(FreeUpMover.isGoneBatch(store.get(dest.target, 2)!!.batch))
    }
}
