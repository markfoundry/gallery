package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.vault.FakeDeviceKey
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudSecretsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val device = FakeDeviceKey()
    private fun secrets() = CloudSecrets(File(tmp.root, "no_backup/cloud-secrets.bin"), device)

    @Test
    fun theSecretsComeBackAndNothingInTheFileIsReadable() {
        val code = CloudCode.generate()
        val master = CloudRepo.newMaster()
        secrets().save("KEYID-1234", "application-key-value", code, master, "cloud:s3.example.com/b/")
        val bytes = File(tmp.root, "no_backup/cloud-secrets.bin").readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        for (word in listOf("KEYID-1234", "application-key-value", code.groups.first(), "\"k\"")) assertFalse("$word is readable in the file", word in text)
        val back = secrets().load()!!
        assertEquals("KEYID-1234", back.keyId)
        assertEquals("application-key-value", back.secret)
        assertEquals(code.text, back.code.text)
        assertArrayEquals(master, back.master)
        assertEquals("the destination it is for is inside the sealed file", "cloud:s3.example.com/b/", back.targetId)
        assertFalse("cloud:s3.example.com" in text)
    }

    @Test
    fun aKeystoreThatFailsWithAProviderExceptionIsAnIoErrorAndLeavesTheOldFileAlone() {
        val f = File(tmp.root, "no_backup/cloud-secrets.bin")
        secrets().save("old", "old-secret", CloudCode.generate(), CloudRepo.newMaster(), "t1")
        val before = f.readBytes()
        val broken = object : com.markfoundry.gallery.vault.DeviceKey {
            override fun seal(plain: ByteArray, ad: ByteArray): ByteArray = throw java.security.ProviderException("the keystore is not available")
            override fun open(sealed: ByteArray, ad: ByteArray): ByteArray = throw java.security.ProviderException("the keystore is not available")
            override fun delete() {}
        }
        try {
            CloudSecrets(f, broken).save("new", "new-secret", CloudCode.generate(), CloudRepo.newMaster(), "t2")
            org.junit.Assert.fail("a failing keystore was not reported")
        } catch (e: java.io.IOException) {
            // reported as the error the setup knows how to word
        }
        assertArrayEquals("nothing was replaced", before, f.readBytes())
        assertNull("and a keystore that fails on opening is no secrets, not a crash", CloudSecrets(f, broken).load())
        assertEquals("old", secrets().load()!!.keyId)
    }

    @Test
    fun aPhoneWhoseKeyIsGoneOrWhoseFileChangedHasNoSecretsAndNeverCrashes() {
        secrets().save("a", "b", CloudCode.generate(), CloudRepo.newMaster(), "t")
        val f = File(tmp.root, "no_backup/cloud-secrets.bin")
        val changed = f.readBytes().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        f.writeBytes(changed)
        assertNull(secrets().load())
        secrets().save("a", "b", CloudCode.generate(), CloudRepo.newMaster(), "t")
        assertNotNull(secrets().load())
        device.lose()
        assertNull("a reset keystore cannot open the file", secrets().load())
        f.writeBytes(ByteArray(0))
        assertNull(secrets().load())
    }

    @Test
    fun noFileMeansNoSecretsAndClearRemovesTheFileAndNeverPrintsAnything() {
        assertFalse(secrets().exists())
        assertNull(secrets().load())
        val s = secrets()
        s.save("a", "b", CloudCode.generate(), CloudRepo.newMaster(), "t")
        assertTrue(s.exists())
        assertEquals("CloudSecrets.Saved(hidden)", s.load().toString())
        s.clear()
        assertFalse(s.exists())
        assertNull(s.load())
    }
}
