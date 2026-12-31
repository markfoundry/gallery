package com.markfoundry.gallery.ui.people

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A page of faces opening at once: each crop decodes a whole photo, so only two decode at a time. */
class DecodeLimitTest {
    @Test
    fun aPageOfThirtyCropsNeverDecodesMoreThanTwoAtOnce() = runBlocking {
        val limit = DecodeLimit(2)
        val running = AtomicInteger()
        val most = AtomicInteger()
        val done = (1..30).map { n ->
            async(Dispatchers.IO) {
                limit.limited {
                    most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                    delay(5)
                    running.decrementAndGet()
                    n
                }
            }
        }.awaitAll()
        assertEquals((1..30).toList(), done)
        assertEquals(2, most.get())
    }

    @Test
    fun aCropCancelledWhileItWaitedDecodesNothingAndGivesItsTurnOn() = runBlocking {
        val limit = DecodeLimit(1)
        val hold = CompletableDeferred<Unit>()
        val holding = CompletableDeferred<Unit>()
        val first = launch(Dispatchers.IO) { limit.limited { holding.complete(Unit); hold.await() } }
        holding.await()
        var ran = false
        val waiting = launch(Dispatchers.IO) { limit.limited { ran = true } }
        delay(50)
        waiting.cancelAndJoin()
        hold.complete(Unit)
        first.join()
        assertTrue("the cancelled one never ran", !ran)
        // The turn is free again, and a failure inside a block gives it back too.
        runCatching { limit.limited { throw IllegalStateException("decode failed") } }
        assertEquals(7, limit.limited { 7 })
    }
}
