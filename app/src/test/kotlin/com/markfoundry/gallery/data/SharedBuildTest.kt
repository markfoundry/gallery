package com.markfoundry.gallery.data

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedBuildTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test
    fun aBuildSurvivesTheScreenThatAskedForItBeingCancelled() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val runs = AtomicInteger()
        val build = SharedBuild(scope) {
            runs.incrementAndGet()
            gate.await()
            "vectors"
        }
        // The Info sheet asks, then is closed while the model works.
        val asker = launch(Dispatchers.Default) { build.get() }
        while (runs.get() == 0) Thread.sleep(1)
        asker.cancelAndJoin()
        gate.complete(Unit)
        // The next sheet gets the finished result, and nothing was built twice.
        assertEquals("vectors", withTimeout(5_000) { build.get() })
        assertEquals(1, runs.get())
    }

    @Test
    fun askersAtTheSameTimeShareOneBuild() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val runs = AtomicInteger()
        val build = SharedBuild(scope) {
            runs.incrementAndGet()
            gate.await()
            42
        }
        val a = async(Dispatchers.Default) { build.get() }
        val b = async(Dispatchers.Default) { build.get() }
        while (runs.get() == 0) Thread.sleep(1)
        gate.complete(Unit)
        assertEquals(listOf(42, 42), listOf(a.await(), b.await()))
        assertEquals(1, runs.get())
    }

    @Test
    fun aBuildThatCouldNotBeMadeIsTriedAgainNextTime() = runBlocking {
        val runs = AtomicInteger()
        val build = SharedBuild(scope) {
            if (runs.incrementAndGet() == 1) null else "second try"
        }
        assertNull(build.get())
        assertEquals("second try", build.get())
        assertEquals("a made result is kept", "second try", build.get())
        assertEquals(2, runs.get())
    }
}
