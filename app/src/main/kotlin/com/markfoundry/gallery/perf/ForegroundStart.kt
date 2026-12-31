package com.markfoundry.gallery.perf

import com.markfoundry.gallery.log.Log
import kotlinx.coroutines.CancellationException

/**
 * A worker's step to the foreground (its notification), the same for every worker. Android may refuse it (the work began with
 * no screen showing, or the day's foreground time is used up): the work then goes on as plain background work, and the refusal
 * is logged once per [QUIET_MS] for each worker, with how many were left out since (a worker that is run again and again would
 * otherwise fill the log file with the one line).
 *
 * A stop is not a refusal. `CancellationException` is an `IllegalStateException`, so it is caught first and thrown on: a stopped
 * worker must end, and its stop must not be logged as "not allowed".
 */
class ForegroundStart(private val nowMs: () -> Long, private val warn: (tag: String, message: String, error: Throwable) -> Unit) {
    private class Told(var atMs: Long, var leftOut: Int = 0)

    private val told = HashMap<String, Told>()

    /**
     * Runs [start] (the worker's `setForeground`). True when it is in the foreground now; false when Android refused, which is
     * logged under [tag] with [otherwise] (what the work does instead, for the line).
     */
    suspend fun attempt(tag: String, otherwise: String, start: suspend () -> Unit): Boolean = try {
        start()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalStateException) {
        refused(tag, "goForeground: not allowed now, $otherwise", e)
        false
    } catch (e: SecurityException) {
        refused(tag, "goForeground: refused, $otherwise", e)
        false
    }

    private fun refused(tag: String, message: String, error: Exception) {
        val line = synchronized(told) {
            val now = nowMs()
            val last = told[tag]
            when {
                last == null -> {
                    told[tag] = Told(now)
                    message
                }
                now - last.atMs < QUIET_MS -> {
                    last.leftOut++
                    null
                }
                else -> {
                    val leftOut = last.leftOut
                    last.atMs = now
                    last.leftOut = 0
                    if (leftOut > 0) "$message ($leftOut more since the last line)" else message
                }
            }
        }
        if (line != null) warn(tag, line, error)
    }

    companion object {
        /** A worker's refusals are logged at most once in this long. */
        const val QUIET_MS = 60 * 60 * 1000L

        /** The one every worker uses: a clock that never goes back, and the app's log. */
        val shared = ForegroundStart({ System.nanoTime() / 1_000_000 }) { tag, message, error -> Log.w(tag, message, error) }
    }
}
