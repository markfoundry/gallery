package com.markfoundry.gallery.vault

import com.markfoundry.gallery.isOutOfSpace
import java.io.File
import java.io.IOException
import org.json.JSONObject

/**
 * Wrong-PIN throttling, kept in a file so force-stopping the app does not reset it. Five tries are free;
 * then the wait is 30 s and doubles with each further failure, up to 15 min. Enforced by the app, not by
 * secure hardware.
 *
 * Each attempt is counted as a failure BEFORE the PIN is checked and cleared only on success, so killing
 * the app during the check gives no free try.
 *
 * The wait is measured twice and the longer one counts: on the wall clock (moving it back restarts the wait)
 * and on the monotonic clock, which counts deep sleep and cannot be set, so moving the clock forward ends
 * nothing. A reboot restarts the monotonic clock; the time it can vouch for is then only the time since boot,
 * so after a reboot the wait counts again from boot. Both stamps are saved.
 */
class AttemptThrottle internal constructor(
    private val file: File,
    private val clock: VaultClock,
    private val durability: Durability,
) {
    /** [lastFailureElapsedMs] is null in files written before it was kept. */
    data class State(val failures: Int = 0, val lastFailureWallMs: Long = 0, val lastFailureElapsedMs: Long? = null)

    sealed interface Gate {
        /** The attempt is counted; report the outcome with [succeeded] (a failure needs no call). */
        data class Open(val failuresIncludingThis: Int) : Gate

        data class Wait(val remainingMs: Long) : Gate

        /**
         * The attempt could not be written down, so it is refused: not counted and not checked. A try that is counted only in
         * memory would be forgotten when the app is killed, and that gives free tries to whoever fills the disk.
         * [outOfSpace]: the phone is full; else the write failed some other way.
         */
        data class NotRecorded(val outOfSpace: Boolean) : Gate
    }

    @Volatile
    var state: State = load()
        private set

    val failures: Int get() = state.failures

    @Synchronized
    fun remainingMs(): Long {
        var s = state
        val wait = lockoutMs(s.failures)
        if (wait == 0L) return 0
        val wall = clock.wallMs()
        if (wall < s.lastFailureWallMs) { // clock moved back: start the wall-clock wait again from now
            s = s.copy(lastFailureWallMs = wall)
            save(s)
        }
        val byWall = (s.lastFailureWallMs + wait - wall).coerceIn(0, wait)
        return maxOf(byWall, (wait - monotonicPassed(s)).coerceIn(0, wait))
    }

    /**
     * Time the monotonic clock vouches for since the last failure, never more than really passed: after a reboot
     * (the clock is below the stamp, or the stamp is from another boot) it counts at most the time since boot.
     */
    private fun monotonicPassed(s: State): Long {
        val now = clock.elapsedMs()
        val since = s.lastFailureElapsedMs
        return if (since == null || now < since) now else now - since
    }

    @Synchronized
    fun begin(): Gate {
        val remaining = remainingMs()
        if (remaining > 0) return Gate.Wait(remaining)
        val next = State(state.failures + 1, clock.wallMs(), clock.elapsedMs())
        write(next)?.let { return Gate.NotRecorded(it.isOutOfSpace()) } // nothing changes: the try never happened
        state = next
        return Gate.Open(next.failures)
    }

    @Synchronized
    fun succeeded() {
        if (state.failures != 0) save(State())
    }

    @Synchronized
    fun reset() = save(State())

    /**
     * Clearing the count (a right PIN, a reset) or restarting a wait after the clock moved back changes memory first, then
     * the file. These must not throw: they run when the Vault is built, wiped and unlocked. When a restart of the wait
     * cannot be written the file keeps the older, stricter count. A CLEARED count that cannot be written must not come back
     * after a restart (the owner proved who they are; a stale 9 of 10 would then wipe the Vault on one typo), so the file is
     * deleted instead, which needs no room: [load] reads a missing file as zero.
     */
    private fun save(s: State) {
        state = s
        if (write(s) != null && s.failures == 0) removeFile()
    }

    private fun removeFile() {
        durability.remove(file)
        durability.remove(File(file.path + ".tmp")) // what the failed write left
        file.parentFile?.let(durability::syncDir)
    }

    /** Why the file could not be written (the old file is still whole), or null when it was. */
    private fun write(s: State): IOException? = try {
        file.parentFile?.mkdirs()
        val o = JSONObject().put("failures", s.failures).put("last", s.lastFailureWallMs)
        s.lastFailureElapsedMs?.let { o.put("elapsed", it) }
        durability.writeAtomically(file, o.toString().toByteArray())
        null
    } catch (e: IOException) {
        e
    }

    private fun load(): State = try {
        val o = JSONObject(file.readText())
        State(o.getInt("failures").coerceAtLeast(0), o.getLong("last"), if (o.has("elapsed")) o.getLong("elapsed") else null)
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
