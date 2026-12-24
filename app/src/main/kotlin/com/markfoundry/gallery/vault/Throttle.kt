package com.markfoundry.gallery.vault

import java.io.File
import org.json.JSONObject

/**
 * Wrong-PIN throttling, kept in a file so force-stopping the app does not reset it. Five tries are free;
 * then the wait is 30 s and doubles with each further failure, up to 15 min. Enforced by the app, not by
 * secure hardware.
 *
 * Each attempt is counted as a failure BEFORE the PIN is checked and cleared only on success, so killing
 * the app during the check gives no free try. Moving the clock back restarts the wait instead of ending it.
 */
class AttemptThrottle internal constructor(
    private val file: File,
    private val clock: VaultClock,
    private val durability: Durability,
) {
    data class State(val failures: Int = 0, val lastFailureWallMs: Long = 0)

    sealed interface Gate {
        /** The attempt is counted; report the outcome with [succeeded] (a failure needs no call). */
        data class Open(val failuresIncludingThis: Int) : Gate

        data class Wait(val remainingMs: Long) : Gate
    }

    @Volatile
    var state: State = load()
        private set

    val failures: Int get() = state.failures

    fun remainingMs(): Long {
        val s = state
        val wait = lockoutMs(s.failures)
        if (wait == 0L) return 0
        val now = clock.wallMs()
        if (now < s.lastFailureWallMs) { // clock moved back: start the wait again from now
            save(s.copy(lastFailureWallMs = now))
            return wait
        }
        return (s.lastFailureWallMs + wait - now).coerceAtLeast(0)
    }

    @Synchronized
    fun begin(): Gate {
        val remaining = remainingMs()
        if (remaining > 0) return Gate.Wait(remaining)
        val next = State(state.failures + 1, clock.wallMs())
        save(next)
        return Gate.Open(next.failures)
    }

    @Synchronized
    fun succeeded() {
        if (state.failures != 0) save(State())
    }

    @Synchronized
    fun reset() = save(State())

    private fun save(s: State) {
        state = s
        file.parentFile?.mkdirs()
        durability.writeAtomically(file, JSONObject().put("failures", s.failures).put("last", s.lastFailureWallMs).toString().toByteArray())
    }

    private fun load(): State = try {
        val o = JSONObject(file.readText())
        State(o.getInt("failures").coerceAtLeast(0), o.getLong("last"))
    } catch (_: Exception) {
        State()
    }

    companion object {
        const val FREE_TRIES = 5
        const val FIRST_WAIT_MS = 30_000L
        const val MAX_WAIT_MS = 15 * 60_000L

        /** Wait after [failures] consecutive failures: 0 for the first 4, then 30 s, 1, 2, 4, 8, 15, 15... min. */
        fun lockoutMs(failures: Int): Long {
            if (failures < FREE_TRIES) return 0
            val doublings = (failures - FREE_TRIES).coerceAtMost(10)
            return (FIRST_WAIT_MS shl doublings).coerceAtMost(MAX_WAIT_MS)
        }
    }
}
