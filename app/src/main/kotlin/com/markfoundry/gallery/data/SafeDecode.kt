package com.markfoundry.gallery.data

import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs one decode (a thumbnail, a bitmap, a header read) and turns ANY failure into null, the placeholder: a missing
 * or revoked file, a corrupt or cut header, and also Errors a hostile or huge file can cause inside the platform
 * decoders (OutOfMemoryError, StackOverflowError) or an old platform's missing method. Cancellation is not a failure
 * and is thrown on. [onFailure] sees what went wrong (for a log line).
 */
inline fun <T> decodeOrNull(onFailure: (Throwable) -> Unit = {}, block: () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    onFailure(e)
    null
}
