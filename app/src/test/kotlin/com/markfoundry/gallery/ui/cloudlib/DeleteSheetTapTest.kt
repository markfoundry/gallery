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
}
