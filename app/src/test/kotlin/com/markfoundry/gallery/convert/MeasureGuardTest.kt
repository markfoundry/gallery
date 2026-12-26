package com.markfoundry.gallery.convert

import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** "Compress..." on a truncated photo used to kill the app: the decoder's exception left the estimate uncaught. */
class MeasureGuardTest {
    @Test
    fun aSizeIsABytesCount() = runBlocking {
        assertEquals(SingleEngine.Measured.Bytes(1234L), guardedMeasure { 1234L })
    }

    @Test
    fun noRoomInMemoryIsTooBigNotUnreadable() = runBlocking {
        assertSame(SingleEngine.Measured.TooBig, guardedMeasure { null })
    }

    @Test
    fun aDecoderFailureIsUnreadableAndIsLogged() = runBlocking {
        val seen = mutableListOf<Exception>()
        // android.graphics.ImageDecoder.DecodeException is an IOException ("Input was incomplete").
        val m = guardedMeasure(onFailure = { seen += it }) { throw IOException("Input was incomplete.") }
        assertSame(SingleEngine.Measured.Unreadable, m)
        assertEquals(1, seen.size)
    }

    @Test
    fun anyOtherFailureOfTheEstimateIsUnreadableToo() = runBlocking {
        assertSame(SingleEngine.Measured.Unreadable, guardedMeasure { error("estimate: the encoder refused") })
        assertSame(SingleEngine.Measured.Unreadable, guardedMeasure { throw SecurityException("gone") })
    }

    @Test
    fun cancellationIsNeverSwallowed() = runBlocking {
        try {
            guardedMeasure { throw CancellationException("sheet closed") }
            fail("a cancelled measure must stay cancelled")
        } catch (e: CancellationException) {
            assertTrue(e.message == "sheet closed")
        }
    }
}
