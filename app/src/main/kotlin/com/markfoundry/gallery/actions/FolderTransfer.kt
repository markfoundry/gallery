package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext

/** How a move or copy of many items into one folder went. [stopped]: the user pressed Cancel part way. */
data class FolderOutcome(
    val done: List<MediaItem>,
    val total: Int,
    val skipped: Int = 0,
    val failed: Int = 0,
    val declined: Int = 0,
    val stopped: Boolean = false,
)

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
}

/**
 * "Move to folder..." and "Copy to folder..." for a selection (design 5.6), off the main thread on [io], one item at
 * a time so Cancel ([stop], checked between items) stops it where it is; what was done stays done.
 * - Items already in the folder are skipped.
 * - A move asks the system ONCE for every item the app may not change itself (all of them without media
 *   management), never once per item.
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
        var stopped = false
        withContext(io) {
            if (!port.canManage) {
                refused += todo
                return@withContext
            }
            for (item in todo) {
                if (stop()) {
                    stopped = true
                    break
                }
                try {
                    if (port.move(item, folder)) done += item else failed++
                } catch (_: SecurityException) {
                    refused += item
                } catch (_: Exception) {
                    failed++
                }
                progress(++count)
            }
        }
        var declined = 0
        if (refused.isNotEmpty() && !stopped) {
            if (!port.allowWrites(refused)) {
                declined = refused.size
            } else {
                withContext(io) {
                    for (item in refused) {
                        if (stop()) {
                            stopped = true
                            break
                        }
                        val ok = try {
                            port.move(item, folder)
                        } catch (_: Exception) {
                            false
                        }
                        if (ok) done += item else failed++
                        progress(++count)
                    }
                }
            }
        }
        return FolderOutcome(done, items.size, skipped = items.size - todo.size, failed = failed, declined = declined, stopped = stopped)
    }

    suspend fun copy(items: List<MediaItem>, folder: String, stop: () -> Boolean = { false }, progress: (Int) -> Unit = {}): FolderOutcome {
        val todo = items.filterNot { isIn(it, folder) }
        val done = ArrayList<MediaItem>(todo.size)
        var failed = 0
        var stopped = false
        withContext(io) {
            for ((i, item) in todo.withIndex()) {
                if (stop()) {
                    stopped = true
                    break
                }
                val ok = try {
                    port.copy(item, folder)
                } catch (_: Exception) {
                    false
                }
                if (ok) done += item else failed++
                progress(i + 1)
            }
        }
        return FolderOutcome(done, items.size, skipped = items.size - todo.size, failed = failed, stopped = stopped)
    }

    companion object {
        /** [item] already sits in [folder] (relative paths, any case, with or without the last slash). */
        fun isIn(item: MediaItem, folder: String): Boolean =
            item.relativePath.trimEnd('/').equals(folder.trimEnd('/'), ignoreCase = true)
    }
}
