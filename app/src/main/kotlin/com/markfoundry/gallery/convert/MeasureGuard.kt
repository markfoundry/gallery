package com.markfoundry.gallery.convert

import kotlin.coroutines.cancellation.CancellationException

/**
 * The sheet's size for one photo, from [estimate] (the encoded byte count, or null when the picture would not fit the phone's
 * memory). A photo the decoder cannot read (a truncated or damaged file throws `ImageDecoder.DecodeException`, an
 * `IOException` for a file that went away) is [SingleEngine.Measured.Unreadable]: the sheet says so instead of the app dying.
 * Cancellation is never swallowed. [onFailure] gets the exception, for the log.
 */
internal suspend fun guardedMeasure(onFailure: (Exception) -> Unit = {}, estimate: suspend () -> Long?): SingleEngine.Measured =
    try {
        estimate()?.let { SingleEngine.Measured.Bytes(it) } ?: SingleEngine.Measured.TooBig
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onFailure(e)
        SingleEngine.Measured.Unreadable
    }
