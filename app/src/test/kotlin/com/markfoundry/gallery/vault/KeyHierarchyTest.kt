package com.markfoundry.gallery.vault

import com.markfoundry.sealedbucket.vault.RecoveryCode
import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyHierarchyTest {
    private val env = TestEnv()
    private val file = File(env.dir, "keys.json")
    private val keys = KeyHierarchy(file, env.platform)

    @After
    fun tearDown() = env.cleanup()

    private fun VaultKeys.seal(text: String) = meta.encrypt(text.toByteArray(), Labels.index("t"))
    private fun VaultKeys.open(sealed: ByteArray) = String(meta.decrypt(sealed, Labels.index("t")))

    @Test
    fun thePinOpensTheSameDataKeys() {
        val data = VaultKeys.generate()
        keys.create(data, "135790", RecoveryCode.generate())
        val sealed = data.seal("photo")
        assertEquals("photo", keys.openWithPin("135790").open(sealed))
    }

    @Test
    fun aWrongPinIsReportedAsWrong() {
        keys.create(VaultKeys.generate(), "135790", RecoveryCode.generate())
        assertThrows(WrongSecretException::class.java) { keys.openWithPin("135791") }
    }

    @Test
    fun theRecoveryCodeOpensAndAnotherCodeDoesNot() {
        val data = VaultKeys.generate()
        val code = RecoveryCode.generate()
        keys.create(data, "135790", code)
        val sealed = data.seal("x")
        assertEquals("x", keys.openWithRecovery(code).open(sealed))
        assertThrows(WrongSecretException::class.java) { keys.openWithRecovery(RecoveryCode.generate()) }
    }

    @Test
    fun withoutThisPhonesDeviceKeyThePinCannotWorkButTheCodeStill() {
        val code = RecoveryCode.generate()
        keys.create(VaultKeys.generate(), "135790", code)
        env.device.lose()
        assertThrows(KeyUnavailableException::class.java) { keys.openWithPin("135790") }
        assertNotNull(keys.openWithRecovery(code))
    }

    @Test
    fun wrappersCannotBeMovedBetweenVaults() {
        val otherFile = File(env.dir, "other.json")
        val other = KeyHierarchy(otherFile, env.platform)
        keys.create(VaultKeys.generate(), "135790", RecoveryCode.generate())
        other.create(VaultKeys.generate(), "135790", RecoveryCode.generate())
        // Same PIN, same device key: only the vault id in the associated data differs.
        val mixed = keys.read().copy(pin = other.read().pin)
        file.writeText(mixed.toJson())
        assertThrows(KeyUnavailableException::class.java) { keys.openWithPin("135790") }
    }

    @Test
    fun changingThePinKeepsTheDataAndRetiresTheOldPin() {
        val data = VaultKeys.generate()
        keys.create(data, "135790", RecoveryCode.generate())
        val sealed = data.seal("kept")
        keys.changePin(keys.openWithPin("135790"), "246813")
        assertThrows(WrongSecretException::class.java) { keys.openWithPin("135790") }
        assertEquals("kept", keys.openWithPin("246813").open(sealed))
    }

    @Test
    fun aCrashWhileChangingThePinLeavesTheOldPinWorking() {
        val data = VaultKeys.generate()
        keys.create(data, "135790", RecoveryCode.generate())
        env.durability.failSync = { true }
        assertThrows(IOException::class.java) { keys.changePin(data, "246813") }
        env.durability.failSync = null
        assertNotNull(keys.openWithPin("135790"))
        assertThrows(WrongSecretException::class.java) { keys.openWithPin("246813") }
    }

    @Test
    fun biometricWrapperRoundTripsAndCanBeRemoved() {
        val data = VaultKeys.generate()
        keys.create(data, "135790", RecoveryCode.generate())
        assertNull(keys.biometricIv())
        keys.setBiometric(data, env.bio!!.newEncryptCipher())
        val iv = keys.biometricIv()!!
        val cipher = (env.bio.decryptCipher(iv) as BiometricCipher.Ready).cipher
        val sealed = data.seal("bio")
        assertEquals("bio", keys.openWithBiometric(cipher).open(sealed))
        keys.removeBiometric()
        assertNull(keys.biometricIv())
        assertNotNull(keys.openWithPin("135790")) // never the only wrapper
    }

    @Test
    fun aNewRecoveryCodeRetiresTheOldOneWhenCommitted() {
        val data = VaultKeys.generate()
        val old = RecoveryCode.generate()
        keys.create(data, "135790", old)
        val pending = keys.prepareRecovery(data)
        keys.commitRecovery(pending)
        assertThrows(WrongSecretException::class.java) { keys.openWithRecovery(old) }
        assertNotNull(keys.openWithRecovery(pending.code))
        assertNotNull(keys.openWithPin("135790"))
    }

    @Test
    fun preparingANewRecoveryCodeLeavesTheFileAndTheOldCodeAlone() {
        val data = VaultKeys.generate()
        val old = RecoveryCode.generate()
        keys.create(data, "135790", old)
        val bytes = file.readBytes()
        val pending = keys.prepareRecovery(data)
        assertEquals(bytes.toList(), file.readBytes().toList())
        assertNotNull(keys.openWithRecovery(old))
        assertThrows(WrongSecretException::class.java) { keys.openWithRecovery(pending.code) }
    }

    @Test
    fun aFailedCommitKeepsTheOldWrapper() {
        val data = VaultKeys.generate()
        val old = RecoveryCode.generate()
        keys.create(data, "135790", old)
        val bytes = file.readBytes()
        val pending = keys.prepareRecovery(data)
        env.durability.failSync = { true }
        assertThrows(IOException::class.java) { keys.commitRecovery(pending) }
        env.durability.failSync = null
        assertEquals(bytes.toList(), file.readBytes().toList())
        assertNotNull(keys.openWithRecovery(old))
    }

    @Test
    fun aCodeMadeForAnotherVaultIsNotWritten() {
        val data = VaultKeys.generate()
        keys.create(data, "135790", RecoveryCode.generate())
        val pending = keys.prepareRecovery(data)
        val other = TestEnv()
        try {
            val elsewhere = KeyHierarchy(File(other.dir, "keys.json"), other.platform)
            elsewhere.create(data, "135790", RecoveryCode.generate())
            val bytes = File(other.dir, "keys.json").readBytes()
            assertThrows(IOException::class.java) { elsewhere.commitRecovery(pending) }
            assertEquals(bytes.toList(), File(other.dir, "keys.json").readBytes().toList())
        } finally {
            other.cleanup()
        }
    }

    @Test
    fun destroyRemovesTheWrappersAndTheDeviceKey() {
        keys.create(VaultKeys.generate(), "135790", RecoveryCode.generate())
        keys.destroy()
        assertFalse(file.exists())
        assertThrows(KeyUnavailableException::class.java) { env.device.open(ByteArray(40), ByteArray(0)) }
    }

    @Test
    fun theKeysFileHoldsNoSecretInPlainText() {
        val code = RecoveryCode.generate()
        keys.create(VaultKeys.generate(), "135790", code)
        val text = file.readText()
        assertFalse(text.contains(code.text))
        assertFalse(text.contains(code.text.replace("-", "")))
        assertFalse(text.contains("135790"))
        val w = keys.read()
        assertEquals(16, w.pin.salt.size)
        assertEquals(16, w.recovery.salt.size)
        assertEquals(TEST_KDF_PARAMS, w.pin.params)
        assertTrue(text.contains("argon2id-v19"))
    }
}
