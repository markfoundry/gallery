package com.markfoundry.gallery.vault

import java.security.GeneralSecurityException

/**
 * Which key a seal uses (G13). A key is made only when the alias is not in the Keystore. An alias that is there but cannot be read is a key that
 * cannot be used now, never a gap to fill: a new key under the same alias replaces the old one and orphans every file sealed with it, and the
 * cloud backup's secrets file holds the only copy of the recovery code on the phone. The Android parts are passed in, so the rule runs on a JVM.
 */
internal object DeviceKeyChoice {
    fun <K : Any> forSealing(hasAlias: () -> Boolean, read: () -> K?, make: () -> K): K {
        if (!guarded(hasAlias)) return make()
        return guarded(read) ?: throw KeyUnavailableException("device key unreadable")
    }

    /** A Keystore that fails is "unavailable", the one word callers already turn into a refusal in words. */
    private fun <T> guarded(step: () -> T): T = try {
        step()
    } catch (e: KeyUnavailableException) {
        throw e
    } catch (e: GeneralSecurityException) {
        throw KeyUnavailableException("keystore unreadable", e)
    }
}
