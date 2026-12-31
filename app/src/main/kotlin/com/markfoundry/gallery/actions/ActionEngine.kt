package com.markfoundry.gallery.actions

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.MediaItem
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The bulk changes [ActionEngine] runs. */
enum class BulkKind { TRASH, RESTORE, FAVORITE, UNFAVORITE, DELETE, SHARE }

/** A long action on screen: [done] of [total], and how to stop it. */
class ActionProgress(val kind: BulkKind, val done: Int, val total: Int, val cancel: () -> Unit) {
    val text: String get() = ActionText.progress(kind, done, total)
}

/** Direct library writes, one item each (MediaStore with media management on the phone, a fake in tests). */
interface LibraryPort {
    /** Media management access: writes go straight through; without it every change needs the system dialog. */
    val canManage: Boolean

    /** False when the system refused (another app's file): that item goes to the system dialog instead. */
    fun setTrashed(item: MediaItem, trashed: Boolean): Boolean
    fun setFavorite(item: MediaItem, favorite: Boolean): Boolean
    fun delete(item: MediaItem): Boolean

    /**
     * [delete], only while [item] is still in the Trash, in the same write (a photo another app restored a moment ago is a live
     * photo now): false when it is not there any more, or the system refused. No default: a port that cannot make the delete
     * conditional must say so here, never fall back to [delete].
     */
    fun deleteIfTrashed(item: MediaItem): Boolean

    /**
     * Of [items], the ids that are in the Trash right now (read from the library, not from a screen's list). Throws when
     * the Trash cannot be read: the caller then deletes nothing.
     */
    fun stillTrashed(items: List<MediaItem>): Set<Long>

    /** Of [items], the ids that are favourites right now, read from the library. Throws when it cannot be read. */
    fun nowFavorite(items: List<MediaItem>): Set<Long>
}

/** What the engine asks of the screen. Always called on the main thread. */
interface ActionUi {
    /** The system's own confirmation for [items]; its answer must end in [changed]. */
    fun request(kind: BulkKind, items: List<MediaItem>)

    /**
     * Like [request], for one of several requests sent in turn ([ActionEngine.maxUris]): returns once Android answered it (true), or
     * when it could not be shown or no answer came in the time (false). Whether it was allowed is read from the library, not from here.
     */
    suspend fun ask(kind: BulkKind, items: List<MediaItem>): Boolean
    fun changed()

    /** Null hides it. Shown for more than [ActionEngine.CHUNK] items at once, or after [ActionEngine.SHOW_AFTER_MS]. */
    fun progress(progress: ActionProgress?)

    /** The user stopped a bulk change after [done] of [total] items: say so and offer to undo those. */
    fun stopped(kind: BulkKind, done: List<MediaItem>, total: Int)

    /** The share sheet, once every item is ready. */
    fun share(prepared: List<Prepared>)

    /** A permanent delete that checks the Trash could not read it, so it deleted none ([ActionEngine.run] `onlyStillTrashed`). */
    fun trashUnreadable()

    /** A permanent delete that checks the Trash could not read it part way: it stopped after [done] of [total]. */
    fun trashUnreadable(done: List<MediaItem>, total: Int) = stopped(BulkKind.DELETE, done, total)
}

/**
 * Share, Trash, Restore, favourites and permanent delete for any number of items without freezing the screen
 * (review P1 #6): the work runs on [io] in chunks of [CHUNK], one bulk action at a time for the whole app, with a
 * progress line and Cancel (design 5.6). Rules every path keeps:
 * - [ActionUi.changed] runs exactly once per call: after the direct writes, after the system dialog answers, or after
 *   a Cancel. `MediaStoreTrasher` (the Vault) waits for it. A change asked in turns (below) is the exception: each answer calls
 *   it on the phone and the engine once more at the end (only a refresh; the Vault never sends more than [MAX_URIS] at once,
 *   so its Trash never goes in turns).
 * - Without media management, or for items the system refused, there is ONE system dialog for all of them; more than [maxUris]
 *   of them (Android 16 takes no more in one request, and refuses a bigger one outright), or a permanent delete that left some
 *   out (restored meanwhile), asks in turns of that many instead, one after the other, and stops at the first turn that did not
 *   all happen, saying how far it got ([ActionUi.stopped]).
 * - Cancel stops between items; what was done stays done and is reported ([ActionUi.stopped]); a cancelled share
 *   deletes the copies it made and opens nothing.
 */
class ActionEngine(
    private val port: LibraryPort,
    private val ui: ActionUi,
    private val scope: CoroutineScope,
    private val io: CoroutineContext,
    private val main: CoroutineContext,
    private val preparer: () -> SharePreparer?,
    private val now: () -> Long = System::currentTimeMillis,
    private val maxUris: Int = MAX_URIS,
    private val landPollMs: Long = LAND_POLL_MS,
) {
    /**
     * [onlyStillTrashed] (a permanent delete of what the Trash screen showed): once this action's turn comes, only the items
     * that are still in the Trash are deleted. A Restore all that ran first, or another app, may have taken some out since the
     * screen's list was read, and those are live photos now. If the Trash cannot be read, nothing is deleted
     * ([ActionUi.trashUnreadable]). [onFiltered] gets the items that are really going, before any is deleted, for whatever
     * must follow the real list and not the screen's (a "Deleted N" count, the recently-deleted ids). The Trash is read again before
     * each chunk of a direct delete, before the system dialog gets what the direct writes could not do, and before each turn, and a
     * direct delete deletes only an item still in the Trash ([LibraryPort.deleteIfTrashed]): a photo restored before then is left
     * out. Android's own delete dialog is not conditional: one restored while that dialog is up (up to 10 minutes a turn) is
     * deleted when the user allows it. Some left out and some for the dialog: it asks in turns, so the end can say how many were
     * deleted. [onStopped] runs (on
     * the main thread) when the end is the engine's own (left out, declined, a Trash that could not be read, Cancel), so a screen
     * does not also say its own count. [marking] runs on [io] first, before any write or dialog of this action (a Trash request's
     * time, [com.markfoundry.gallery.freeup.InAppTrash]).
     */
    fun run(
        kind: BulkKind,
        items: List<MediaItem>,
        stripLocation: Boolean = false,
        onlyStillTrashed: Boolean = false,
        marking: (() -> Unit)? = null,
        onStopped: () -> Unit = {},
        onFiltered: (List<MediaItem>) -> Unit = {},
    ): Job? {
        if (items.isEmpty()) return null
        return scope.launch {
            LOCK.withLock {
                marking?.let { withContext(io) { it() } }
                if (kind == BulkKind.SHARE) share(items, stripLocation) else write(kind, items, onlyStillTrashed && kind == BulkKind.DELETE, onFiltered, onStopped)
            }
        }
    }

    private suspend fun write(kind: BulkKind, wanted: List<MediaItem>, onlyStillTrashed: Boolean, onFiltered: (List<MediaItem>) -> Unit, onStopped: () -> Unit) {
        var items = wanted
        var unreadable = false
        var lostTrash = false
        var leftOut = 0
        // Before each chunk of a direct delete, what is still in the Trash: a photo restored meanwhile is a live photo, never deleted.
        val stillIn: ((List<MediaItem>) -> List<MediaItem>)? = if (!onlyStillTrashed) null else { chunk ->
            val trashed = try {
                port.stillTrashed(chunk)
            } catch (e: Exception) {
                lostTrash = true
                throw e
            }
            chunk.filter { it.id in trashed }.also { leftOut += chunk.size - it.size }
        }
        val done = ArrayList<MediaItem>(items.size)
        val refused = ArrayList<MediaItem>()
        val stopped = try {
            if (onlyStillTrashed) {
                val trashed = try {
                    withContext(io) { port.stillTrashed(wanted) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (trashed == null) {
                    unreadable = true
                } else {
                    items = wanted.filter { it.id in trashed }
                    onFiltered(items)
                }
            }
            if (unreadable) {
                // No write is needed: the Trash could not be read.
            } else if (port.canManage) {
                chunked(kind, items, stillIn) { item -> if (direct(kind, item, onlyStillTrashed)) done += item else refused += item }
                // What the direct writes could not do (another app's photos) goes to the system dialog; while the later chunks ran,
                // another app may have restored one of them, which is a live photo now: the Trash is read again first.
                if (stillIn != null && refused.isNotEmpty()) {
                    val still = withContext(io) { stillIn(refused.toList()) }
                    refused.clear()
                    refused += still
                }
            } else {
                refused += items
            }
            // In turns when too many for one request, and also when some were left out: each turn is counted, so the end says how
            // many were deleted.
            if (refused.isNotEmpty() && (refused.size > maxUris || leftOut > 0)) {
                inTurns(kind, refused, items, done, onlyStillTrashed, onStopped, startsWhole = leftOut == 0)
                return
            }
            false
        } catch (e: CancellationException) {
            true
        } catch (e: Exception) {
            // Never leave a caller (the Vault waits for changed()) hanging: report what was done, like a stop.
            true
        }
        finish {
            ui.progress(null)
            when {
                unreadable -> {
                    ui.changed()
                    onStopped()
                    ui.trashUnreadable()
                }
                lostTrash -> {
                    ui.changed()
                    onStopped()
                    ui.trashUnreadable(done, items.size)
                }
                stopped -> {
                    ui.changed()
                    onStopped()
                    ui.stopped(kind, done, items.size)
                }
                refused.isEmpty() -> {
                    ui.changed()
                    // Some were left out (restored meanwhile): the end says how many of them were deleted.
                    if (leftOut > 0) {
                        onStopped()
                        ui.stopped(kind, done, items.size)
                    }
                }
                else -> ui.request(kind, refused)
            }
        }
    }

    /**
     * [refused] asked for in turns of [maxUris], each after the one before was answered. A turn counts the items that really
     * changed (read from the library a moment after the answer); the first that is not whole (declined, not shown, no answer) ends it,
     * and the user is told how many of [items] were done. The engine calls [ActionUi.changed] once at the end; on the phone each
     * answered (or unshown) turn has also called it through the dialog's answer, which only refreshes the screen again.
     */
    private suspend fun inTurns(
        kind: BulkKind,
        refused: List<MediaItem>,
        items: List<MediaItem>,
        done: MutableList<MediaItem>,
        onlyStillTrashed: Boolean,
        onStopped: () -> Unit,
        startsWhole: Boolean,
    ) {
        // Not whole from the start when the direct phase left some out (restored meanwhile): the end says how many were deleted.
        var whole = startsWhole
        var lostTrash = false
        try {
            withContext(main) { ui.progress(null) }
            for (planned in refused.chunked(maxUris)) {
                // A permanent delete looks at the Trash again before each turn: a photo another app restored while an earlier turn's
                // dialog was up is a live photo now, and never deleted (it is left out, and the end says how many were deleted).
                val turn = if (!onlyStillTrashed) {
                    planned
                } else {
                    val trashed = try {
                        withContext(io) { port.stillTrashed(planned) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lostTrash = true
                        throw e
                    }
                    planned.filter { it.id in trashed }
                }
                if (turn.size < planned.size) whole = false
                if (turn.isEmpty()) continue
                val landed = if (ui.ask(kind, turn)) landed(kind, turn) else emptyList()
                done += landed
                if (landed.size < turn.size) {
                    whole = false
                    break
                }
            }
        } catch (e: CancellationException) {
            whole = false
        } catch (e: Exception) {
            whole = false
        }
        finish {
            ui.changed()
            if (!whole) onStopped()
            when {
                lostTrash -> ui.trashUnreadable(done, items.size)
                !whole -> ui.stopped(kind, done, items.size)
            }
        }
    }

    /**
     * Of [turn], the items the library now shows as changed (in the Trash, out of it, a favourite or not), read until all are or
     * [LAND_TRIES] reads; none when it cannot be read.
     */
    private suspend fun landed(kind: BulkKind, turn: List<MediaItem>): List<MediaItem> {
        val favourites = kind == BulkKind.FAVORITE || kind == BulkKind.UNFAVORITE
        // The change puts the item in the set that is read (the Trash, the favourites), or takes it out.
        val into = kind == BulkKind.TRASH || kind == BulkKind.FAVORITE
        var out = emptyList<MediaItem>()
        repeat(LAND_TRIES) { attempt ->
            val inSet = try {
                withContext(io) { if (favourites) port.nowFavorite(turn) else port.stillTrashed(turn) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return emptyList()
            }
            out = turn.filter { (it.id in inSet) == into }
            if (out.size == turn.size) return out
            if (attempt < LAND_TRIES - 1) delay(landPollMs)
        }
        return out
    }

    /**
     * The end of an action, run even after Cancel. `NonCancellable` without a dispatcher change first: switching
     * dispatchers straight from a cancelled coroutine would throw on the way back and skip the rest.
     */
    private suspend fun finish(block: () -> Unit) = withContext(NonCancellable) { withContext(main) { block() } }

    private fun direct(kind: BulkKind, item: MediaItem, onlyTrashed: Boolean): Boolean = try {
        when (kind) {
            BulkKind.TRASH -> port.setTrashed(item, true)
            BulkKind.RESTORE -> port.setTrashed(item, false)
            BulkKind.FAVORITE -> port.setFavorite(item, true)
            BulkKind.UNFAVORITE -> port.setFavorite(item, false)
            BulkKind.DELETE -> if (onlyTrashed) port.deleteIfTrashed(item) else port.delete(item)
            BulkKind.SHARE -> true
        }
    } catch (_: Exception) {
        // SecurityException (another app's file) or a row that just went: the system dialog gets it.
        false
    }

    private suspend fun share(items: List<MediaItem>, strip: Boolean) {
        val prep = preparer()
        val prepared = ArrayList<Prepared>(items.size)
        try {
            if (prep == null || !strip) {
                items.mapTo(prepared) { Prepared(it, null, ShareLocation.UNTOUCHED) }
            } else {
                withContext(io) { prep.cleanOld(now()) }
                chunked(BulkKind.SHARE, items) { prepared += prep.prepare(it, strip) }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                withContext(io) { prepared.forEach { it.copy?.delete() } }
                withContext(main) { ui.progress(null) }
            }
            return
        }
        finish {
            ui.progress(null)
            ui.share(prepared)
        }
    }

    /** Runs [each] on [io] for every item, checking for Cancel between items and showing progress per chunk. */
    /** [keep]: of each chunk, the items to do now (read on [io] just before; it throws to end the action). */
    private suspend fun chunked(kind: BulkKind, items: List<MediaItem>, keep: ((List<MediaItem>) -> List<MediaItem>)? = null, each: (MediaItem) -> Unit) {
        val job = currentJob()
        val cancel = { job.cancel() }
        val done = AtomicInteger(0)
        val shown = AtomicBoolean(items.size > CHUNK)
        suspend fun show() = withContext(main) { ui.progress(ActionProgress(kind, done.get(), items.size, cancel)) }
        if (shown.get()) show()
        // Fewer items but slow (a large video copy): the progress appears after a moment.
        val late = if (shown.get()) null else scope.launch(main) {
            delay(SHOW_AFTER_MS)
            shown.set(true)
            ui.progress(ActionProgress(kind, done.get(), items.size, cancel))
        }
        try {
            withContext(io) {
                for (chunk in items.chunked(CHUNK)) {
                    ensureActive()
                    val now = keep?.invoke(chunk) ?: chunk
                    done.addAndGet(chunk.size - now.size)
                    for (item in now) {
                        ensureActive()
                        each(item)
                        done.incrementAndGet()
                    }
                    if (shown.get()) show()
                }
            }
        } finally {
            late?.cancel()
        }
    }

    private suspend fun currentJob(): Job = kotlin.coroutines.coroutineContext[Job]!!

    companion object {
        /** Design 5.6: actions on more than 50 items show progress with Cancel. */
        const val CHUNK = 50

        /** Design 5.46: work longer than 400 ms shows progress. */
        const val SHOW_AFTER_MS = 400L

        /** One bulk action at a time for the whole app (two screens' MediaActions included). */
        private val LOCK = Mutex()

        /** Android 16 (target 36) takes at most this many Uris in one Trash, Restore, Favourites or delete request (design 4.1). */
        const val MAX_URIS = 2000

        /** After an answer the library may take a moment to show it: read this many times, this far apart. */
        private const val LAND_TRIES = 15
        private const val LAND_POLL_MS = 200L
    }
}

/** Copy for bulk actions (design 5.6 and 5.46). */
object ActionText {
    private fun items(n: Int) = if (n == 1) "1 item" else "$n items"

    /**
     * After a system write dialog answered: what to say when the app asked ([asked], kept across a recreated screen)
     * and the user [allowed] it, but nothing was waiting to make the change any more ([delivered]: the screen was closed or recreated, the
     * process died, or the write had given up waiting). Null otherwise: Trash, Restore and Favorites dialogs make the change themselves.
     */
    internal fun lostAnswer(delivered: DialogAnswer.Delivered, asked: Boolean, allowed: Boolean): String? {
        if (!asked || !allowed) return null
        return when (delivered) {
            DialogAnswer.Delivered.TO_WAITER, DialogAnswer.Delivered.NOT_A_WRITE -> null
            DialogAnswer.Delivered.TOO_LATE -> "Nothing changed: Android was asked too long ago and ${AppInfo.NAME} had stopped waiting. Try again."
            DialogAnswer.Delivered.NOBODY -> "Nothing changed: ${AppInfo.NAME} was closed or restarted while Android was asking. Try again."
        }
    }

    fun progress(kind: BulkKind, done: Int, total: Int): String = when (kind) {
        BulkKind.TRASH -> "Moving $done of $total to Trash"
        BulkKind.RESTORE -> "Restoring $done of $total"
        BulkKind.FAVORITE -> "Adding $done of $total to Favourites"
        BulkKind.UNFAVORITE -> "Removing $done of $total from Favourites"
        BulkKind.DELETE -> "Deleting $done of $total"
        BulkKind.SHARE -> "Preparing $done of $total to share"
    }

    /** The system dialog could not be opened (design 5.46: "Could not {verb}. {next step}"). */
    fun couldNotAsk(kind: BulkKind): String = when (kind) {
        BulkKind.TRASH -> "Could not move to Trash. Try fewer items at once."
        BulkKind.RESTORE -> "Could not restore. Try fewer items at once."
        BulkKind.FAVORITE, BulkKind.UNFAVORITE -> "Could not change Favourites. Try fewer items at once."
        BulkKind.DELETE -> "Could not delete. Try fewer items at once."
        BulkKind.SHARE -> "Could not share. Try fewer items at once."
    }

    /** A permanent delete from the Trash screen whose Trash could not be read: it deleted none. */
    const val TRASH_UNREADABLE = "Could not read the Trash, so no items were deleted."

    /** The same, part way through: it stopped there. */
    fun trashUnreadableAfter(done: Int, total: Int): String = "Could not read the Trash, so it stopped: deleted $done of ${items(total)}."

    /** After Cancel: what was done, so the user knows where it stopped. Null for a share (nothing was sent). */
    fun stopped(kind: BulkKind, done: Int, total: Int): String? = when (kind) {
        BulkKind.TRASH -> "Moved $done of ${items(total)} to Trash"
        BulkKind.RESTORE -> "Restored $done of ${items(total)}"
        BulkKind.FAVORITE -> "Added $done of ${items(total)} to Favourites"
        BulkKind.UNFAVORITE -> "Removed $done of ${items(total)} from Favourites"
        BulkKind.DELETE -> "Deleted $done of ${items(total)}"
        BulkKind.SHARE -> null
    }
}
