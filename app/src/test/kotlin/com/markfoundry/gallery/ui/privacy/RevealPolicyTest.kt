package com.markfoundry.gallery.ui.privacy

import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.vault.VaultState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun liftingTheBlurOfAFolderThatIsBlurredNowAsksTheSameLockAsShowingIt() {
        val folders = PrivateFolders().blur("Pictures/Diary/")
        assertTrue(RevealPolicy.unblurNeedsGate(folders, "Pictures/Diary/"))
    }

    @Test
    fun aFolderAlreadyShownThisSessionOrNotBlurredNeedsNoNewProof() {
        val folders = PrivateFolders().blur("Pictures/Diary/")
        assertFalse("shown already: the lock was passed", RevealPolicy.unblurNeedsGate(folders.reveal(true), "Pictures/Diary/"))
        assertFalse("not blurred at all", RevealPolicy.unblurNeedsGate(folders, "DCIM/Camera/"))
        assertFalse(RevealPolicy.unblurNeedsGate(PrivateFolders(), "Pictures/Diary/"))
    }

    /** Review of 28 Dec: the prompt and the message said "show blurred folders" for a single page, which shows that page only. */
    @Test
    fun aSinglePageAsksInTheWordsOfThatPage() {
        assertEquals(RevealWords("Show this photo", "Unlock the Vault first to show this photo"), RevealWords.one(isVideo = false))
        assertEquals(RevealWords("Show this video", "Unlock the Vault first to show this video"), RevealWords.one(isVideo = true))
        assertEquals(RevealWords("Show blurred folders", "Unlock the Vault first to show blurred folders"), RevealWords.FOLDERS)
        val gate = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/privacy/RevealGate.kt" }.second)
        assertTrue("the prompt and the message use the words asked", gate.contains("message(words.unlockFirst)") && gate.contains("showVaultBiometricPrompt(activity, start.cipher, words.title, PROMPT_NEGATIVE)"))
        assertTrue("the request without words is the folders'", gate.contains("fun request(onGranted: () -> Unit) = ask(RevealWords.FOLDERS, onGranted)"))
        val files = com.markfoundry.gallery.SourceScan.files().toMap()
        for ((rel, call) in listOf(
            "ui/cloudlib/CloudViewer.kt" to "revealGate.request(RevealWords.one(facts.isVideo)) { veil.reveal(id) }",
            "ui/viewer/ViewerScreen.kt" to "revealGate.request(RevealWords.one(item.isVideo)) { veil.reveal(item.id) }",
            "ui/open/OpenWithScreen.kt" to "revealGate.request(RevealWords.one(item.isVideo)) { veil.veil.reveal(item.id) }",
        )) assertTrue(rel, com.markfoundry.gallery.SourceScan.code(files.getValue(rel)).contains(call))
    }
}
