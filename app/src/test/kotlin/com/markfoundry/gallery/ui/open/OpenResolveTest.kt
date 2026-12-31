package com.markfoundry.gallery.ui.open

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenResolveTest {
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun stop() = work.cancel()

    @Test
    fun theFirstFileIsShownWithoutWaitingForTheOthers() = runBlocking {
        val inputs = (0 until 100).toList()
        val started = System.nanoTime()
        val first = OpenResolve.all(inputs, work, late = { _, _ -> -1 }) { _, n ->
            Thread.sleep(50)
            n
        }.first()
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(listOf(0), first.items)
        assertFalse(first.complete)
        // One read of 50 ms, not a hundred of them one after the other.
        assertTrue("first file after $ms ms", ms < 1_000)
    }

    @Test
    fun theWholeListComesInOrderAFewReadsAtATime() = runBlocking {
        val running = AtomicInteger()
        val most = AtomicInteger()
        val all = OpenResolve.all((0 until 40).toList(), work, parallel = 4, late = { _, _ -> -1 }) { _, n ->
            most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            Thread.sleep(5)
            running.decrementAndGet()
            n * 10
        }.toList()
        assertEquals(2, all.size)
        assertTrue(all.last().complete)
        assertEquals((0 until 40).map { it * 10 }, all.last().items)
        assertTrue("at most 4 at once, saw ${most.get()}", most.get() in 2..4)
    }

    @Test
    fun oneFileIsOneAnswerAndNoFilesIsAnEmptyOne() = runBlocking {
        val one = OpenResolve.all(listOf("a"), work, late = { _, _ -> "late" }) { _, s -> s + "!" }.toList()
        assertEquals(1, one.size)
        assertEquals(listOf("a!"), one[0].items)
        assertTrue(one[0].complete)
        val none = OpenResolve.all(emptyList<String>(), work, late = { _, _ -> "late" }) { _, s -> s }.toList()
        assertTrue(none.single().items.isEmpty())
        assertTrue(none.single().complete)
    }

    @Test
    fun aProviderThatNeverAnswersOrThrowsDoesNotHoldTheOthers() = runBlocking {
        val never = CountDownLatch(1)
        try {
            val all = OpenResolve.all(listOf(0, 1, 2, 3), work, timeoutMs = 200, late = { i, _ -> -i }) { _, n ->
                when (n) {
                    1 -> never.await()
                    2 -> throw IllegalStateException("provider died")
                }
                n * 10
            }.toList().last()
            assertTrue(all.complete)
            assertEquals(listOf(0, -1, -2, 30), all.items)
        } finally {
            never.countDown()
        }
    }
}
