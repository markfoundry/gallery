package com.markfoundry.gallery.convert

import java.io.FileNotFoundException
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
    fun aDamagedPhotoIsUnreadableAndIsLogged() = runBlocking {
        val seen = mutableListOf<Exception>()
        // SingleDecode turns android.graphics.ImageDecoder.DecodeException ("Input was incomplete") into this.
        val m = guardedMeasure(onFailure = { seen += it }) { throw UnreadablePhotoException(IOException("Input was incomplete.")) }
        assertSame(SingleEngine.Measured.Unreadable, m)
        assertEquals(1, seen.size)
    }

    @Test
    fun aPhotoThatWentAwayOrWasRevokedIsGoneNotDamaged() = runBlocking {
        assertSame(SingleEngine.Measured.Gone, guardedMeasure { throw FileNotFoundException("open failed: ENOENT") })
        assertSame(SingleEngine.Measured.Gone, guardedMeasure { throw SecurityException("permission revoked") })
    }

    @Test
    fun anyOtherFailureIsNotBlamedOnThePhoto() = runBlocking {
        val seen = mutableListOf<Exception>()
        assertSame(SingleEngine.Measured.Failed, guardedMeasure(onFailure = { seen += it }) { error("estimate: the encoder refused") })
        assertSame(SingleEngine.Measured.Failed, guardedMeasure { throw IOException("the provider died") })
        assertEquals(1, seen.size)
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
