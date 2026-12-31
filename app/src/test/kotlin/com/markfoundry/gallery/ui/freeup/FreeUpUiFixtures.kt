package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.data.ManageStatus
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
import com.markfoundry.gallery.freeup.MoveEnd
import com.markfoundry.gallery.freeup.MoveProgress
import com.markfoundry.gallery.freeup.MoveResult
import com.markfoundry.gallery.freeup.PutBackResult
import com.markfoundry.gallery.freeup.ReadLevel
import com.markfoundry.gallery.freeup.TrashRequests
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import com.markfoundry.gallery.data.MediaItem

/** Fixed locale and zone for every text test: the words and dates do not depend on the machine running them. */
internal val US: Locale = Locale.US
internal val UTC = ZoneOffset.UTC

internal const val DRIVE = "Backup SSD"

internal fun destination() = FreeUpDestination(target = "saf:tree", stamp = "vol:1234-abcd", treeUri = "content://tree", name = DRIVE, volumeId = "1234-ABCD")

internal fun anOffer(
    count: Int = 9_812,
    bytes: Long = 41_200_000_000L,
    backedUp: Int = 11_000,
    checked: Int = 0,
    kept: Map<KeptReason, Int> = mapOf(KeptReason.RECENT to 1_340, KeptReason.FAVOURITE to 212),
) = FreeUpOffer(destination(), count, bytes, checked, 0, kept, backedUp)

internal fun aSummary(
    verified: Int = 0,
    verifiedBytes: Long = 0,
    noMatch: Map<FreeUpWhy, Int> = emptyMap(),
    backUpAgain: Int = 0,
    inTrash: Int = 0,
    inTrashBytes: Long = 0,
    trashEndsSec: Long = 0,
    freed: Int = 0,
    freedBytes: Long = 0,
    moving: Int = 0,
    until: Long = if (verified > 0) 1_800_000_000_000L else 0L,
) = FreeUpSummary(destination(), verified, verifiedBytes, until, noMatch, backUpAgain, moving, inTrash, inTrashBytes, trashEndsSec, freed, freedBytes, 0)

/** The screen after its first read: [offer] and nothing else unless given. */
internal fun loaded(
    offer: FreeUpOffer? = anOffer(),
    refusal: FreeUpRefusal? = null,
    summary: FreeUpSummary = aSummary(),
    check: FreeUpCheckState = FreeUpCheckState(),
    options: FreeUpOptions = FreeUpOptions(),
    manage: ManageStatus = ManageStatus.NOT_ALLOWED,
) = FreeUpUi(
    loaded = true, options = options, driveName = DRIVE, refusal = refusal, couldNotRead = offer == null && refusal == null,
    offer = offer, summary = summary, check = check, manage = manage, nowMs = 1_700_000_000_000L,
)

internal fun record(
    id: Long,
    state: FreeUpState = FreeUpState.FREED,
    size: Long = 1_000,
    freedAt: Long = 1_800_000_000_000L,
    why: FreeUpWhy? = null,
    verifiedAt: Long = 0,
    target: String = "saf:tree",
    stamp: String = "vol:1234-abcd",
    destName: String = "",
) = FreeUpRecord(
    target = target, stamp = stamp, mediaId = id, key = "k$id", name = "IMG_$id.jpg", folder = "DCIM/Camera/", mime = "image/jpeg", video = false,
    untyped = false, sizeBytes = size, modifiedMs = 1_000, generation = 1, sha256 = "aa", destPath = "p/$id", favorite = false, takenMs = 1, group = "",
    state = state, why = why, freedAt = freedAt, verifiedAt = verifiedAt, destName = destName,
    readLevel = ReadLevel.WHOLE,
)

internal fun anItem(id: Long = 7) = MediaItem(
    id = id, isVideo = false, mime = "image/jpeg", name = "IMG_$id.jpg", takenMs = 0, dateSource = com.markfoundry.gallery.data.DateSource.TAKEN, sizeBytes = 1, width = 1,
    height = 1, durationMs = 0, bucket = "Camera", relativePath = "DCIM/Camera/", favorite = false,
)

/** The requests a screen hands the engine: they only count, the fake engine decides what "moves". */
internal class FakeRequests : TrashRequests {
    override var answered = 0
    override var unasked = 0
    val trashed = ArrayList<List<MediaItem>>()
    val restored = ArrayList<List<MediaItem>>()

    override fun trash(items: List<MediaItem>): Job? {
        trashed += items
        return null
    }

    override fun restore(items: List<MediaItem>): Job? {
        restored += items
        return null
    }
}

/** An engine that answers what it is told and writes down what it was asked, in order. */
internal class FakeFreeUpEngine : FreeUpEngine {
    val calls = ArrayList<String>()
    var refusalAnswer: FreeUpRefusal? = null
    var offerAnswer: FreeUpOffer? = anOffer()
    var summaryAnswer: FreeUpSummary = aSummary()
    val check = MutableStateFlow(FreeUpCheckState())
    var moveAnswer: suspend (TrashRequests, () -> Boolean, (MoveProgress) -> Unit) -> MoveResult = { _, _, _ -> MoveResult(MoveEnd.DONE, moved = 1) }
    var putBackAnswer = 0
    var putBackStill = 0
    var putBackBusy = false
    var putBackGone = 0

    /** How many the engine says it was asked to put back; by default what came back and what is still in Trash. */
    var putBackTotal: Int? = null
    var savedOptionsAnswer: FreeUpOptions? = null

    /** The kept choices were put back to Full by a Quick check that stopped itself; a start takes the mark away, as the store does. */
    var quickStoppedAnswer = false
    var savedOptionsGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var backUpAgainAnswer = 0
    var putBackGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var backUpAgainGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var noMatchList: List<FreeUpRecord> = emptyList()
    var freedList: List<FreeUpRecord> = emptyList()
    var startedWith: FreeUpOptions? = null
    var offeredFor = ArrayList<FreeUpOptions>()
    var recovered = 0
    val recoveredWith = ArrayList<TrashRequests?>()

    /** The calls (by name: "refusal", "offer", "startCheck", "summary", "putBack", "backUpAgain", "savedOptions") that throw. */
    val throwOn = HashSet<String>()

    /** An answer that depends on the choices, and a wait that depends on them (a slow read of some choices, a fast one of others). */
    var offerFor: ((FreeUpOptions) -> FreeUpOffer?)? = null
    var offerGateFor: ((FreeUpOptions) -> kotlinx.coroutines.CompletableDeferred<Unit>?)? = null

    private fun boom(call: String) {
        if (call in throwOn) throw IllegalStateException("the engine failed in $call")
    }

    override suspend fun refusal(): FreeUpRefusal? {
        calls += "refusal"
        boom("refusal")
        return refusalAnswer
    }

    override suspend fun offer(options: FreeUpOptions): FreeUpOffer? {
        calls += "offer"
        offeredFor += options
        boom("offer")
        offerGateFor?.invoke(options)?.await()
        return offerFor?.invoke(options) ?: offerAnswer
    }

    override fun startCheck(options: FreeUpOptions) {
        calls += "startCheck"
        boom("startCheck")
        startedWith = options
        // The engine keeps the choices a check is started with: they are what a move uses.
        savedOptionsAnswer = options
        quickStoppedAnswer = false
    }

    override suspend fun quickStopped(): Boolean = quickStoppedAnswer

    override fun stopCheck() {
        calls += "stopCheck"
    }

    override fun checkState(): Flow<FreeUpCheckState> = check

    /** Runs at every read of the journal, before it answers: what the page shows at that moment. */
    var onSummary: () -> Unit = {}

    override suspend fun summary(): FreeUpSummary {
        calls += "summary"
        onSummary()
        boom("summary")
        return summaryAnswer
    }

    /** The ids each move was given. */
    val movedIds = ArrayList<Set<Long>>()

    override suspend fun move(requests: TrashRequests, counted: Set<Long>, stop: () -> Boolean, progress: (MoveProgress) -> Unit): MoveResult {
        calls += "move"
        movedIds += counted
        return moveAnswer(requests, stop, progress)
    }

    /** Runs inside every put back, as the engine's own requests would (a request shown, answered or not, moves the shell's counts). */
    var onPutBack: () -> Unit = {}

    /** What "Look again" answers, and what the journal says afterwards. */
    var lookAnswer = com.markfoundry.gallery.freeup.LookAgain(refusal = FreeUpRefusal.BUCKET_OFFLINE)
    var onLook: () -> Unit = {}

    override suspend fun lookAfterMoves(): com.markfoundry.gallery.freeup.LookAgain {
        calls += "lookAfterMoves"
        onLook()
        return lookAnswer
    }

    var unlookedBack = PutBackResult(0, 0, 0)
    var onPutBackUnlooked: () -> Unit = {}

    override suspend fun putBackNotLooked(requests: TrashRequests): PutBackResult {
        calls += "putBackNotLooked"
        onPutBackUnlooked()
        return unlookedBack
    }

    override suspend fun putBack(requests: TrashRequests, batch: String): PutBackResult {
        calls += "putBack:$batch"
        boom("putBack")
        onPutBack()
        putBackGate?.await()
        return PutBackResult(putBackAnswer, putBackTotal ?: (putBackAnswer + putBackStill + putBackGone), putBackStill, putBackBusy, putBackGone)
    }

    override suspend fun savedOptions(): FreeUpOptions? {
        boom("savedOptions")
        // What the engine held when this read began: a slow read answers with that, not with what a check saved meanwhile.
        val answer = savedOptionsAnswer
        savedOptionsGate?.await()
        return answer
    }

    override suspend fun recover(requests: TrashRequests?) {
        calls += "recover"
        recovered++
        recoveredWith += requests
    }

    override suspend fun noMatches(): List<FreeUpRecord> {
        boom("noMatches")
        return noMatchList
    }

    override suspend fun backUpAgain(): Int {
        calls += "backUpAgain"
        boom("backUpAgain")
        backUpAgainGate?.await()
        return backUpAgainAnswer
    }

    override suspend fun freed(): List<FreeUpRecord> {
        boom("freed")
        return freedList
    }

    override suspend fun trashNote(ids: Collection<Long>): FreeUpTrashNote? = null

    fun count(call: String) = calls.count { it == call }
}

/** A scope that runs a launch at once, up to its first real wait: the tests then read the state right after a call. */
internal fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

internal fun controller(
    engine: FreeUpEngine,
    requests: TrashRequests = FakeRequests(),
    manage: ManageStatus = ManageStatus.NOT_ALLOWED,
    settleEveryMs: Long = 4_000,
    maxSettleReads: Int = 45,
) = controller(engine, { requests }, manage, settleEveryMs, maxSettleReads)

internal fun controller(
    engine: FreeUpEngine,
    requests: () -> TrashRequests,
    manage: ManageStatus = ManageStatus.NOT_ALLOWED,
    settleEveryMs: Long = 4_000,
    maxSettleReads: Int = 45,
) = FreeUpController(
    engine, requests, testScope(), driveName = { DRIVE }, manage = { manage }, clock = { 1_700_000_000_000L }, startWaitMs = 50,
    settleEveryMs = settleEveryMs, maxSettleReads = maxSettleReads,
)

/** Waits (real time, up to two seconds) until [done] holds. */
internal fun waitFor(what: String = "the state", done: () -> Boolean) {
    val end = System.nanoTime() + 2_000_000_000L
    while (!done()) {
        check(System.nanoTime() < end) { "gave up waiting for $what" }
        Thread.sleep(5)
    }
}

internal fun checking(done: Int = 1_204, total: Int = 9_812, bytesDone: Long = 6_100_000_000L, bytesTotal: Long = 41_200_000_000L, end: CheckEnd? = null) =
    FreeUpCheckState(running = true, done = done, total = total, bytesDone = bytesDone, bytesTotal = bytesTotal, lastEnd = end)
