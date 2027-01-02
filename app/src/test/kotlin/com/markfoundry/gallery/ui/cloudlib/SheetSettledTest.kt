package com.markfoundry.gallery.ui.cloudlib

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Test

/** A one-tap Confirm is off until its sheet stands still. */
class SheetSettledTest {
    @Test
    fun confirmWaitsForTheSheetToStandOpen() = runBlocking {
        val at = MutableStateFlow(SheetAt(open = false, offset = 900f))
        val settled = MutableStateFlow(false)
        val watch = launch { sheetSettled(at, holdMs = 200) { settled.value = it } }
        // Sliding up, longer than the hold in all: never settled.
        for (y in 8 downTo 0) {
            at.value = SheetAt(open = false, offset = y * 100f)
            delay(30)
        }
        assertFalse(settled.value)
        at.value = SheetAt(open = true, offset = 0f)
        delay(50)
        assertFalse("open but only just", settled.value)
        withTimeout(10_000) { settled.first { it } }
        at.value = SheetAt(open = true, offset = 40f)
        withTimeout(10_000) { settled.first { !it } }
        watch.cancel()
    }
}
