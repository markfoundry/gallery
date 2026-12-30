package com.markfoundry.gallery.vault

import com.markfoundry.gallery.SourceScan
import java.security.GeneralSecurityException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * G13: sealing under an alias that is already in the Keystore never makes a new key. A new key under the same alias replaces the old one and
 * orphans every file sealed with it, and the cloud backup's secrets file holds the only copy of the recovery code on the phone.
 */
class DeviceKeyChoiceTest {
    /** A Keystore with one alias: [present], and what reading it gives ([stored], null while it cannot be read). */
    private class FakeStore(var present: Boolean, var stored: String?) {
        var made = 0
        var reads = 0

        fun seal(): String = DeviceKeyChoice.forSealing(
            hasAlias = { present },
            read = { reads++; stored },
            make = { made++; present = true; "new key".also { stored = it } },
        )
    }

    @Test
    fun anAliasThatIsThereButReadsAsNothingFailsTheSealAndMakesNoKey() {
        val store = FakeStore(present = true, stored = null)
        assertThrows(KeyUnavailableException::class.java) { store.seal() }
        assertEquals("no key was made over the one that is there", 0, store.made)
        assertEquals(1, store.reads)
        assertTrue("the alias is still the old one", store.present)
    }

    @Test
    fun anAliasThatIsThereIsUsedAsItIs() {
        val store = FakeStore(present = true, stored = "old key")
        assertEquals("old key", store.seal())
        assertEquals(0, store.made)
    }

    @Test
    fun aKeyIsMadeOnlyWhenTheAliasIsNotThereAndOnlyOnce() {
        val store = FakeStore(present = false, stored = null)
        assertEquals("new key", store.seal())
        assertEquals("new key", store.seal())
        assertEquals(1, store.made)
        assertEquals("the made key is not read first", 1, store.reads)
    }

    @Test
    fun aKeystoreThatThrowsOnReadOrOnTheAliasCheckIsKeyUnavailableAndMakesNoKey() {
        var made = 0
        val onRead = assertThrows(KeyUnavailableException::class.java) {
            DeviceKeyChoice.forSealing<String>(hasAlias = { true }, read = { throw GeneralSecurityException("locked") }, make = { made++; "k" })
        }
        assertTrue(onRead.cause is GeneralSecurityException)
        assertThrows(KeyUnavailableException::class.java) {
            DeviceKeyChoice.forSealing<String>(hasAlias = { throw GeneralSecurityException("locked") }, read = { "k" }, make = { made++; "k" })
        }
        assertEquals(0, made)
    }

    @Test
    fun theKeystoreKeySealsThroughTheChoiceAndDoesNotGenerateOnAReadThatGaveNothing() {
        val text = SourceScan.code(SourceScan.appFiles().first { it.first == "vault/android/AndroidPlatform.kt" }.second)
        val seal = text.substringAfter("override fun seal(").substringBefore("override fun open(")
        assertTrue("seal asks the choice: $seal", seal.contains("DeviceKeyChoice.forSealing("))
        assertTrue("and gives it the Keystore's alias check", seal.contains("containsAlias(alias)"))
        assertFalse("a read of nothing is never answered with a new key: $seal", Regex("""getKey\([^)]*\)\s+as\?\s+SecretKey\s*\?:\s*generate""").containsMatchIn(seal))
    }
}
