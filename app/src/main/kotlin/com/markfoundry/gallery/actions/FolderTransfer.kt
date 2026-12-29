package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext

/**
 * How a move or copy of many items into one folder went. [stopped]: the user pressed Cancel part way. [couldNotAsk]:
 * items the system's dialog could not be shown for (too many for one request, or no screen to show it on).
 */
data class FolderOutcome(
    val done: List<MediaItem>,
    val total: Int,
    val skipped: Int = 0,
    val failed: Int = 0,
    val declined: Int = 0,
    val stopped: Boolean = false,
    val couldNotAsk: Int = 0,
)

/** Moves or copies many items into one folder ([MediaActions.transferAll] on the phone, a fake in tests). */
fun interface FolderFiles {
    suspend fun transferAll(items: List<MediaItem>, folder: String, move: Boolean, stop: () -> Boolean, progress: (Int) -> Unit): FolderOutcome
}

/** Writes to the library for [FolderTransfer]: MediaStore on the phone, a fake in tests. */
interface FolderPort {
    /** Media management access: moves go straight through; without it they need the system's dialog first. */
    val canManage: Boolean

    /** Moves [item] into [folder]; false when the system refused (a folder that does not suit the type). Throws SecurityException when it needs the system's dialog. */
    fun move(item: MediaItem, folder: String): Boolean

    /** Copies [item] into [folder] as a new item the app owns. False when it could not. */
    fun copy(item: MediaItem, folder: String): Boolean

    /** One system dialog for all of [items]; true when the user allowed the change. */
    suspend fun allowWrites(items: List<MediaItem>): Boolean

    /** As [allowWrites], with null when the dialog could not be asked at all (it never opened). */
    suspend fun askWrites(items: List<MediaItem>): Boolean? = allowWrites(items)
}

/**
 * "Move to folder..." and "Copy to folder..." for a selection (design 5.6), off the main thread on [io], one item at
 * a time so Cancel ([stop], checked between items) stops it where it is; what was done stays done.
 * - Items already in the folder are skipped.
 * - A move asks the system ONCE for every item the app may not change itself (all of them without media
 *   management), never once per item. Only when that request cannot be made (more items than one request holds) is
 *   it asked in groups of [ASK_GROUP], stopping at the first group the user declines; a request that cannot be shown
 *   at all is counted in [FolderOutcome.couldNotAsk], never taken for a no (review 1225b, P2 7).
 * - A copy needs no dialog: the copies are new items of the app's own.
 * [progress] gets the count handled so far.
 */
class FolderTransfer(private val port: FolderPort, private val io: CoroutineContext) {
    suspend fun move(items: List<MediaItem>, folder: String, stop: () -> Boolean = { false }, progress: (Int) -> Unit = {}): FolderOutcome {
        val todo = items.filterNot { isIn(it, folder) }
        val done = ArrayList<MediaItem>(todo.size)
        val refused = ArrayList<MediaItem>()
        var failed = 0
        var count = 0
        if (port.canManage) {
            count = withContext(io) {
                each(todo, 0, stop, progress) { item ->
                    try {
                        if (port.move(item, folder)) done += item else failed++
                    } catch (_: SecurityException) {
                        refused += item
                    } catch (_: Exception) {
                        failed++
                    }
                }
            }
        } else {
            refused += todo
        }
        var stopped = port.canManage && count < todo.size
        var declined = 0
        var notAsked = 0
        if (refused.isNotEmpty() && !stopped) {
            var from = count

            /** Moves [group] once allowed; true when Cancel stopped it part way. */
            suspend fun moveAllowed(group: List<MediaItem>): Boolean {
                val n = withContext(io) {
                    each(group, from, stop, progress) { item -> if (runCatching { port.move(item, folder) }.getOrDefault(false)) done += item else failed++ }
                }
                from += n
                return n < group.size
            }
            when (port.askWrites(refused)) {
                true -> stopped = moveAllowed(refused)
                false -> declined = refused.size
                null -> if (refused.size <= ASK_GROUP) {
                    notAsked = refused.size
                } else {
                    val groups = refused.chunked(ASK_GROUP)
                    for ((i, group) in groups.withIndex()) {
                        if (stop()) {
                            stopped = true
                            break
                        }
                        val answer = port.askWrites(group)
                        if (answer == true) {
                            if (moveAllowed(group)) {
                                stopped = true
                                break
                            }
                            continue
                        }
                        val rest = groups.drop(i).sumOf { it.size }
                        if (answer == false) declined = rest else notAsked = rest
                        break
                    }
                }
            }
        }
        return FolderOutcome(
            done, items.size, skipped = items.size - todo.size, failed = failed, declined = declined, stopped = stopped, couldNotAsk = notAsked,
        )
    }

    suspend fun copy(items: List<MediaItem>, folder: String, stop: () -> Boolean = { false }, progress: (Int) -> Unit = {}): FolderOutcome {
        val todo = items.filterNot { isIn(it, folder) }
        val done = ArrayList<MediaItem>(todo.size)
        var failed = 0
        val n = withContext(io) {
            each(todo, 0, stop, progress) { item -> if (runCatching { port.copy(item, folder) }.getOrDefault(false)) done += item else failed++ }
        }
        return FolderOutcome(done, items.size, skipped = items.size - todo.size, failed = failed, stopped = n < todo.size)
    }

    /** [op] on each of [items] in turn until [stop] says so, [progress] counting on from [from]; how many it did. */
    private inline fun each(items: List<MediaItem>, from: Int, stop: () -> Boolean, progress: (Int) -> Unit, op: (MediaItem) -> Unit): Int {
        var n = 0
        for (item in items) {
            if (stop()) break
            op(item)
            progress(from + ++n)
        }
        return n
    }

    companion object {
        /** Items per system request when one request for all of them cannot be made. */
        const val ASK_GROUP = 500

        /** [item] already sits in [folder] (relative paths, any case, with or without the last slash). */
        fun isIn(item: MediaItem, folder: String): Boolean =
            item.relativePath.trimEnd('/').equals(folder.trimEnd('/'), ignoreCase = true)
    }
}
