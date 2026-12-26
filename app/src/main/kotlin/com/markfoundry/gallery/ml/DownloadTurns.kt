package com.markfoundry.gallery.ml

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * Who downloads next. The setup step queues three models at once, each with its own WorkManager work (so every screen still
 * reads one model's state from its own unique work), but the phone should fetch them one at a time, smallest first, with one
 * notification at a time. A model [queue]d here waits in [await] until every model queued ahead of it has finished
 * ([done]) or left ([drop]); a model that was never queued (a single model's own sheet) never waits.
 *
 * The queue lives in this process only. If the process dies, WorkManager starts the works again and they run without
 * waiting: still correct, only no longer one at a time. A worker that is stopped for its constraints (Wi-Fi gone, battery
 * low) or retried keeps its place; it leaves with [done] only when it succeeded or gave up for good.
 */
class DownloadTurns {
    private val waiting = MutableStateFlow<List<String>>(emptyList())

    /** The ids still queued, in the order they will download. */
    val order: List<String> get() = waiting.value

    /** Appends [ids] in this order; an id that is queued already keeps its place. */
    fun queue(ids: List<String>) {
        waiting.update { now -> now + ids.filter { it !in now }.distinct() }
    }

    /** Suspends until nothing queued is ahead of [id] (at once for a model that is not queued). Cancelling it leaves the queue as it is. */
    suspend fun await(id: String) {
        waiting.first { queue -> id !in queue || queue.first() == id }
    }

    /** [id] finished (downloaded, or failed for good): the next one may start. */
    fun done(id: String) {
        waiting.update { it - id }
    }

    /** [id] will not run (cancelled, deleted, or asked for on its own): it no longer holds the others back. */
    fun drop(id: String) = done(id)
}
