package com.markfoundry.sealedbucket.backup.cloud

import java.security.GeneralSecurityException

/**
 * The host's device key, which seals the secrets files at rest ([CloudSecrets], the share site): on the phone an Android Keystore key that
 * needs no user authentication, so a background run can open it. [ad] is the authenticated data of the file it seals.
 */
interface SecretWrap {
    fun seal(plain: ByteArray, ad: ByteArray): ByteArray

    /** Throws [GeneralSecurityException] when the key is gone or the bytes changed. */
    fun open(sealed: ByteArray, ad: ByteArray): ByteArray
}
