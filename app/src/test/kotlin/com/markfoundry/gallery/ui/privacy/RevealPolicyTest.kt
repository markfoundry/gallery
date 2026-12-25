package com.markfoundry.gallery.ui.privacy

import com.markfoundry.gallery.vault.VaultState
import org.junit.Assert.assertEquals
import org.junit.Test

class RevealPolicyTest {
    private fun locked(biometric: Boolean) = VaultState.Locked(biometricOn = biometric, biometricInvalidated = false, waitMs = 0, failures = 0)

    @Test
    fun withoutAVaultNothingIsAskedBecauseBlurIsNotSecurity() {
        assertEquals(RevealPath.FREE, RevealPolicy.pathFor(VaultState.NotSetUp))
        assertEquals(RevealPath.FREE, RevealPolicy.pathFor(VaultState.Damaged))
    }

    @Test
    fun aLockedVaultWithFingerprintAsksForTheFingerprint() {
        assertEquals(RevealPath.BIOMETRIC, RevealPolicy.pathFor(locked(biometric = true)))
    }

    @Test
    fun aLockedVaultWithOnlyAPinSendsTheUserToTheVaultFirst() {
        assertEquals(RevealPath.UNLOCK_VAULT, RevealPolicy.pathFor(locked(biometric = false)))
    }

    @Test
    fun aVaultTheUserHasJustOpenedAlreadyKnowsWhoIsHolding() {
        assertEquals(RevealPath.FREE, RevealPolicy.pathFor(null, vaultOpen = true))
    }

    @Test
    fun anUnknownVaultStateNeverSkipsTheCheck() {
        assertEquals(RevealPath.UNLOCK_VAULT, RevealPolicy.pathFor(null))
    }
}
