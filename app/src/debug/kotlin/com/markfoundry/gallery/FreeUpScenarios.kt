package com.markfoundry.gallery

import android.util.Log
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.FreeUpCheckState
import com.markfoundry.gallery.freeup.FreeUpDestination
import com.markfoundry.gallery.freeup.FreeUpEngine
import com.markfoundry.gallery.freeup.FreeUpOffer
import com.markfoundry.gallery.freeup.FreeUpOptions
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.FreeUpState
import com.markfoundry.gallery.freeup.FreeUpSummary
import com.markfoundry.gallery.freeup.FreeUpTrashNote
import com.markfoundry.gallery.freeup.FreeUpWhy
import com.markfoundry.gallery.freeup.KeptReason
import com.markfoundry.gallery.freeup.LookAgain
import com.markfoundry.gallery.freeup.MoveEnd
import com.markfoundry.gallery.freeup.MoveProgress
import com.markfoundry.gallery.freeup.MoveResult
import com.markfoundry.gallery.freeup.PutBackResult
import com.markfoundry.gallery.freeup.ReadLevel
import com.markfoundry.gallery.freeup.TrashRequests
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Debug builds only: the Free up space screens on the emulator without a real drive, a real backup or a real photo. [ScenarioEngine]
 * answers what a named scenario says and nothing else: it never opens MediaStore, a drive or the backup's files, and it moves
 * nothing. Started from `FreeUpHarnessActivity` (probe `screens`), see its header. The words, the page and the controller on screen
 * are the real ones.
 */
internal class ScenarioEngine(given: String) : FreeUpEngine {
    /** `bucket-<scenario>`: the same scenario with a bucket as destination (sealed-bucket/spec/CLOUD_DELETE.md 13.2), and `bucket-result-gone`. */
    private val bucket = given.startsWith("bucket-")
    val name = given.removePrefix("bucket-")
    private val dest = if (bucket) {
        FreeUpDestination("cloud:harness.invalid/photos/", "repo:harness", "", "Holiday bucket", "")
    } else {
        FreeUpDestination("saf:harness", "vol:harness", "content://harness", "Backup SSD", "HARNESS")
    }

    /** The destination's name, as the Back up page would give it. */
    val destName: String get() = dest.name

    /** An item no library has (its id is far past any MediaStore row), for a request that is asked for and never answered. */
    private val probeItem = MediaItem(
        id = 4_000_000_000_000L, isVideo = false, mime = "image/jpeg", name = "probe.jpg", takenMs = 0, dateSource = com.markfoundry.gallery.data.DateSource.TAKEN,
        sizeBytes = 1, width = 1, height = 1, durationMs = 0, bucket = "Probe", relativePath = "Pictures/Probe/", favorite = false,
    )

    private fun offer(
        count: Int = 9_812,
        bytes: Long = 41_200_000_000L,
        backedUp: Int = 11_000,
        kept: Map<KeptReason, Int> = mapOf(
            KeptReason.RECENT to 1_340, KeptReason.FAVOURITE to 212, KeptReason.ID_DATA to 96, KeptReason.PRIVATE_FOLDER to 41,
            KeptReason.NOT_BACKED_UP_AS_NOW to 18, KeptReason.CHANGED_TODAY to 7, KeptReason.SHARES_A_COPY to 11,
            if (bucket) KeptReason.CHANGED_SINCE_BACKUP to 9 else KeptReason.COPY_JUST_WRITTEN to 64,
        ),
    ) = FreeUpOffer(dest, count, bytes, 0, 0, kept, backedUp)

    private val checkedUntil = System.currentTimeMillis() + 20L * 60 * 60 * 1000
    private val trashEnds = System.currentTimeMillis() / 1000 + 30L * 24 * 60 * 60

    private fun counts(
        verified: Int = 0,
        verifiedBytes: Long = 0,
        noMatch: Map<FreeUpWhy, Int> = emptyMap(),
        backUpAgain: Int = 0,
        inTrash: Int = 0,
        inTrashBytes: Long = 0,
        freed: Int = 0,
        freedBytes: Long = 0,
        moving: Int = 0,
        copyGone: Int = 0,
    ) = FreeUpSummary(
        dest, verified, verifiedBytes, if (verified > 0) checkedUntil else 0L, noMatch, if (bucket) 0 else backUpAgain, moving, inTrash, inTrashBytes, if (inTrash > 0) trashEnds else 0L, freed, freedBytes, 0,
        copyGone = copyGone, goneBatches = if (copyGone > 0) listOf("m1/gone") else emptyList(),
    )

    /** What a check kept: a drive's copies missing or different; a bucket's not the same file, or with no checksum yet. */
    private val mismatch = if (bucket) mapOf(FreeUpWhy.COPY_DIFFERENT to 30, FreeUpWhy.NO_CHECKSUM to 12) else mapOf(FreeUpWhy.COPY_MISSING to 12, FreeUpWhy.COPY_DIFFERENT to 10)

    private val readyCounts = counts(verified = 9_790, verifiedBytes = 41_000_000_000L)
    private val refusalOf: FreeUpRefusal? = FreeUpRefusal.entries.firstOrNull { name == "blocked-" + it.name.lowercase().replace("_", "") }
    private var summaryNow: FreeUpSummary = when (name) {
        "ready", "moving", "ready-confirm", "result", "result-declined", "result-stopped", "result-couldnotask", "result-noanswer", "result-changed", "result-late", "result-rest", "result-locationlost", "result-putbackrest", "result-putbackgone", "result-threw", "result-threw-waiting", "result-noroom",
        "ready-android11", "ready-allowed",
        -> readyCounts
        "ready-mismatch", "result-gone" -> counts(verified = 9_790, verifiedBytes = 41_000_000_000L, noMatch = mismatch, backUpAgain = 22)
        "ready-nomatch" -> counts(noMatch = mismatch, backUpAgain = 22)
        "choose-intrash", "card-trash" -> counts(inTrash = 9_790, inTrashBytes = 41_000_000_000L)
        "choose-freed", "freed", "freed-two-drives", "card-offer-freed" -> counts(freed = 9_790, freedBytes = 41_000_000_000L)
        "host-ready" -> counts(verified = 9_790, verifiedBytes = 41_000_000_000L, freed = 12, freedBytes = 50_000_000L)
        "choose-both" -> counts(inTrash = 120, inTrashBytes = 480_000_000L, freed = 9_790, freedBytes = 41_000_000_000L)
        "choose-hanging" -> counts(moving = 200)
        "card-checked" -> readyCounts
        else -> counts()
    }

    val manage = if (name == "ready-android11") com.markfoundry.gallery.data.ManageStatus.UNSUPPORTED else if (name == "ready-allowed") com.markfoundry.gallery.data.ManageStatus.ALLOWED else com.markfoundry.gallery.data.ManageStatus.NOT_ALLOWED

    private val offerNow: FreeUpOffer? = when {
        refusalOf != null && refusalOf != FreeUpRefusal.NOT_CONNECTED -> null
        name == "choose-nothing" -> offer(count = 0, bytes = 0, kept = mapOf(KeptReason.RECENT to 1_340, KeptReason.FAVOURITE to 212, KeptReason.ID_DATA to 96))
        name == "choose-empty" -> offer(count = 0, bytes = 0, backedUp = 0, kept = emptyMap())
        name == "choose-freed" || name == "choose-intrash" || name == "freed" -> offer(count = 0, bytes = 0, backedUp = 0, kept = emptyMap())
        name == "choose-unreadable" -> null
        else -> offer()
    }

    private val check = MutableStateFlow(
        when (name) {
            "checking", "card-checking" -> FreeUpCheckState(running = true, done = 1_204, total = 9_812, bytesDone = 6_100_000_000L, bytesTotal = 41_200_000_000L)
            "checking-queued" -> FreeUpCheckState(queued = true)
            "checking-resuming" -> FreeUpCheckState(queued = true, lastEnd = CheckEnd.PAUSED, done = 1_204, total = 9_812)
            "choose-gone" -> FreeUpCheckState(lastEnd = CheckEnd.DESTINATION_GONE)
            else -> FreeUpCheckState()
        },
    )

    private val moveMode = when {
        name == "moving" -> "hang"
        name == "result-declined" -> "declined"
        name == "result-stopped" -> "stopped"
        name == "result-couldnotask" -> "couldnotask"
        name == "result-noanswer" -> "noanswer"
        name == "result-changed" -> "changed"
        name == "result-late" -> "late"
        name == "result-rest" -> "rest"
        name == "result-locationlost" -> "locationlost"
        name == "result-threw" -> "threw"
        name == "result-threw-waiting" -> "threwwaiting"
        name == "result-noroom" -> "noroom"
        name == "host-ready" -> "host"
        name == "result-gone" -> "gone"
        else -> "done"
    }

    override suspend fun refusal(): FreeUpRefusal? = refusalOf

    override suspend fun offer(options: FreeUpOptions): FreeUpOffer? = offerNow

    override fun startCheck(options: FreeUpOptions) {
        check.value = FreeUpCheckState(running = true, done = 1_204, total = 9_812, bytesDone = 6_100_000_000L, bytesTotal = 41_200_000_000L)
    }

    override fun stopCheck() {
        check.value = FreeUpCheckState()
    }

    override fun checkState(): Flow<FreeUpCheckState> = check

    /** `result-threw-waiting`: when Android's Allow lands (the journal then holds the photos IN_TRASH); 0 when nothing is due. */
    private var landsAtMs = 0L

    override suspend fun summary(): FreeUpSummary {
        if (landsAtMs > 0 && System.currentTimeMillis() >= landsAtMs) {
            landsAtMs = 0
            summaryNow = counts(inTrash = 200, inTrashBytes = 800_000_000L)
        }
        return summaryNow
    }

    override suspend fun move(requests: TrashRequests, counted: Set<Long>, stop: () -> Boolean, progress: (MoveProgress) -> Unit): MoveResult {
        progress(MoveProgress(2_000, 9_790))
        return when (moveMode) {
            "hang" -> awaitCancellation()
            "declined" -> MoveResult(MoveEnd.DECLINED, notMoved = 9_790)
            "stopped" -> {
                summaryNow = counts(verified = 5_790, verifiedBytes = 24_000_000_000L, inTrash = 4_000, inTrashBytes = 17_000_000_000L)
                MoveResult(MoveEnd.STOPPED, moved = 4_000, movedBytes = 17_000_000_000L, trashEndsSec = trashEnds, notMoved = 5_790, batch = "m1")
            }
            "couldnotask" -> MoveResult(MoveEnd.COULD_NOT_ASK, notMoved = 9_790)
            "rest" -> {
                summaryNow = counts(verified = 7_790, verifiedBytes = 32_000_000_000L, inTrash = 2_000, inTrashBytes = 9_000_000_000L)
                MoveResult(MoveEnd.DONE, moved = 2_000, movedBytes = 9_000_000_000L, trashEndsSec = trashEnds, notMoved = 7_790, batch = "m1")
            }
            "locationlost" -> MoveResult(MoveEnd.LOCATION_ACCESS_LOST, notMoved = 9_790)
            // The engine fails after some photos reached Trash: the page says it stopped and where to look, with no count.
            "threw" -> {
                summaryNow = counts(inTrash = 120, inTrashBytes = 480_000_000L)
                throw java.io.IOException("harness: the engine failed")
            }
            // The engine fails while the last batch's request is out: 200 wait for Android now, and 15 seconds later the Allow lands.
            "threwwaiting" -> {
                summaryNow = counts(moving = 200)
                landsAtMs = System.currentTimeMillis() + 15_000
                throw java.io.IOException("harness: the engine failed")
            }
            // A full disk at the last batch: 400 are in Trash, the journal has 200 of them IN_TRASH and 200 still MOVING.
            "noroom" -> {
                summaryNow = counts(inTrash = 200, inTrashBytes = 800_000_000L, moving = 200)
                MoveResult(MoveEnd.NO_ROOM, moved = 400, movedBytes = 1_600_000_000L, trashEndsSec = trashEnds, batch = "m1")
            }
            // The real requests of the shell, asked for one request that no library has (a job, cancelled at once): none to send it
            // through ends the move as could not ask, as it must; requests that are there end it as moved.
            "host" -> {
                val job = requests.trash(listOf(probeItem))
                Log.i("FreeUpHarness", "host: the move found requests=${job != null}")
                if (job == null) {
                    MoveResult(MoveEnd.COULD_NOT_ASK, notMoved = 9_790)
                } else {
                    job.cancel()
                    summaryNow = counts(inTrash = 1, inTrashBytes = 1_000)
                    MoveResult(MoveEnd.DONE, moved = 1, movedBytes = 1_000, trashEndsSec = trashEnds, batch = "m1")
                }
            }
            // One batch of 200 whose dialog was not answered in time: they wait for Android, and 15 seconds later the Allow lands.
            "noanswer" -> {
                summaryNow = counts(moving = 200)
                landsAtMs = System.currentTimeMillis() + 15_000
                MoveResult(MoveEnd.NO_ANSWER, waiting = 200, notMoved = 9_590, batch = "m1")
            }
            "late" -> {
                summaryNow = counts(inTrash = 9_786, inTrashBytes = 40_900_000_000L)
                MoveResult(MoveEnd.DONE, moved = 9_696, movedBytes = 40_500_000_000L, trashEndsSec = trashEnds, landedEarlier = 90, notOffered = 4, batch = "m1")
            }
            // A bucket's copy of one photo was erased on another device while the dialog was up: it is filed for its own Put them back.
            "gone" -> {
                summaryNow = counts(inTrash = 9_790, inTrashBytes = 41_000_000_000L, copyGone = 1)
                MoveResult(MoveEnd.DONE, moved = 9_790, movedBytes = 41_000_000_000L, trashEndsSec = trashEnds, batch = "m1", copyGone = 1, goneBatch = "m1/gone")
            }
            "changed" -> {
                summaryNow = counts(inTrash = 9_770, inTrashBytes = 40_900_000_000L)
                MoveResult(MoveEnd.DONE, moved = 9_770, movedBytes = 40_900_000_000L, trashEndsSec = trashEnds, changed = 18, alreadyInTrash = 2, putBack = 1, batch = "m1")
            }
            else -> {
                summaryNow = counts(inTrash = 9_790, inTrashBytes = 41_000_000_000L)
                MoveResult(MoveEnd.DONE, moved = 9_790, movedBytes = 41_000_000_000L, trashEndsSec = trashEnds, batch = "m1")
            }
        }
    }

    /** The screens' scenarios make no look: Look again says the bucket could not be looked at. */
    override suspend fun lookAfterMoves(): LookAgain = LookAgain(refusal = FreeUpRefusal.BUCKET_OFFLINE)

    override suspend fun putBackNotLooked(requests: TrashRequests): PutBackResult = PutBackResult(0, 0, 0)

    override suspend fun putBack(requests: TrashRequests, batch: String): PutBackResult {
        if (batch == "m1/gone") {
            summaryNow = counts(inTrash = 9_789, inTrashBytes = 40_990_000_000L)
            return PutBackResult(1, 1, 0)
        }
        // `result-putbackrest`: Android takes 200 at a time, so the rest are still in Trash and the result keeps its button.
        // `result-putbackgone`: some came back, some were already gone from Trash, some are still there (they add up to 9,790).
        if (name == "result-putbackgone") {
            summaryNow = counts(inTrash = 590, inTrashBytes = 2_400_000_000L)
            return PutBackResult(9_000, 9_790, 590, gone = 200)
        }
        // `result-noroom`: 200 were the engine's to put back, 200 are still MOVING in its journal (settled by the next tap).
        if (name == "result-noroom") {
            summaryNow = counts(inTrash = 0, moving = 200)
            return PutBackResult(200, 200, 0)
        }
        if (name == "result-noanswer") {
            summaryNow = counts()
            return PutBackResult(200, 200, 0)
        }
        if (name == "result-putbackrest") {
            summaryNow = counts(inTrash = 9_590, inTrashBytes = 40_000_000_000L)
            return PutBackResult(200, 9_790, 9_590)
        }
        summaryNow = counts()
        return PutBackResult(9_790, 9_790, 0)
    }

    override suspend fun recover(requests: TrashRequests?) = Unit

    private fun record(i: Int, state: FreeUpState, why: FreeUpWhy? = null, monthsAgo: Int = 0) = FreeUpRecord(
        target = if (name == "freed-two-drives" && i % 3 == 0) "saf:content://harness-old" else dest.target, stamp = if (name == "freed-two-drives" && i % 3 == 0) "vol:old" else dest.stamp, mediaId = i.toLong(), key = "k$i", name = "IMG_20260${1 + (i % 9)}${10 + i % 18}_${1000 + i}.jpg", folder = "DCIM/Camera/",
        mime = "image/jpeg", video = false, untyped = false, sizeBytes = 3_200_000L + i * 17_000L, modifiedMs = 1, generation = 1, sha256 = "00", destPath = "2026/${10 + i % 3}/IMG_${1000 + i}.jpg", favorite = false,
        takenMs = 1, group = "", state = state, why = why, freedAt = System.currentTimeMillis() - monthsAgo * 31L * 24 * 60 * 60 * 1000 - i * 3_600_000L,
        destName = if (name == "freed-two-drives" && i % 3 == 0) "Old memory card" else "",
        readLevel = ReadLevel.WHOLE,
    )

    override suspend fun noMatches(): List<FreeUpRecord> =
        (1..6).map { record(it, FreeUpState.NO_MATCH, mismatch.keys.toList()[it % 2]) }

    override suspend fun backUpAgain(): Int = 22

    override suspend fun freed(): List<FreeUpRecord> = if (name == "freed-empty") emptyList() else (1..24).map { record(it, FreeUpState.FREED, monthsAgo = it / 9) }

    override suspend fun trashNote(ids: Collection<Long>): FreeUpTrashNote? = null
}

/** The requests of a harness: nothing is ever sent, a move is the scenario's own answer. */
internal object HarnessRequests : TrashRequests {
    override val answered: Int get() = 0

    override fun trash(items: List<MediaItem>): Job? = null

    override fun restore(items: List<MediaItem>): Job? = null
}
