package com.markfoundry.gallery.actions

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Write the file directly, else ask the system first" for an original that another app owns. With [tryDirect] the write
 * is tried first and the system's dialog is raised only when it is refused with a SecurityException: a grant the user
 * already gave (one dialog earlier in the same rotate, or media management) is used, so a put-back after a failed write
 * never raises a second dialog. Without it the dialog comes first. Cancelling the caller is never reported as a failed
 * write: it is rethrown, so the caller can tell "stopped" from "broke".
 */
internal object WriteAccess {
    suspend fun run(
        tryDirect: Boolean,
        ask: suspend () -> Boolean?,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        write: suspend () -> WriteResult,
    ): WriteResult {
        if (tryDirect) {
            val direct = attempt(dispatcher, write)
            direct.getOrNull()?.let { return it }
            if (direct.exceptionOrNull() !is SecurityException) return WriteResult.FAILED
        }
        val allowed = ask() ?: return WriteResult.FAILED
        if (!allowed) return WriteResult.CANCELLED
        return attempt(dispatcher, write).getOrDefault(WriteResult.FAILED)
    }

    private suspend fun attempt(dispatcher: CoroutineDispatcher, write: suspend () -> WriteResult): Result<WriteResult> = try {
        Result.success(withContext(dispatcher) { write() })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
