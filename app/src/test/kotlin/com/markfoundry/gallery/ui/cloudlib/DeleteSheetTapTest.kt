package com.markfoundry.gallery.ui.cloudlib

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/** The tap of a red button: once the save has begun, its answer reaches the screen, whatever happens to the sheet meanwhile. */
class DeleteSheetTapTest {
    @Test
    fun theAnswerOfATapArrivesAlsoWhenTheSheetWasClosedWhileItWasSaved() = runBlocking {
        val saving = CompletableDeferred<Unit>()
        val saved = CompletableDeferred<Unit>()
        val told = CompletableDeferred<String>()
        // The sheet's own scope, as rememberCoroutineScope gives it: it ends when the sheet leaves the screen.
        val sheet = CoroutineScope(Job() + Dispatchers.Default)
        val tap = sheet.launch {
            askedInOnePiece({
                saving.complete(Unit)
                saved.await()
                "saved"
            }) { told.complete(it) }
        }
        withTimeout(10_000) { saving.await() }
        // Back, while the request is being saved.
        sheet.cancel()
        saved.complete(Unit)
        withTimeout(10_000) { tap.join() }
        assertEquals("the request was saved, and the screen was told", "saved", withTimeout(10_000) { told.await() })
    }

    @Test
    fun aSecondTapInTheListAsksNothingWhileTheFirstIsBeingSaved() = runBlocking {
        val one = OneAsk()
        val saving = CompletableDeferred<Unit>()
        val saved = CompletableDeferred<Unit>()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val told = java.util.concurrent.CopyOnWriteArrayList<String>()
        // A scope of its own: an assertion that fails here must not wait for a save that is never answered.
        val first = CoroutineScope(Job() + Dispatchers.Default).launch {
            one.ask({
                asked.incrementAndGet()
                saving.complete(Unit)
                saved.await()
                "saved"
            }) { told += it }
        }
        withTimeout(10_000) { saving.await() }
        assertEquals(true, one.busy)
        // The double tap: nothing is asked, so no "could not be done" is said over the request that was saved.
        assertEquals(false, one.ask({ asked.incrementAndGet(); "refused" }) { told += it })
        saved.complete(Unit)
        withTimeout(10_000) { first.join() }
        assertEquals(1, asked.get())
        assertEquals(listOf("saved"), told.toList())
        // Answered: the next tap is taken again.
        assertEquals(false, one.busy)
        assertEquals(true, one.ask({ "next" }) { told += it })
        assertEquals(listOf("saved", "next"), told.toList())
    }

    @Test
    fun aTapInTheListIsAnsweredAlsoWhenTheSheetWasClosedWhileItWasSaved() = runBlocking {
        val one = OneAsk()
        val saving = CompletableDeferred<Unit>()
        val saved = CompletableDeferred<Unit>()
        val told = CompletableDeferred<String>()
        val sheet = CoroutineScope(Job() + Dispatchers.Default)
        val tap = sheet.launch {
            one.ask({
                saving.complete(Unit)
                saved.await()
                "saved"
            }) { told.complete(it) }
        }
        withTimeout(10_000) { saving.await() }
        sheet.cancel()
        saved.complete(Unit)
        withTimeout(10_000) { tap.join() }
        assertEquals("saved", withTimeout(10_000) { told.await() })
        assertEquals("and the list takes a tap again", false, one.busy)
    }
}
