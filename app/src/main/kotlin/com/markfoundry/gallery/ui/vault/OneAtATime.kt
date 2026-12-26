package com.markfoundry.gallery.ui.vault

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.cancellation.CancellationException

/**
 * One write at a time for a button that derives keys or writes files ("Create Vault", the new recovery code's "Done"): a second
 * tap while the first runs is ignored, [busy] switches the button off, and a failure of any kind comes back as a result for the
 * screen to say, never as a crash. A cancellation is not a failure: it goes on.
 */
@Stable
internal class OneAtATime {
    var busy by mutableStateOf(false)
        private set

    /** Null when another call is still running; else what [block] returned, or the exception it threw. */
    suspend fun <T> run(block: suspend () -> T): Result<T>? {
        if (busy) return null
        busy = true
        try {
            return try {
                Result.success(block())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        } finally {
            busy = false
        }
    }
}
