package com.markfoundry.gallery.ui.vault

import com.markfoundry.gallery.vault.Argon2id
import com.markfoundry.gallery.vault.DeviceKey
import com.markfoundry.gallery.vault.SetupStart
import com.markfoundry.gallery.vault.TEST_KDF_PARAMS
import com.markfoundry.gallery.vault.TestEnv
import com.markfoundry.gallery.vault.Vault
import com.markfoundry.gallery.vault.VaultController
import com.markfoundry.gallery.vault.VaultPlatform
import com.markfoundry.gallery.vault.VaultState
import com.markfoundry.gallery.vault.created
import java.io.File
import java.io.IOException
import java.security.ProviderException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The button behind "Create Vault" and the new recovery code's "Done": one write at a time, and a failure is a result to
 * show, not a crash (a full disk throws IOException from the files and ProviderException from the Keystore).
 */
class OneAtATimeTest {
    private val env = TestEnv()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        scope.cancel()
        env.cleanup()
    }

    @Test
    fun aSecondCallWhileTheFirstRunsIsIgnoredAndTheButtonIsBusyOnlyMeanwhile() = runBlocking {
        val one = OneAtATime()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async(Dispatchers.Default) { one.run { started.complete(Unit); release.await(); "done" } }
        started.await()
        assertTrue(one.busy)
        assertNull(one.run { "second" }) // ignored: its block never ran
        release.complete(Unit)
        assertEquals("done", first.await()!!.getOrThrow())
        assertFalse(one.busy)
        assertEquals("again", one.run { "again" }!!.getOrThrow())
    }

    @Test
    fun aFullDiskFailureOfEitherKindComesBackAsAResultAndFreesTheButton() = runBlocking {
        val one = OneAtATime()
        assertTrue(one.run { throw IOException("No space left on device") }!!.isFailure)
        assertFalse(one.busy)
        assertTrue(one.run { throw ProviderException("keystore could not write") }!!.isFailure)
        assertFalse(one.busy)
    }

    @Test
    fun aCancellationIsNotSwallowedAndFreesTheButton() {
        val one = OneAtATime()
        assertThrows(CancellationException::class.java) { runBlocking { one.run { throw CancellationException("screen left") } } }
        assertFalse(one.busy)
    }

    private fun newDraft(v: Vault) = (v.beginSetup("135790", "135790") as SetupStart.Ready).draft

    @Test
    fun createVaultAfterAKeystoreFailureOnAFullDiskShowsAFailureAndTheRetryCompletes() = runBlocking {
        var failures = 1
        val flaky = object : DeviceKey by env.device {
            override fun seal(plain: ByteArray, ad: ByteArray): ByteArray {
                if (failures-- > 0) throw ProviderException("could not generate the device key")
                return env.device.seal(plain, ad)
            }
        }
        val vault = Vault(File(env.dir, "vault"), VaultPlatform(flaky, env.bio, Argon2id, TEST_KDF_PARAMS, env.clock, env.durability))
        val controller = VaultController(vault, scope)
        val draft = newDraft(vault)
        val one = OneAtATime()
        val first = one.run { controller.finishSetup(draft, draft.recoveryCode.lastFour) }
        assertNotNull(first)
        assertTrue(first!!.isFailure) // the screen says "Could not create the Vault"
        assertFalse(vault.exists() && vault.state.value is VaultState.Open)
        assertEquals(true, one.run { controller.finishSetup(draft, draft.recoveryCode.lastFour) }!!.getOrThrow())
        assertTrue(vault.state.value is VaultState.Open)
    }

    @Test
    fun createVaultAfterAFailedFileWriteShowsAFailureAndTheRetryCompletes() = runBlocking {
        val vault = Vault(File(env.dir, "vault"), env.platform)
        val controller = VaultController(vault, scope)
        val draft = newDraft(vault)
        val one = OneAtATime()
        env.durability.failSync = { true }
        assertTrue(one.run { controller.finishSetup(draft, draft.recoveryCode.lastFour) }!!.isFailure)
        env.durability.failSync = null
        assertEquals(true, one.run { controller.finishSetup(draft, draft.recoveryCode.lastFour) }!!.getOrThrow())
        assertTrue(vault.state.value is VaultState.Open)
    }

    @Test
    fun newCodeDoneAfterAFailedWriteShowsTheFailureThenSavesAndTheSavedNoteIsClearedOnlyOnceTold() = runBlocking {
        val (vault, _) = env.created()
        val controller = VaultController(vault, scope)
        val draft = (controller.newRecoveryCode("135790") as Vault.PinGated.Done).value
        assertEquals(Vault.CodeNote.Unsaved, controller.pendingCodeNote())
        val one = OneAtATime()
        env.durability.failSync = { true }
        assertEquals(false, one.run { controller.confirmRecoveryCode(draft, draft.code.lastFour) }!!.getOrThrow()) // "Could not save the new code"
        assertEquals(Vault.CodeNote.Unsaved, controller.pendingCodeNote()) // the old code still works: the note says so
        env.durability.failSync = null
        assertEquals(true, one.run { controller.confirmRecoveryCode(draft, draft.code.lastFour) }!!.getOrThrow())
        assertEquals(Vault.CodeNote.Saved, controller.pendingCodeNote()) // kept until the message was shown
        controller.clearCodeNote(Vault.CodeNote.Saved)
        assertNull(controller.pendingCodeNote())
    }
}
