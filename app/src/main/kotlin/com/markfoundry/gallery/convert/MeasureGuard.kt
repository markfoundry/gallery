package com.markfoundry.gallery.convert

import java.io.FileNotFoundException
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * The decoder said the photo's own bytes are damaged or cut short (`ImageDecoder.DecodeException`, "Input was incomplete"). Only this
 * means "damaged": an unreachable file or a provider that failed is something else ([guardedMeasure]).
 */
internal class UnreadablePhotoException(cause: Throwable) : IOException("the photo could not be decoded", cause)

/**
 * The sheet's size for one photo, from [estimate] (the encoded byte count, or null when the picture would not fit the phone's
 * memory). What goes wrong says what is true: a damaged or truncated photo ([UnreadablePhotoException]) is
 * [SingleEngine.Measured.Unreadable]; a photo that went away or that the app may no longer open (`FileNotFoundException`,
 * `SecurityException`: deleted, trashed, access revoked) is [SingleEngine.Measured.Gone]; anything else (the encoder refusing, a
 * provider hiccup) is [SingleEngine.Measured.Failed], which does not blame the file. Cancellation is never swallowed.
 * [onFailure] gets the exception, for the log.
 */
internal suspend fun guardedMeasure(onFailure: (Exception) -> Unit = {}, estimate: suspend () -> Long?): SingleEngine.Measured =
    try {
        estimate()?.let { SingleEngine.Measured.Bytes(it) } ?: SingleEngine.Measured.TooBig
    } catch (e: CancellationException) {
        throw e
    } catch (e: UnreadablePhotoException) {
        onFailure(e)
        SingleEngine.Measured.Unreadable
    } catch (e: Exception) {
        onFailure(e)
        if (e is FileNotFoundException || e is SecurityException) SingleEngine.Measured.Gone else SingleEngine.Measured.Failed
    }
