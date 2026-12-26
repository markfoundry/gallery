package com.markfoundry.gallery.ui.vault

import com.markfoundry.gallery.vault.AutoLock
import com.markfoundry.gallery.vault.TestEnv
import com.markfoundry.gallery.vault.VaultState
import com.markfoundry.gallery.vault.created
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Copy on the recovery-code page leaves the app for a password manager. The lock delay defaults to 0, so without a hold the
 * Vault locked at once and took the page and its new code with it.
 */
class PickerHoldTest {
    private val env = TestEnv()

    @After
    fun tearDown() = env.cleanup()

    @Test
    fun theHoldIsTakenBeforeTheCodeIsCopied() {
        val (v, _) = env.created()
        var graceWhenCopying = -1L
        PickerHold(v).copyingOut { graceWhenCopying = v.autoLock.onBackground() }
        assertEquals(AutoLock.HOLD_GRACE_MS, graceWhenCopying)
    }

    @Test
    fun leavingForAPasswordManagerDoesNotLockAtOnce() {
        val (v, _) = env.created()
        PickerHold(v).copyingOut { }
        v.onAppBackground() // the lock delay is 0: this locked at once before the hold
        assertTrue(v.state.value is VaultState.Open)
        v.onAppForeground()
        assertTrue(v.state.value is VaultState.Open)
    }

    @Test
    fun withoutTheHoldTheVaultLocksAtOnceAndAReleasedHoldIsGone() {
        val (v, _) = env.created()
        val hold = PickerHold(v)
        hold.copyingOut { }
        hold.release() // the page went away
        v.onAppBackground()
        assertTrue(v.state.value is VaultState.Locked)
    }
}
