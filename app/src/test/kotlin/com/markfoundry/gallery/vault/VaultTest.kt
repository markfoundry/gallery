package com.markfoundry.gallery.vault

import com.markfoundry.sealedbucket.vault.RecoveryCode
import java.io.File
import java.io.IOException
import java.security.ProviderException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultTest {
    private val env = TestEnv()

    @After
    fun tearDown() = env.cleanup()

    private fun Vault.wrong(n: Int) = repeat(n) { unlockWithPin("000001") }

    @Test
    fun setupWritesNothingUntilTheRecoveryCodeIsConfirmed() {
        val v = env.vault()
        assertEquals(VaultState.NotSetUp, v.state.value)
        val draft = (v.beginSetup("135790", "135790") as SetupStart.Ready).draft
        assertFalse(v.exists())
        assertFalse(File(v.dir, "keys.json").exists())
        assertFalse(v.finishSetup(draft, "ZZZZ".takeIf { it != draft.recoveryCode.lastFour } ?: "YYYY"))
        assertFalse(v.exists())
        assertTrue(v.finishSetup(draft, draft.recoveryCode.lastFour.lowercase()))
        assertTrue(v.state.value is VaultState.Open)
    }

    @Test
    fun aSecondConfirmOfTheSameDraftIsHarmless() {
        // Two quick taps on "Create Vault": the second call used to fail the "a vault already exists" check and end the app.
        val v = env.vault()
        val draft = (v.beginSetup("135790", "135790") as SetupStart.Ready).draft
        assertTrue(v.finishSetup(draft, draft.recoveryCode.lastFour))
        assertTrue(v.finishSetup(draft, draft.recoveryCode.lastFour))
        assertTrue(v.state.value is VaultState.Open)
    }

    @Test
    fun aWriteThatFailsDuringSetupThrowsAndARetryWithTheSameDraftCompletesIt() {
        // 1 = the key file, 3 = the settings file. (2, the attempt note, and 4, the item index, may fail without stopping setup.)
        for (failAt in listOf(1, 3)) {
            val e = TestEnv()
            try {
                val v = e.vault()
                val draft = (v.beginSetup("135790", "135790") as SetupStart.Ready).draft
                var syncs = 0
                e.durability.failSync = { ++syncs == failAt } // a nearly full disk: this one write fails
                assertThrows("write $failAt", IOException::class.java) { v.finishSetup(draft, draft.recoveryCode.lastFour) }
                assertFalse("write $failAt", v.state.value is VaultState.Open)
                val keysFile = File(e.dir, "vault/keys.json")
                val written = if (keysFile.exists()) keysFile.readBytes().toList() else null
                assertTrue("write $failAt", v.finishSetup(draft, draft.recoveryCode.lastFour)) // the same draft, the disk has room now
                assertTrue("write $failAt", v.state.value is VaultState.Open)
                if (written != null) assertEquals("the retry makes no new keys", written, keysFile.readBytes().toList())
                v.lock()
                assertEquals(UnlockResult.Opened, v.unlockWithPin("135790"))
                v.lock()
                assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(draft.recoveryCode.text))
            } finally {
                e.cleanup()
            }
        }
    }

    @Test
    fun aSetupWhoseAttemptNoteOrItemIndexCannotBeWrittenStillCompletes() {
        // 2 = the attempt note, 4 = the item index: both can be made again later, so setup finishes and the vault opens.
        for (failAt in listOf(2, 4)) {
            val e = TestEnv()
            try {
                val v = e.vault()
                val draft = (v.beginSetup("135790", "135790") as SetupStart.Ready).draft
                var syncs = 0
                e.durability.failSync = { ++syncs == failAt }
                assertTrue("write $failAt", v.finishSetup(draft, draft.recoveryCode.lastFour))
                e.durability.failSync = null
                assertTrue("write $failAt", v.state.value is VaultState.Open)
                v.lock()
                assertEquals("write $failAt", UnlockResult.Opened, v.unlockWithPin("135790"))
                v.lock()
                assertEquals("write $failAt", UnlockResult.Opened, v.unlockWithRecoveryCode(draft.recoveryCode.text))
            } finally {
                e.cleanup()
            }
        }
    }

    @Test
    fun aNewDraftAfterAFailedSetupReplacesTheHalfWrittenVault() {
        // The key file was written, a later write failed, and the person went Back (the draft is gone) or the page was recreated.
        val v = env.vault()
        val a = (v.beginSetup("135790", "135790") as SetupStart.Ready).draft
        var syncs = 0
        env.durability.failSync = { ++syncs == 3 } // the settings file
        assertThrows(IOException::class.java) { v.finishSetup(a, a.recoveryCode.lastFour) }
        env.durability.failSync = null
        assertTrue(v.exists())
        assertFalse(v.state.value is VaultState.Open)
        val b = (v.beginSetup("246802", "246802") as SetupStart.Ready).draft
        assertTrue(v.finishSetup(b, b.recoveryCode.lastFour))
        v.lock()
        assertTrue(v.unlockWithPin("135790") is UnlockResult.WrongPin) // the first attempt's PIN and code are gone
        assertEquals(UnlockResult.WrongCode, v.unlockWithRecoveryCode(a.recoveryCode.text))
        assertEquals(UnlockResult.Opened, v.unlockWithPin("246802"))
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(b.recoveryCode.text))
    }

    @Test
    fun aRepeatConfirmAfterTheVaultLockedDoesNotOpenItWithoutThePin() {
        val v = env.vault()
        val draft = (v.beginSetup("135790", "135790") as SetupStart.Ready).draft
        assertTrue(v.finishSetup(draft, draft.recoveryCode.lastFour))
        v.lock()
        assertTrue(v.finishSetup(draft, draft.recoveryCode.lastFour)) // a late second tap
        assertTrue(v.state.value is VaultState.Locked)
    }

    @Test
    fun anotherDraftStillCannotWriteOverAVault() {
        val (v, _) = env.created()
        val other = (v.beginSetup("246802", "246802") as SetupStart.Ready).draft
        try {
            v.finishSetup(other, other.recoveryCode.lastFour)
            org.junit.Assert.fail("a second vault must not be written over the first")
        } catch (e: IllegalStateException) {
            assertTrue(v.state.value is VaultState.Open)
        }
    }

    @Test
    fun setupRefusesWeakAndMismatchedPins() {
        val v = env.vault()
        assertEquals(SetupStart.Refused(PinRules.Problem.TOO_SIMPLE), v.beginSetup("123456", "123456"))
        assertEquals(SetupStart.Mismatch, v.beginSetup("135790", "135791"))
    }

    @Test
    fun pinUnlocksAndLockForgetsEverything() {
        val (v, _) = env.created()
        val store = v.store!!
        var locks = 0
        v.addLockListener { locks++ }
        v.lock()
        assertTrue(v.state.value is VaultState.Locked)
        assertNull(v.store)
        assertFalse(store.isOpen)
        assertEquals(1, locks)
        assertEquals(UnlockResult.Opened, v.unlockWithPin("135790"))
        assertNotNull(v.store)
    }

    @Test
    fun fiveWrongPinsMeanAThirtySecondWaitThatSurvivesARestart() {
        val (v, _) = env.created()
        v.lock()
        repeat(4) { assertTrue(v.unlockWithPin("000001") is UnlockResult.WrongPin) }
        assertEquals(UnlockResult.WrongPin(freeTriesLeft = 0, waitMs = 30_000), v.unlockWithPin("000001"))
        assertTrue(v.unlockWithPin("135790") is UnlockResult.Wait) // even the right PIN waits
        val restarted = env.vault()
        assertEquals(VaultState.Locked(biometricOn = false, biometricInvalidated = false, waitMs = 30_000, failures = 5), restarted.state.value)
        env.clock.advance(30_000)
        assertEquals(UnlockResult.Opened, restarted.unlockWithPin("135790"))
        assertEquals(0, (restarted.apply { lock() }.state.value as VaultState.Locked).failures)
    }

    @Test
    fun wipeAfterFailuresIsOffByDefault() {
        val (v, _) = env.created()
        v.lock()
        repeat(25) {
            env.clock.advance(AttemptThrottle.MAX_WAIT_MS)
            v.unlockWithPin("000001")
        }
        assertTrue(v.exists())
    }

    @Test
    fun wipeAfterFailuresDeletesTheVaultWhenTurnedOn() {
        val (v, code) = env.created()
        v.updateConfig { it.copy(wipeAfterFailures = 10) }
        v.lock()
        repeat(9) {
            env.clock.advance(AttemptThrottle.MAX_WAIT_MS)
            assertTrue(v.unlockWithPin("000001") is UnlockResult.WrongPin)
        }
        env.clock.advance(AttemptThrottle.MAX_WAIT_MS)
        assertEquals(UnlockResult.Wiped, v.unlockWithPin("000001"))
        assertEquals(VaultState.NotSetUp, v.state.value)
        assertTrue(v.dir.list()!!.isEmpty())
        assertEquals(UnlockResult.NotSetUp, v.unlockWithRecoveryCode(code.text))
    }

    private fun Vault.nineWrongTriesWithEraseOn() {
        updateConfig { it.copy(wipeAfterFailures = 10) }
        lock()
        repeat(9) {
            env.clock.advance(AttemptThrottle.MAX_WAIT_MS)
            assertTrue(unlockWithPin("000001") is UnlockResult.WrongPin)
        }
    }

    @Test
    fun aCountThatCouldNotBeClearedOnAFullDiskIsNotBroughtBackByARestartToWipeTheVault() {
        val (v, code) = env.created()
        v.nineWrongTriesWithEraseOn()
        env.durability.failSync = { true } // the disk is full
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(code.text)) // the owner proved who they are; the zero cannot be written
        env.durability.failSync = null
        assertEquals(0, (env.vault().state.value as VaultState.Locked).failures) // the app dies right here: still zero, not nine
        assertEquals(Vault.PinChange.Changed, v.changePin(null, "246813", "246813"))
        val restarted = env.vault() // the process died: a new Vault over the same folder
        assertEquals(0, (restarted.state.value as VaultState.Locked).failures)
        env.clock.advance(AttemptThrottle.MAX_WAIT_MS)
        assertTrue(restarted.unlockWithPin("000001") is UnlockResult.WrongPin) // one typo: not the tenth try, so not a wipe
        assertTrue(restarted.exists())
    }

    @Test
    fun theNewPinClearsACountThatNoOtherStepCouldClear() {
        val (v, code) = env.created()
        v.nineWrongTriesWithEraseOn()
        env.durability.failSync = { true }
        env.durability.failRemove = true // not even deleting the file works
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(code.text))
        env.durability.failSync = null
        env.durability.failRemove = false
        assertEquals(9, (env.vault().state.value as VaultState.Locked).failures) // the file still says nine
        assertEquals(Vault.PinChange.Changed, v.changePin(null, "246813", "246813")) // a new PIN: the count goes with the old one
        val restarted = env.vault()
        assertEquals(0, (restarted.state.value as VaultState.Locked).failures)
        env.clock.advance(AttemptThrottle.MAX_WAIT_MS)
        assertTrue(restarted.unlockWithPin("000001") is UnlockResult.WrongPin)
        assertTrue(restarted.exists())
    }

    @Test
    fun theRecoveryCodeOpensAndForcesANewPin() {
        val (v, code) = env.created()
        v.lock()
        assertTrue(v.unlockWithRecoveryCode(code.text.dropLast(1)) is UnlockResult.BadCode)
        assertEquals(UnlockResult.WrongCode, v.unlockWithRecoveryCode(RecoveryCode.generate().text))
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(code.text.lowercase()))
        assertTrue((v.state.value as VaultState.Open).mustChangePin)
        assertEquals(Vault.PinChange.Refused(PinRules.Problem.TOO_SIMPLE), v.changePin(null, "111111", "111111"))
        assertEquals(Vault.PinChange.Changed, v.changePin(null, "246813", "246813"))
        assertFalse((v.state.value as VaultState.Open).mustChangePin)
        v.lock()
        assertTrue(v.unlockWithPin("135790") is UnlockResult.WrongPin)
        assertEquals(UnlockResult.Opened, v.unlockWithPin("246813"))
    }

    @Test
    fun aPinLockoutNeverBlocksTheRecoveryCode() {
        val (v, code) = env.created()
        v.lock()
        v.wrong(5)
        assertTrue(v.unlockWithPin("135790") is UnlockResult.Wait)
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(code.text))
        assertEquals(0L, v.waitMs()) // a recovery open clears the wrong-PIN count
    }

    @Test
    fun wrongRecoveryCodesNeverCountTowardWipe() {
        val (v, code) = env.created()
        v.updateConfig { it.copy(wipeAfterFailures = 10) }
        v.lock()
        repeat(30) { assertEquals(UnlockResult.WrongCode, v.unlockWithRecoveryCode(RecoveryCode.generate().text)) }
        assertTrue(v.exists())
        assertEquals(0, (v.state.value as VaultState.Locked).failures)
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(code.text))
    }

    @Test
    fun aNewRecoveryCodeOrPinNeedsTheCurrentPinWhileOpen() {
        val (v, old) = env.created()
        assertTrue(v.newRecoveryCode("000001") is Vault.PinGated.Denied)
        assertTrue(v.changePin("000001", "246813", "246813") is Vault.PinChange.Denied)
        assertTrue(v.changePin(null, "246813", "246813") is Vault.PinChange.Denied)
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(old.text)) // the old code still works
        assertEquals(UnlockResult.Opened, v.also { it.lock() }.unlockWithPin("135790")) // and the old PIN
        assertEquals(Vault.PinChange.Changed, v.changePin("135790", "246813", "246813"))
    }

    @Test
    fun wrongCurrentPinsInSettingsAreThrottledLikeUnlock() {
        val (v, _) = env.created()
        repeat(5) { v.newRecoveryCode("000001") }
        val denied = v.newRecoveryCode("135790") as Vault.PinGated.Denied
        assertTrue(denied.reason is UnlockResult.Wait)
    }

    @Test
    fun confirmingTheCurrentPinChangesNothingAndCountsWrongTries() {
        val (v, _) = env.created()
        assertEquals(Vault.PinGated.Done(Unit), v.confirmPin("135790"))
        assertTrue(v.store!!.isOpen)
        repeat(5) { assertTrue(v.confirmPin("000001") is Vault.PinGated.Denied) }
        assertTrue((v.confirmPin("135790") as Vault.PinGated.Denied).reason is UnlockResult.Wait)
        env.clock.advance(AttemptThrottle.FIRST_WAIT_MS)
        assertEquals(Vault.PinGated.Done(Unit), v.confirmPin("135790"))
        v.lock()
        assertThrows(VaultLockedException::class.java) { v.confirmPin("135790") }
    }

    @Test
    fun mistypedCodesAreNotCountedAsAttempts() {
        val (v, code) = env.created()
        v.lock()
        repeat(10) { v.unlockWithRecoveryCode(code.text.replace('-', ' ').dropLast(2)) }
        assertEquals(0, (v.state.value as VaultState.Locked).failures)
    }

    @Test
    fun whenThePhonesKeyIsLostTheCodeRestoresPinUnlock() {
        val (v, code) = env.created()
        v.lock()
        env.device.lose()
        assertEquals(UnlockResult.PinUnavailable, v.unlockWithPin("135790"))
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(code.text))
        v.changePin(null, "246813", "246813")
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithPin("246813"))
    }

    @Test
    fun aKeystoreErrorAtTheFingerprintPromptIsNotACrashAndKeepsFingerprintUnlockOn() {
        val (v, _) = env.created()
        v.enableBiometric(v.biometricEnrollCipher()!!)
        v.lock()
        for (error in listOf(java.security.ProviderException("keystore daemon"), java.security.InvalidKeyException("not now"), IllegalStateException("service gone"))) {
            env.bio!!.cipherFails = error
            assertEquals(BiometricStart.Unavailable, v.biometricStart())
            val locked = v.state.value as VaultState.Locked
            assertTrue(locked.biometricOn)
            assertFalse(locked.biometricInvalidated)
        }
        // The error passed: the same fingerprint opens the Vault, with nothing to turn back on.
        env.bio!!.cipherFails = null
        val prompt = v.biometricStart() as BiometricStart.Prompt
        assertEquals(UnlockResult.Opened, v.unlockWithBiometric(prompt.cipher))
    }

    @Test
    fun biometricUnlockAndWhatHappensWhenFingerprintsChange() {
        val (v, _) = env.created()
        assertEquals(BiometricStart.Off, v.also { it.lock() }.biometricStart())
        v.unlockWithPin("135790")
        v.enableBiometric(v.biometricEnrollCipher()!!)
        v.lock()
        assertTrue((v.state.value as VaultState.Locked).biometricOn)
        val prompt = v.biometricStart() as BiometricStart.Prompt
        assertEquals(UnlockResult.Opened, v.unlockWithBiometric(prompt.cipher))
        v.lock()

        env.bio!!.invalidated = true // a new fingerprint was enrolled
        assertEquals(BiometricStart.Invalidated, v.biometricStart())
        val locked = v.state.value as VaultState.Locked
        assertFalse(locked.biometricOn)
        assertTrue(locked.biometricInvalidated)
        assertEquals(UnlockResult.Opened, v.unlockWithPin("135790")) // the PIN still works
        assertTrue((v.state.value as VaultState.Open).biometricInvalidated)
        v.enableBiometric(v.biometricEnrollCipher()!!)
        assertFalse((v.state.value as VaultState.Open).biometricInvalidated)
    }

    @Test
    fun withoutAnEnrolledBiometricThereIsNoEnrollCipher() {
        val (v, _) = env.created()
        env.bio!!.enrolled = false
        assertNull(v.biometricEnrollCipher())
    }

    @Test
    fun deleteVaultRemovesKeysFirstAndThenEveryFile() {
        val (v, code) = env.created()
        assertTrue(v.deleteVault("000001") is Vault.PinGated.Denied)
        assertTrue(v.exists())
        assertEquals(Vault.PinGated.Done(Unit), v.deleteVault("135790"))
        assertEquals(VaultState.NotSetUp, v.state.value)
        assertTrue(v.dir.list()!!.isEmpty())
        assertEquals(UnlockResult.NotSetUp, v.unlockWithPin("135790"))
        assertEquals(UnlockResult.NotSetUp, v.unlockWithRecoveryCode(code.text))
        assertTrue(v.beginSetup("246813", "246813") is SetupStart.Ready) // a new vault can be made
    }

    @Test
    fun leavingTheAppLocksAtOnceByDefault() {
        val (v, _) = env.created()
        assertEquals(0, v.config.value.lockAfterSec)
        v.onAppBackground()
        assertTrue(v.state.value is VaultState.Locked)
    }

    @Test
    fun withALockDelayTheVaultLocksOnlyAfterIt() {
        val (v, _) = env.created()
        v.updateConfig { it.copy(lockAfterSec = 30) }
        v.onAppBackground()
        env.clock.advance(10_000)
        v.onAppForeground()
        assertTrue(v.state.value is VaultState.Open)
        v.onAppBackground()
        env.clock.advance(30_000)
        v.onAppForeground()
        assertTrue(v.state.value is VaultState.Locked)
        assertEquals(30, env.vault().config.value.lockAfterSec) // saved in the vault folder
    }

    @Test
    fun aPickerLeftOpenPastTheGraceDoesNotKeepTheVaultOpenLater() {
        val (v, _) = env.created()
        v.holdAutoLock() // "Choose where to save"; the picker's result never comes back
        v.onAppBackground()
        assertTrue(v.state.value is VaultState.Open)
        env.clock.advance(AutoLock.HOLD_GRACE_MS + 1_000)
        v.onAppForeground()
        assertTrue(v.state.value is VaultState.Locked)
        assertEquals(UnlockResult.Opened, v.unlockWithPin("135790"))
        v.onAppBackground()
        assertTrue(v.state.value is VaultState.Locked) // locks at once again
    }

    @Test
    fun exportAndFileImportOnALockedVaultReturnAResultInsteadOfThrowing() {
        val (v, code) = env.created()
        v.lock()
        val out = java.io.ByteArrayOutputStream()
        assertEquals(ExportOutcome.Failed("locked"), v.exportTo({ out }, { java.io.ByteArrayInputStream(out.toByteArray()) }))
        assertEquals(FileImportResult.Stopped(0), v.importFile({ java.io.ByteArrayInputStream(ByteArray(0)) }, ExportSecret.Recovery(code)))
    }

    private val keysFile get() = File(env.dir, "vault/keys.json")

    @Test
    fun aDamagedKeyFileIsAStateNotACrash() {
        val (v, code) = env.created()
        v.lock()
        keysFile.writeText("{\"format\":1,\"vaultId\":") // cut short
        val again = env.vault() // the next start of the app: this used to throw from the constructor
        assertEquals(VaultState.Damaged, again.state.value)
        assertEquals(UnlockResult.Damaged, again.unlockWithPin("135790"))
        assertEquals(UnlockResult.Damaged, again.unlockWithRecoveryCode(code.text))
        assertEquals(BiometricStart.Off, again.biometricStart())
        assertTrue(again.exists())
    }

    @Test
    fun damageFoundAtUnlockMovesToTheDamagedState() {
        val (v, _) = env.created()
        v.lock()
        keysFile.writeText("not json")
        assertEquals(UnlockResult.Damaged, v.unlockWithPin("135790"))
        assertEquals(VaultState.Damaged, v.state.value)
    }

    @Test
    fun damageFoundWhileOpenRefusesPinActionsInsteadOfThrowing() {
        val (v, _) = env.created()
        keysFile.writeText("not json")
        assertEquals(Vault.PinGated.Denied(UnlockResult.Damaged), v.confirmPin("135790"))
        assertEquals(Vault.PinChange.Denied(UnlockResult.Damaged), v.changePin("135790", "246813", "246813"))
        assertEquals(Vault.PinGated.Denied(UnlockResult.Damaged), v.deleteVault("135790"))
        assertTrue(v.state.value is VaultState.Open) // what is open stays usable until it locks
        v.lock()
        assertEquals(VaultState.Damaged, v.state.value)
    }

    @Test
    fun aKeyFileAskingForHugeKeyDerivationCostIsDamaged() {
        val (v, _) = env.created()
        v.lock()
        keysFile.writeText(keysFile.readText().replace(Regex("\"m\":\\d+"), "\"m\":2000000000"))
        assertEquals(VaultState.Damaged, env.vault().state.value)
    }

    @Test
    fun startingOverReplacesADamagedVaultAndItsExportFileStillOpens() {
        val (v, code) = env.created()
        val lib = FakeLibrary()
        assertEquals(1, kotlinx.coroutines.runBlocking { v.importer(lib, lib) { Long.MAX_VALUE }.start(listOf(lib.add(1, bytesOf(4_000, 1)))) }.moved)
        val out = java.io.ByteArrayOutputStream()
        assertTrue(v.exportTo({ out }, { java.io.ByteArrayInputStream(out.toByteArray()) }) is ExportOutcome.Saved)
        v.lock()
        keysFile.writeBytes(ByteArray(40))
        val again = env.vault()
        assertTrue(again.discardDamaged())
        assertEquals(VaultState.NotSetUp, again.state.value)
        assertTrue(File(env.dir, "vault").list().orEmpty().isEmpty())
        val draft = (again.beginSetup("246813", "246813") as SetupStart.Ready).draft
        assertTrue(again.finishSetup(draft, draft.recoveryCode.lastFour))
        // The old recovery code opens the old export file in the new vault.
        assertEquals(FileImportResult.Imported(1, 0), again.importFile({ java.io.ByteArrayInputStream(out.toByteArray()) }, ExportSecret.Recovery(code)))
    }

    @Test
    fun aKeyFileThatReadsAgainLeavesTheDamagedPage() {
        val (v, _) = env.created()
        v.lock()
        val good = keysFile.readText()
        keysFile.writeText("not json")
        assertEquals(UnlockResult.Damaged, v.unlockWithPin("135790"))
        keysFile.writeText(good) // the read failure was passing
        assertFalse(v.discardDamaged())
        assertTrue(v.state.value is VaultState.Locked)
    }

    @Test
    fun startingOverIsRefusedForAVaultThatIsNotDamaged() {
        val (v, _) = env.created()
        v.lock()
        assertFalse(v.discardDamaged())
        assertTrue(v.state.value is VaultState.Locked)
        assertEquals(UnlockResult.Opened, v.unlockWithPin("135790"))
    }

    @Test
    fun lockingDropsHoldsTakenBeforeIt() {
        val (v, _) = env.created()
        v.holdAutoLock()
        v.lock() // "Lock now" while a picker hold was open
        assertEquals(UnlockResult.Opened, v.unlockWithPin("135790"))
        v.onAppBackground()
        assertTrue(v.state.value is VaultState.Locked)
    }

    @Test
    fun withAFullDiskEveryPinTryIsRefusedAndNoTryIsCounted() {
        val (v, _) = env.created()
        v.lock()
        env.durability.failSync = { true } // attempts.json cannot be written
        env.durability.failMessage = "write failed: ENOSPC (No space left on device)"
        repeat(10) { assertEquals(UnlockResult.NotRecorded(outOfSpace = true), v.unlockWithPin("000001")) } // no free tries, and no wipe either way
        assertEquals(UnlockResult.NotRecorded(outOfSpace = true), v.unlockWithPin("135790")) // even the right PIN: it could not be counted first
        assertEquals(0, (v.state.value as VaultState.Locked).failures)
        env.durability.failSync = null
        assertEquals(UnlockResult.Opened, v.unlockWithPin("135790"))
    }

    @Test
    fun withEraseOnAFullDiskRefusesTheTenthWrongPinInsteadOfErasingAndTheSameTryErasesOnceThereIsRoom() {
        val (v, _) = env.created()
        v.nineWrongTriesWithEraseOn() // erase after 10 wrong PINs is on and the count stands at nine
        env.clock.advance(AttemptThrottle.MAX_WAIT_MS)
        env.durability.failSync = { true } // the disk is full: the tenth try cannot be counted
        env.durability.failMessage = "write failed: ENOSPC (No space left on device)"
        repeat(3) { assertEquals(UnlockResult.NotRecorded(outOfSpace = true), v.unlockWithPin("000001")) } // refused, so not counted and not erased
        assertTrue(v.exists())
        assertEquals(9, (v.state.value as VaultState.Locked).failures)
        env.durability.failSync = null
        assertEquals(UnlockResult.Wiped, v.unlockWithPin("000001")) // with room the very same try is counted, and it is the tenth
        assertEquals(VaultState.NotSetUp, v.state.value)
        assertFalse(v.exists())
    }

    @Test
    fun aPinTryThatCannotBeRecordedForAnotherReasonIsRefusedWithItsOwnWords() {
        val (v, _) = env.created()
        v.lock()
        env.durability.failSync = { true } // an I/O error
        assertEquals(UnlockResult.NotRecorded(outOfSpace = false), v.unlockWithPin("135790"))
        env.durability.failSync = null
        assertEquals(UnlockResult.Opened, v.unlockWithPin("135790"))
    }

    @Test
    fun withAFullDiskTheSettingsPinChecksAreRefusedToo() {
        val (v, _) = env.created()
        env.durability.failSync = { true }
        env.durability.failMessage = "write failed: ENOSPC (No space left on device)"
        assertEquals(Vault.PinGated.Denied(UnlockResult.NotRecorded(outOfSpace = true)), v.confirmPin("135790"))
        assertEquals(Vault.PinGated.Denied(UnlockResult.NotRecorded(outOfSpace = true)), v.newRecoveryCode("135790"))
        env.durability.failSync = null
        assertEquals(Vault.PinGated.Done(Unit), v.confirmPin("135790"))
    }

    @Test
    fun aStaleIndexOnAFullDiskDoesNotStopTheRecoveryCodeFromOpeningTheVault() {
        val (v, code) = env.created()
        val lib = FakeLibrary()
        kotlinx.coroutines.runBlocking { v.importer(lib, lib) { Long.MAX_VALUE }.start(listOf(lib.add(7, bytesOf(1_000, 7)))) }
        v.lock()
        File(env.dir, "vault/index.bin").delete()
        env.durability.failSync = { true }
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(code.text)) // the rebuilt index cannot be written: it must not crash
        assertEquals(listOf("IMG_7.jpg"), v.store!!.items.value.map { it.name })
        env.durability.failSync = null
    }

    @Test
    fun aNewPinThatCannotBeWrittenAfterARecoveryOpenIsRefusedNotACrashAndRetries() {
        val (v, code) = env.created()
        v.lock()
        env.durability.failSync = { true }
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(code.text))
        val before = keysHash()
        assertEquals(Vault.PinChange.NotSaved(outOfSpace = false), v.changePin(null, "246813", "246813"))
        env.durability.failMessage = "write failed: ENOSPC (No space left on device)"
        assertEquals(Vault.PinChange.NotSaved(outOfSpace = true), v.changePin(null, "246813", "246813")) // the page says to free up space
        assertEquals(before, keysHash())
        assertTrue((v.state.value as VaultState.Open).mustChangePin) // still asked for a new PIN
        env.durability.failSync = null
        assertEquals(Vault.PinChange.Changed, v.changePin(null, "246813", "246813"))
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithPin("246813"))
    }

    /** The phone's key, which can be told to fail when the PIN wrapper is sealed again. */
    private class FlakyDeviceKey(private val real: DeviceKey) : DeviceKey by real {
        var failSeal: (() -> Throwable)? = null

        override fun seal(plain: ByteArray, ad: ByteArray): ByteArray {
            failSeal?.let { throw it() }
            return real.seal(plain, ad)
        }
    }

    @Test
    fun aKeystoreThatCannotSealTheNewPinIsRefusedNotACrashAndNoFileWasWritten() {
        val flaky = FlakyDeviceKey(env.device)
        val v = Vault(File(env.dir, "vault"), VaultPlatform(flaky, env.bio, Argon2id, TEST_KDF_PARAMS, env.clock, env.durability))
        val draft = (v.beginSetup("135790", "135790") as SetupStart.Ready).draft
        assertTrue(v.finishSetup(draft, draft.recoveryCode.lastFour))
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(draft.recoveryCode.text))
        val before = keysHash()
        for (failure in listOf<() -> Throwable>({ ProviderException("could not generate the device key") }, { KeyUnavailableException("device key missing") }, { java.security.GeneralSecurityException("keystore") })) {
            flaky.failSeal = failure
            assertEquals(Vault.PinChange.NotSaved(outOfSpace = false), v.changePin(null, "246813", "246813"))
            assertEquals(before, keysHash())
        }
        flaky.failSeal = null
        assertEquals(Vault.PinChange.Changed, v.changePin(null, "246813", "246813"))
    }

    @Test
    fun withAFullDiskTheRecoveryCodeStillOpensTheVault() {
        val (v, code) = env.created()
        v.lock()
        env.durability.failSync = { true }
        env.durability.failMessage = "write failed: ENOSPC (No space left on device)"
        assertEquals(UnlockResult.NotRecorded(outOfSpace = true), v.unlockWithPin("135790"))
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(code.text)) // not throttled, so nothing to write first
        assertTrue((v.state.value as VaultState.Open).mustChangePin)
        env.durability.failSync = null
    }

    private fun keysHash() = File(env.dir, "vault/keys.json").inputStream().use { sha256Hex(it) }

    private fun Vault.draft(pin: String = "135790") = (newRecoveryCode(pin) as Vault.PinGated.Done).value

    @Test
    fun aNewRecoveryCodeReplacesTheOldOneOnceConfirmed() {
        val (v, old) = env.created()
        val draft = v.draft()
        assertTrue(v.confirmRecoveryCode(draft, draft.code.lastFour))
        v.lock()
        assertEquals(UnlockResult.WrongCode, v.unlockWithRecoveryCode(old.text))
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(draft.code.text))
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithPin("135790"))
    }

    @Test
    fun theOldCodeAndThePinKeepWorkingUntilTheNewCodeIsConfirmed() {
        val (v, old) = env.created()
        val before = keysHash()
        val draft = v.draft()
        assertEquals(before, keysHash()) // making the code writes no key file
        assertEquals(Vault.PinGated.Done(Unit), v.confirmPin("135790"))
        v.lock()
        assertEquals(UnlockResult.WrongCode, v.unlockWithRecoveryCode(draft.code.text)) // not active yet
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(old.text))
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithPin("135790"))
        assertEquals(before, keysHash())
    }

    @Test
    fun leavingThePageBeforeConfirmingLeavesTheKeyFileBytesIdentical() {
        val (v, old) = env.created()
        val file = File(env.dir, "vault/keys.json")
        val bytes = file.readBytes()
        v.draft() // shown, then the page is left (Home, rotation, auto-lock): the draft is dropped
        v.lock()
        assertEquals(bytes.toList(), file.readBytes().toList())
        assertFalse(File(env.dir, "vault/keys.json.tmp").exists())
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(old.text))
    }

    @Test
    fun aWrongLastFourLeavesTheKeyFileAlone() {
        val (v, old) = env.created()
        val draft = v.draft()
        val before = keysHash()
        val wrong = if (draft.code.lastFour == "0000") "1111" else "0000"
        assertFalse(v.confirmRecoveryCode(draft, wrong))
        assertEquals(before, keysHash())
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(old.text))
    }

    @Test
    fun aFailedWriteKeepsTheOldWrapperAndCanBeTriedAgain() {
        val (v, old) = env.created()
        val draft = v.draft()
        val before = keysHash()
        env.durability.failSync = { true }
        assertFalse(v.confirmRecoveryCode(draft, draft.code.lastFour))
        env.durability.failSync = null
        assertEquals(before, keysHash())
        assertEquals(Vault.PinGated.Done(Unit), v.confirmPin("135790"))
        assertTrue(v.confirmRecoveryCode(draft, draft.code.lastFour)) // the disk freed up: same draft, same code
        v.lock()
        assertEquals(UnlockResult.WrongCode, v.unlockWithRecoveryCode(old.text))
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(draft.code.text))
    }

    @Test
    fun afterAFailedWriteTheOldCodeAndThePinStillOpenTheVault() {
        val (v, old) = env.created()
        val draft = v.draft()
        env.durability.failSync = { true }
        assertFalse(v.confirmRecoveryCode(draft, draft.code.lastFour))
        env.durability.failSync = null
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(old.text))
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithPin("135790"))
    }

    @Test
    fun aSecondConfirmOfTheSameCodeIsHarmlessAndDoesNotWriteAgain() {
        val (v, _) = env.created()
        val draft = v.draft()
        assertTrue(v.confirmRecoveryCode(draft, draft.code.lastFour))
        val written = keysHash()
        env.durability.failSync = { true } // a second write would fail: it must not try
        assertTrue(v.confirmRecoveryCode(draft, draft.code.lastFour))
        env.durability.failSync = null
        assertEquals(written, keysHash())
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(draft.code.text))
    }

    @Test
    fun aLockBetweenTheTwoStepsDropsTheNewCode() {
        val (v, old) = env.created()
        val draft = v.draft()
        val before = keysHash()
        v.lock()
        assertFalse(v.confirmRecoveryCode(draft, draft.code.lastFour)) // locked
        assertEquals(UnlockResult.Opened, v.unlockWithPin("135790"))
        assertFalse(v.confirmRecoveryCode(draft, draft.code.lastFour)) // unlocked again: still a new session
        assertEquals(before, keysHash())
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(old.text))
    }

    @Test
    fun theNewCodeKeepsAPinOrFingerprintChangedAfterItWasMade() {
        val (v, _) = env.created()
        val draft = v.draft()
        assertEquals(Vault.PinChange.Changed, v.changePin("135790", "246813", "246813"))
        assertTrue(v.confirmRecoveryCode(draft, draft.code.lastFour))
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithPin("246813")) // the newer PIN wrapper was not written back
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(draft.code.text))
    }

    @Test
    fun theDraftNeverPrintsTheCode() {
        val (v, _) = env.created()
        val draft = v.draft()
        assertEquals("RecoveryDraft(hidden)", draft.toString()) // a plain class would print Class@hash: pinned so the override cannot go
        assertEquals("PendingRecovery(hidden)", draft.pending.toString())
        for (group in draft.code.groups) assertFalse(draft.toString().contains(group) || draft.pending.toString().contains(group))
    }

    private val noteFile get() = File(env.dir, "vault/code.note")

    @Test
    fun aShownNewCodeLeavesANoteThatLastsUntilItIsClearedEvenAfterTheAppIsKilled() {
        val (v, _) = env.created()
        assertNull(v.pendingCodeNote())
        v.draft()
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithPin("135790"))
        assertEquals(Vault.CodeNote.Unsaved, v.pendingCodeNote())
        assertEquals(Vault.CodeNote.Unsaved, v.pendingCodeNote()) // reading it does not use it up: a lock before it shows keeps it
        val restarted = env.vault() // the process died with the page open: a new Vault object reads the same folder
        assertEquals(UnlockResult.Opened, restarted.unlockWithPin("135790"))
        assertEquals(Vault.CodeNote.Unsaved, restarted.pendingCodeNote())
        restarted.clearCodeNote(Vault.CodeNote.Unsaved)
        assertNull(restarted.pendingCodeNote())
        assertNull(env.vault().pendingCodeNote())
    }

    @Test
    fun theNoteHoldsOneWordAndNeverTheCode() {
        val (v, _) = env.created()
        val draft = v.draft()
        val text = noteFile.readText()
        assertEquals("unsaved", text)
        assertFalse(draft.code.groups.any { text.contains(it) })
        assertTrue(v.confirmRecoveryCode(draft, draft.code.lastFour))
        assertEquals("saved", noteFile.readText())
    }

    @Test
    fun aSavedNewCodeLeavesASavedNoteUntilTheMessageWasShown() {
        val (v, _) = env.created()
        val draft = v.draft()
        assertTrue(v.confirmRecoveryCode(draft, draft.code.lastFour))
        v.lock() // the lock landed before the page said "New recovery code is ready"
        val restarted = env.vault()
        assertEquals(UnlockResult.Opened, restarted.unlockWithPin("135790"))
        assertEquals(Vault.CodeNote.Saved, restarted.pendingCodeNote())
        restarted.clearCodeNote(Vault.CodeNote.Unsaved) // another kind of note was shown: this one still waits
        assertEquals(Vault.CodeNote.Saved, restarted.pendingCodeNote())
        restarted.clearCodeNote(Vault.CodeNote.Saved)
        assertNull(restarted.pendingCodeNote())
    }

    @Test
    fun leavingOnPurposeLeavesNoNoteAndLeavesASavedOneAlone() {
        val (v, _) = env.created()
        v.draft()
        v.dropRecoveryDraft() // the Leave button
        assertNull(v.pendingCodeNote())
        v.lock()
        assertNull(env.vault().pendingCodeNote())
        val saved = v.apply { unlockWithPin("135790") }.draft()
        assertTrue(v.confirmRecoveryCode(saved, saved.code.lastFour))
        v.dropRecoveryDraft() // a stale call after the commit must not hide that the old code stopped working
        assertEquals(Vault.CodeNote.Saved, v.pendingCodeNote())
    }

    @Test
    fun aFailedWriteKeepsTheNoteForALockThatFollows() {
        val (v, _) = env.created()
        val draft = v.draft()
        env.durability.failSync = { true }
        assertFalse(v.confirmRecoveryCode(draft, draft.code.lastFour))
        env.durability.failSync = null
        v.lock()
        assertEquals(Vault.CodeNote.Unsaved, env.vault().pendingCodeNote())
    }

    @Test
    fun aNoteThatCannotBeWrittenNeverFailsTheCommitAndNeverLeavesTheOldNote() {
        val (v, _) = env.created()
        val draft = v.draft()
        var syncs = 0
        env.durability.failSync = { ++syncs == 2 } // 1 = the key file, 2 = the note
        assertTrue(v.confirmRecoveryCode(draft, draft.code.lastFour))
        env.durability.failSync = null
        // "not saved" would be wrong now: the old code no longer works. No note is better than that one.
        assertNull(v.pendingCodeNote())
        v.lock()
        assertEquals(UnlockResult.Opened, v.unlockWithRecoveryCode(draft.code.text))
    }

    @Test
    fun aNoteWithOtherWordsIsIgnored() {
        val (v, _) = env.created()
        noteFile.writeText("something else")
        assertNull(v.pendingCodeNote())
    }

    @Test
    fun deletingTheVaultForgetsANote() {
        val (v, _) = env.created()
        v.draft()
        v.lock()
        v.unlockWithPin("135790")
        assertEquals(Vault.PinGated.Done(Unit), v.deleteVault("135790"))
        assertNull(v.pendingCodeNote())
        assertFalse(noteFile.exists())
    }

    @Test
    fun itemsReloadAfterUnlock() {
        val (v, _) = env.created()
        val lib = FakeLibrary()
        kotlinx.coroutines.runBlocking { v.importer(lib, lib) { Long.MAX_VALUE }.start(listOf(lib.add(7, bytesOf(1_000, 7)))) }
        v.lock()
        v.unlockWithPin("135790")
        assertEquals(listOf("IMG_7.jpg"), v.store!!.items.value.map { it.name })
    }
}
