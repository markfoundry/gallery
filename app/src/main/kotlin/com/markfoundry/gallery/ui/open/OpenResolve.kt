package com.markfoundry.gallery.ui.open

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** What is known of the handed-over files so far: [items] is the first alone until [complete]. */
internal class Resolved<O>(val items: List<O>, val complete: Boolean)

/**
 * Reads the handed-over files without leaving the screen black: the first one is given as soon as it is known (it is
 * the one the user opened), then the whole list once the rest were read, a few at a time ([PARALLEL]). Each read has
 * [TIMEOUT_MS]: a provider that does not answer (a cloud file with no network) gives [late] for that file instead of
 * holding the others. The reads are plain blocking calls that cannot be interrupted, so they run in [work], which
 * outlives a wait that gave up.
 */
internal object OpenResolve {
    const val PARALLEL = 4
    const val TIMEOUT_MS = 10_000L

    fun <I, O> all(
        inputs: List<I>,
        work: CoroutineScope,
        parallel: Int = PARALLEL,
        timeoutMs: Long = TIMEOUT_MS,
        late: (Int, I) -> O,
        read: (Int, I) -> O,
    ): Flow<Resolved<O>> = flow {
        suspend fun one(i: Int): O = try {
            withTimeoutOrNull(timeoutMs) { work.async { read(i, inputs[i]) }.await() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: late(i, inputs[i])
        if (inputs.isEmpty()) {
            emit(Resolved(emptyList(), complete = true))
            return@flow
        }
        val first = one(0)
        if (inputs.size > 1) emit(Resolved(listOf(first), complete = false))
        val gate = Semaphore(parallel)
        val rest = coroutineScope { (1 until inputs.size).map { i -> async { gate.withPermit { one(i) } } }.awaitAll() }
        emit(Resolved(listOf(first) + rest, complete = true))
    }
}
