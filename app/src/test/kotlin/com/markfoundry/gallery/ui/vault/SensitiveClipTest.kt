package com.markfoundry.gallery.ui.vault

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveClipTest {
    private val ours = SensitiveClip.Stamp("Recovery code", 1_000)

    @Test
    fun clearsTheCodeWhileItIsStillOnTheClipboard() {
        assertTrue(SensitiveClip.shouldClear(ours, current = ours, canSee = true))
    }

    @Test
    fun leavesSomethingCopiedAfterItAlone() {
        assertFalse(SensitiveClip.shouldClear(ours, current = SensitiveClip.Stamp("Recovery code", 2_000), canSee = true))
        assertFalse(SensitiveClip.shouldClear(ours, current = SensitiveClip.Stamp("Link", 1_000), canSee = true))
    }

    @Test
    fun anEmptyClipboardNeedsNothing() {
        assertFalse(SensitiveClip.shouldClear(ours, current = null, canSee = true))
    }

    @Test
    fun clearsWhenAndroidHidesTheClipboardFromTheApp() {
        // In the background the app cannot look: the code may still be there, so it is cleared (best effort).
        assertTrue(SensitiveClip.shouldClear(ours, current = null, canSee = false))
    }

    @Test
    fun theNoteOnThePageMatchesTheDelay() {
        assertTrue(VaultCopy.CLIPBOARD_NOTE.contains("${SensitiveClip.CLEAR_AFTER_MS / 60_000} minute"))
        assertTrue(VaultCopy.CLIPBOARD_NOTE.contains("keyboard")) // says what it cannot clear
    }
}
