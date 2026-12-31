package com.markfoundry.gallery.freeup

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * One Free up job at a time for the whole process (design 3.5): a check, a move or a recovery. It does not share the backup's
 * lock: a backup worker that found it taken would end quietly, and a "Back up now" pressed during a check would be lost.
 */
class FreeUpRunning {
    private var inside = false

    /** False when another job is inside: the caller ends at once. */
    @Synchronized
    fun tryEnter(): Boolean {
        if (inside) return false
        inside = true
        return true
    }

    @Synchronized
    fun exit() {
        inside = false
    }

    @get:Synchronized
    val busy: Boolean get() = inside

    companion object {
        /** The process's one. */
        val global = FreeUpRunning()
    }
}

/**
 * What a recovery did, counted. [busy]: another job was running, so nothing was looked at. [changedThenTrashed]: photos filed just now
 * as maybe moved to Trash by Free up space after they changed ([FreeUpWhy.CHANGED_THEN_TRASHED]), which the shell says at start.
 */
data class RecoveryOutcome(
    val busy: Boolean = false,
    val backToCandidate: Int = 0,
    val dropped: Int = 0,
    val inTrash: Int = 0,
    val backToVerified: Int = 0,
    val stillMoving: Int = 0,
    val freed: Int = 0,
    val takenBack: Int = 0,
    val left: Int = 0,
    val changedWhileMoved: Int = 0,
    val unread: Int = 0,
    val notVisible: Int = 0,
    val changedSinceCheck: Int = 0,
    val changedThenTrashed: Int = 0,
    /** The earliest day Android deletes one of [changedThenTrashed] (their trash's DATE_EXPIRES); 0 when none or not known. */
    val changedThenTrashedEndsSec: Long = 0,
)

/**
 * The shell's start (design 3.3): [settle] what a kill left, then, once a process, how many photos that changed while they were moved
 * are still in their trash ([changedInTrash]), handed to the shell, which says why and then puts them back ([launchPutBack]); and, at
 * every start, those the settle filed as maybe moved after they changed, which the shell only says ([run]'s `filed`). A start
 * while another job holds the engine ([RecoveryOutcome.busy]) looks at nothing and does not use the offer up; nor does a start with
 * nothing to offer, one whose line could not be shown, or one whose put back did not run. It never sends a request itself.
 */
class StartUp(private val settle: () -> RecoveryOutcome, private val changedInTrash: () -> Int) {
    private val offered = AtomicBoolean(false)

    /** [run] with no word of the photos filed as maybe moved after they changed. */
    fun run(offer: (Int) -> Boolean): Int = run(filed = { _, _ -> }, offer = offer)

    /**
     * Settles, then calls [offer] with the count when there is one to offer (true: it was shown). The count offered, or 0. [filed] is
     * called first with the photos this settle filed as maybe moved to Trash after they changed ([RecoveryOutcome.changedThenTrashed])
     * and the earliest day Android deletes one ([RecoveryOutcome.changedThenTrashedEndsSec]), when there are any, also when there is
     * nothing to offer or it was offered already: the shell says them, in [offer]'s line when there is one. Only this settle's: a later
     * start does not say them again.
     */
    fun run(filed: (count: Int, endsSec: Long) -> Unit, offer: (Int) -> Boolean): Int {
        val settled = settle()
        if (settled.busy) return 0
        if (settled.changedThenTrashed > 0) filed(settled.changedThenTrashed, settled.changedThenTrashedEndsSec)
        if (offered.get()) return 0
        val n = changedInTrash()
        if (n <= 0 || !offered.compareAndSet(false, true)) return 0
        if (offer(n)) return n
        offered.set(false)
        return 0
    }

    /**
     * The put back after [run] showed its line, [delayMs] later so the line can be read before Android's dialog covers it. The offer
     * is given back, so the next start offers again, unless [putBack] ran (true): not when another job held the engine, the request
     * could not be shown, or the wait was cancelled (the screen closed first).
     */
    suspend fun putBackAfter(delayMs: Long, putBack: suspend () -> Boolean) = putBackOnce(delayMs) { putBack() }

    /**
     * [putBackAfter], where [putBack] calls its argument once its Restore request is out: from then on it counts as run, also when the
     * wait for the answer is cancelled (a screen closed just after a Deny must not raise a second dialog at the next start).
     */
    suspend fun putBackOnce(delayMs: Long, putBack: suspend (sent: () -> Unit) -> Boolean) {
        val sent = AtomicBoolean(false)
        var ran = false
        try {
            delay(delayMs)
            // A delay of 0 returns at once even when cancelled: a body started ATOMIC on a closed screen ends here, not in a request.
            currentCoroutineContext().ensureActive()
            ran = putBack { sent.set(true) }
        } finally {
            if (!ran && !sent.get()) offered.set(false)
        }
    }

    /**
     * [putBackOnce] in [scope], started even when [scope] is already cancelled (the screen that showed the line closed meanwhile): it
     * then ends at once and gives the offer back, instead of never running and keeping it for good.
     */
    fun launchPutBack(scope: CoroutineScope, delayMs: Long, putBack: suspend (sent: () -> Unit) -> Boolean): Job =
        scope.launch(start = CoroutineStart.ATOMIC) { putBackOnce(delayMs, putBack) }
}

/**
 * When this process sent each item's last Trash request, on the elapsed clock (a dialog can be answered after its wait ended): an
 * item not in Trash stays [FreeUpState.MOVING] until two minutes after the later of that and the process's start.
 */
class SentTimes {
    private val at = HashMap<String, Long>()

    @Synchronized
    fun mark(keys: Collection<String>, elapsedMs: Long) {
        keys.forEach { at[it] = elapsedMs }
    }

    @Synchronized
    fun of(key: String): Long? = at[key]
}

/**
 * Settles what a kill, a power cut or a late answer left in the store (design 3.3), from MediaStore and the bytes. It never sends a
 * request: an item whose bytes in Trash are not the checked ones is marked [FreeUpState.LEFT] with [FreeUpWhy.CHANGED_WHILE_MOVED],
 * and the screen's mover puts it back ([FreeUpMover.putBackChanged]). A row that cannot be read is left exactly as it is.
 *
 * [appStartMs]: when this process first ran a recovery, on the [elapsed] clock (never the wall clock: a clock set back must not end
 * the wait at once). A [FreeUpState.MOVING] item that is not in Trash stays so for [waitMs] after the later of that and the time
 * this process sent it ([sent]): the system dialog may still be up and answered. It then goes back to [FreeUpState.VERIFIED] with
 * its [FreeUpRecord.sentAt] and batch kept, so a late Allow is still checked in Trash, here or at the gate, and never taken as
 * something else's. A row that is not there is only "gone" when the port can tell ([LocalPort.absenceIsGone]); else nothing changes.
 * [otherTrashAt]: when this app last sent a Trash request of another feature ([InAppTrash.lastAt]); by default one just did, so
 * nothing of an earlier request found in Trash is taken as ours, in the late Allow's window or after it ([FreeUpRules.noOtherTrashSince]).
 */
class FreeUpRecovery(
    private val store: FreeUpStore,
    private val local: LocalPort,
    private val running: FreeUpRunning,
    private val appStartMs: Long,
    private val now: () -> Long = System::currentTimeMillis,
    private val waitMs: Long = com.markfoundry.gallery.convert.TrashWait.TIMEOUT_MS,
    private val elapsed: () -> Long = now,
    private val sent: SentTimes = SentTimes(),
    private val otherTrashAt: () -> Long = { Long.MAX_VALUE },
) {
    /** Settles every record; [destination] is the current one (null: none), and checks of any other are dropped. */
    fun recover(destination: FreeUpDestination?): RecoveryOutcome {
        if (!running.tryEnter()) return RecoveryOutcome(busy = true)
        try {
            return settle(destination)
        } finally {
            running.exit()
        }
    }

    private fun settle(destination: FreeUpDestination?): RecoveryOutcome {
        var out = RecoveryOutcome()
        val t = now()
        val removals = ArrayList<String>()
        val changes = ArrayList<FreeUpRecord>()
        val all = store.all()
        otherAt = otherTrashAt()
        // The rows recovery looks at, in a few queries; a MediaStore that does not answer leaves every record as it is.
        rows = try {
            local.rows(all.filter { it.state in looked || (it.state == FreeUpState.VERIFIED && it.askedOnce) || it.changedAfterAsking || it.isChangedLeft || it.isChangedThenTrashed }.map { it.ref })
        } catch (e: IOException) {
            null
        }
        for (r in all) {
            val here = destination != null && r.target == destination.target && r.stamp == destination.stamp
            when (r.state) {
                // A check the process died in: the item is a candidate again, checked from the start of its file.
                FreeUpState.CHECKING -> {
                    removals += r.storeKey
                    out = out.copy(backToCandidate = out.backToCandidate + 1)
                }
                // Asked for once and not seen landing: a late Allow is checked in Trash; one MediaStore cannot say about stays as it is.
                FreeUpState.VERIFIED -> if (r.askedOnce && !rowOf(r).isSuccess) {
                    out = out.copy(unread = out.unread + 1)
                } else if (r.askedOnce && rowOf(r).getOrNull()?.trashed == true) {
                    out = trashedAfterAsking(r, rowOf(r).getOrThrow()!!, t, changes, out)
                } else if (!here || destination == null || !FreeUpRules.isValid(r, destination, t, inFull = false)) {
                    // A check of another destination, or one whose time ran out, proves nothing now. How far its copy was read is for
                    // the offer and the move to judge against the choices (inFull), so a spot check is not dropped here.
                    removals += r.storeKey
                    out = out.copy(dropped = out.dropped + 1)
                }
                // One whose photo changed after its request went out: a late Allow is checked in Trash (it is put back), as above.
                FreeUpState.NO_MATCH -> if (r.changedAfterAsking && rowOf(r).getOrNull()?.trashed == true) {
                    out = trashedAfterAsking(r, rowOf(r).getOrThrow()!!, t, changes, out)
                } else if (!here) {
                    removals += r.storeKey
                    out = out.copy(dropped = out.dropped + 1)
                }
                FreeUpState.MOVING -> out = moving(r, t, changes, out)
                FreeUpState.IN_TRASH -> out = inTrash(r, t, changes, out)
                FreeUpState.EMPTYING -> out = emptying(r, t, changes, out)
                FreeUpState.LEFT -> if (r.isChangedLeft || r.isChangedThenTrashed) out = changedLeft(r, changes, out)
                FreeUpState.PUT_BACK, FreeUpState.FREED, FreeUpState.RESTORED -> Unit
            }
        }
        store.put(changes)
        store.remove(removals)
        return out
    }

    private val looked = setOf(FreeUpState.MOVING, FreeUpState.IN_TRASH, FreeUpState.EMPTYING)
    private var rows: Map<Long, LocalRow?>? = null
    private var otherAt = Long.MAX_VALUE

    /** A failure: MediaStore did not answer, so the record is left as it is. */
    private fun rowOf(r: FreeUpRecord): Result<LocalRow?> {
        val all = rows ?: return Result.failure(IOException("MediaStore did not answer"))
        return if (r.mediaId in all) Result.success(all[r.mediaId]) else Result.failure(IOException("not asked"))
    }

    /** A row that is not there: gone only when the port can tell (full photo access, the item's volume mounted); else unknown. */
    private fun RecoveryOutcome.notThere(): RecoveryOutcome = copy(notVisible = notVisible + 1)

    private fun moving(r: FreeUpRecord, t: Long, changes: MutableList<FreeUpRecord>, out: RecoveryOutcome): RecoveryOutcome {
        val row = rowOf(r).getOrElse { return out.copy(unread = out.unread + 1) }
        return when {
            row == null && !local.absenceIsGone(r.volume) -> out.notThere()
            // Our request only moves to Trash: a row that is gone was deleted by something else.
            row == null -> {
                changes += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.GONE)
                out.copy(left = out.left + 1)
            }
            row.trashed -> trashedAfterAsking(r, row, t, changes, out)
            // Not in Trash: the dialog may still be up. Once the wait is over, nothing landed: checked again before any move, and its
            // request remembered (a late Allow is checked in Trash, never taken as something else's).
            elapsed() - maxOf(appStartMs, sent.of(r.storeKey) ?: appStartMs) < waitMs -> out.copy(stillMoving = out.stillMoving + 1)
            // The row is not the one checked (edited while the dialog was up, or put back after it changed and that write failed):
            // its check proves nothing now, so its hash goes (as at the gate). Kept with its request remembered: a late Allow in the
            // window is checked in Trash (and put back), and nothing after it can ever be claimed by bytes.
            row.sizeBytes != r.sizeBytes || row.modifiedSec * 1000 != r.modifiedMs || row.generation != r.generation -> {
                changes += r.copy(state = FreeUpState.NO_MATCH, why = FreeUpWhy.PHOTO_CHANGED, sha256 = "", verifiedAt = 0, copyTag = "")
                out.copy(changedSinceCheck = out.changedSinceCheck + 1)
            }
            else -> {
                changes += r.copy(state = FreeUpState.VERIFIED)
                out.copy(backToVerified = out.backToVerified + 1)
            }
        }
    }

    /**
     * An item our request was sent for that is in Trash now. Never ours once another Trash request of this app went out since ours
     * ([FreeUpRules.noOtherTrashSince]: the Vault after a Deny trashes the same bytes). Else, trashed within [FreeUpLimits.LATE_ALLOW_MS]
     * of the request ([FreeUpRules.answers]), it is that request's Allow and its bytes there decide ([lateAnswer]). Later, it may be a
     * dialog answered long after its wait only within a day of the request and with no other Trash request of this app since
     * ([FreeUpRules.mayBeLateAllow], decided before anything is read); then it is ours when its bytes there, read now, are the checked
     * ones: [FreeUpState.IN_TRASH] with no look after yet, so a bucket's copy is looked at again and it is in Freed up and Put them back.
     * One not taken as ours but trashed within that day ([FreeUpRules.mayBeOurTrash]) is still read: other bytes are
     * [FreeUpWhy.CHANGED_THEN_TRASHED] (Free up space, or another app, may have moved it after it changed: said with the day Android
     * deletes it, and in a delete's note, never put back, which could undo the Vault). Nothing known now (photo location access off) leaves it as it is. Anything else was trashed by
     * something else (design 3.5: LEFT).
     */
    private fun trashedAfterAsking(r: FreeUpRecord, row: LocalRow, t: Long, changes: MutableList<FreeUpRecord>, out: RecoveryOutcome): RecoveryOutcome {
        if (FreeUpRules.answers(r, row) && FreeUpRules.noOtherTrashSince(r, otherAt)) return lateAnswer(r, row, t, changes, out)
        if (FreeUpRules.mayBeOurTrash(r, row)) {
            val claim = FreeUpRules.mayBeLateAllow(r, row, otherAt)
            when (AfterMove.inTrash(local, r, row)) {
                AfterMove.InTrash.CHECKED_BYTES -> if (claim) {
                    changes += r.copy(state = FreeUpState.IN_TRASH, why = null, trashedAt = t, expiresSec = row.expiresSec, lookedAfter = false)
                    return out.copy(inTrash = out.inTrash + 1)
                }
                AfterMove.InTrash.CHANGED -> {
                    changes += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.CHANGED_THEN_TRASHED, trashedAt = t, expiresSec = row.expiresSec)
                    val ends = listOf(out.changedThenTrashedEndsSec, row.expiresSec).filter { it > 0 }.minOrNull() ?: 0L
                    return out.copy(changedThenTrashed = out.changedThenTrashed + 1, changedThenTrashedEndsSec = ends)
                }
                AfterMove.InTrash.UNKNOWN -> return out.copy(unread = out.unread + 1)
                AfterMove.InTrash.SAME_ROW -> Unit
            }
        }
        changes += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.ALREADY_IN_TRASH)
        return out.copy(left = out.left + 1)
    }

    /**
     * A photo that changed while it was moved, or may have been moved after it changed ([FreeUpRecord.isChangedThenTrashed]): back in
     * the library (put back by hand) is [FreeUpState.PUT_BACK]; in a trash that is not the one it was found in (taken out and trashed
     * again, by the Vault or the user) is never ours again: no put-back, no note. Gone (deleted from Trash) is [FreeUpWhy.GONE], so it is
     * not looked up again; out of view stays as it is.
     */
    private fun changedLeft(r: FreeUpRecord, changes: MutableList<FreeUpRecord>, out: RecoveryOutcome): RecoveryOutcome {
        val row = rowOf(r).getOrElse { return out.copy(unread = out.unread + 1) }
        return when {
            row == null && !local.absenceIsGone(r.volume) -> out.notThere()
            row == null -> {
                changes += r.copy(why = FreeUpWhy.GONE)
                out
            }
            !row.trashed -> {
                changes += r.copy(state = FreeUpState.PUT_BACK)
                out.copy(takenBack = out.takenBack + 1)
            }
            !FreeUpRules.sameTrash(r, row) -> {
                changes += r.copy(why = FreeUpWhy.ALREADY_IN_TRASH)
                out.copy(left = out.left + 1)
            }
            else -> out
        }
    }

    /** An item our request sent that is in Trash within the late Allow's window: its bytes there decide whether it is ours (design 3.4). */
    private fun lateAnswer(r: FreeUpRecord, row: LocalRow, t: Long, changes: MutableList<FreeUpRecord>, out: RecoveryOutcome): RecoveryOutcome =
        when (AfterMove.check(local, r, row, before = null)) {
            AfterMove.Verdict.SAME -> {
                changes += r.copy(state = FreeUpState.IN_TRASH, why = null, trashedAt = t, expiresSec = row.expiresSec)
                out.copy(inTrash = out.inTrash + 1)
            }
            AfterMove.Verdict.CHANGED -> {
                changes += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.CHANGED_WHILE_MOVED, trashedAt = t, expiresSec = row.expiresSec)
                out.copy(changedWhileMoved = out.changedWhileMoved + 1)
            }
            AfterMove.Verdict.UNKNOWN -> out.copy(unread = out.unread + 1)
        }

    private fun inTrash(r: FreeUpRecord, t: Long, changes: MutableList<FreeUpRecord>, out: RecoveryOutcome): RecoveryOutcome {
        val row = rowOf(r).getOrElse { return out.copy(unread = out.unread + 1) }
        return when {
            row == null && !local.absenceIsGone(r.volume) -> out.notThere()
            row == null -> {
                changes += r.copy(state = FreeUpState.FREED, freedAt = t)
                out.copy(freed = out.freed + 1)
            }
            !row.trashed -> {
                changes += r.copy(state = FreeUpState.PUT_BACK, why = FreeUpWhy.TAKEN_BACK)
                out.copy(takenBack = out.takenBack + 1)
            }
            // Taken out, edited or not, and trashed again (in this app or another): not the photo that was checked, never freed.
            !FreeUpRules.stillAsMoved(r, row) -> {
                changes += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.PHOTO_CHANGED)
                out.copy(left = out.left + 1)
            }
            else -> out
        }
    }

    private fun emptying(r: FreeUpRecord, t: Long, changes: MutableList<FreeUpRecord>, out: RecoveryOutcome): RecoveryOutcome {
        val row = rowOf(r).getOrElse { return out.copy(unread = out.unread + 1) }
        return when {
            row == null && !local.absenceIsGone(r.volume) -> out.notThere()
            row == null -> {
                changes += r.copy(state = FreeUpState.FREED, freedAt = t)
                out.copy(freed = out.freed + 1)
            }
            row.trashed -> {
                changes += r.copy(state = FreeUpState.IN_TRASH)
                out.copy(inTrash = out.inTrash + 1)
            }
            else -> {
                changes += r.copy(state = FreeUpState.PUT_BACK, why = FreeUpWhy.TAKEN_BACK)
                out.copy(takenBack = out.takenBack + 1)
            }
        }
    }
}

/**
 * The check after the move (design 3.4): a trashed item's bytes, read once more, against the ones the check recorded. When they
 * cannot be read in Trash, the row values are compared instead (size and DATE_MODIFIED, against [before], the values just before
 * the request, or the record's own): a mismatch is a change.
 */
object AfterMove {
    enum class Verdict { SAME, CHANGED, UNKNOWN }

    /**
     * What [inTrash] found: [CHECKED_BYTES] read whole and the checked ones (only these can make a late Allow ours); [CHANGED] other bytes,
     * bytes that changed while read, or a record whose hash was dropped when its photo changed; [SAME_ROW] not readable in Trash but its
     * size and modified time are the checked ones (not ours, not changed either); [UNKNOWN] nothing known now (photo location access off,
     * the row gone meanwhile): the record is left as it is.
     */
    enum class InTrash { CHECKED_BYTES, CHANGED, SAME_ROW, UNKNOWN }

    /**
     * [r]'s photo in Trash as [row] shows it, read once, whole: for a trash of ours outside the window's claim ([FreeUpRules.mayBeOurTrash]),
     * which only the checked bytes can make ours ([FreeUpRules.mayBeLateAllow]) and which, changed, is said ([FreeUpWhy.CHANGED_THEN_TRASHED]).
     */
    fun inTrash(local: LocalPort, r: FreeUpRecord, row: LocalRow): InTrash {
        // Its check was dropped when its photo changed after the request: nothing in Trash can be the checked bytes, so it is not read.
        if (r.sha256.isEmpty()) return InTrash.CHANGED
        val read = try {
            BracketedRead.read(local, r.ref, trashed = true)
        } catch (e: LocationAccessLost) {
            return InTrash.UNKNOWN
        }
        return when (read) {
            is LocalRead.Read -> if (read.print.size == r.sizeBytes && read.print.sha256 == r.sha256) InTrash.CHECKED_BYTES else InTrash.CHANGED
            LocalRead.Changing -> InTrash.CHANGED
            LocalRead.Gone -> InTrash.UNKNOWN
            // As the check after the move: the row values when Trash will not let the bytes be read (trashing changes neither, measured).
            LocalRead.NotRead -> if (row.sizeBytes == r.sizeBytes && row.modifiedSec == r.modifiedMs / 1000) InTrash.SAME_ROW else InTrash.CHANGED
        }
    }

    /**
     * [r]'s photo in Trash read whole now: true when its bytes are the checked ones, never the row values alone; false when they are
     * not, change while read or cannot be read in Trash at all; null when nothing is known now (photo location access off, the row
     * gone meanwhile): the record is then left as it is. What a request of ours answered long after its window needs
     * ([FreeUpRules.mayBeLateAllow]) before the photo counts as ours. Kept for Move to cloud's callers; Free up space reads with
     * [inTrash], once, for the claim and the changed photo alike.
     */
    fun sameBytes(local: LocalPort, r: FreeUpRecord): Boolean? {
        val read = try {
            BracketedRead.read(local, r.ref, trashed = true)
        } catch (e: LocationAccessLost) {
            return null
        }
        return when (read) {
            is LocalRead.Read -> read.print.size == r.sizeBytes && r.sha256.isNotEmpty() && read.print.sha256 == r.sha256
            LocalRead.Gone -> null
            LocalRead.Changing, LocalRead.NotRead -> false
        }
    }

    fun check(local: LocalPort, r: FreeUpRecord, trashedRow: LocalRow, before: LocalRow?): Verdict {
        val read = try {
            BracketedRead.read(local, r.ref, trashed = true)
        } catch (e: LocationAccessLost) {
            // Without the original bytes nothing is known: it stays as it is until it can be read.
            return Verdict.UNKNOWN
        }
        return when (read) {
            is LocalRead.Read -> if (read.print.size == r.sizeBytes && read.print.sha256 == r.sha256) Verdict.SAME else Verdict.CHANGED
            LocalRead.Changing -> Verdict.CHANGED
            LocalRead.Gone -> Verdict.UNKNOWN
            LocalRead.NotRead -> {
                val sizeThen = before?.sizeBytes ?: r.sizeBytes
                val modifiedThen = before?.modifiedSec ?: (r.modifiedMs / 1000)
                if (trashedRow.sizeBytes == sizeThen && trashedRow.modifiedSec == modifiedThen) Verdict.SAME else Verdict.CHANGED
            }
        }
    }
}
