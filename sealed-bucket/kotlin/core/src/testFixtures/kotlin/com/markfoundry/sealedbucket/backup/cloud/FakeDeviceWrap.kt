package com.markfoundry.sealedbucket.backup.cloud

import java.security.GeneralSecurityException

/**
 * Stands in for the host's device key ([SecretWrap]): the same cipher flow, no Keystore. Its key is made on the first seal; [lose] is a
 * keystore that was reset, so whatever it sealed no longer opens. The vault keeps its own fake for its own device key.
 */
class FakeDeviceWrap : SecretWrap {
    private var key: ByteArray? = null

    override fun seal(plain: ByteArray, ad: ByteArray): ByteArray {
        val k = key ?: Rng.bytes(32).also { key = it }
        return Gcm.seal(k, plain, ad)
    }

    override fun open(sealed: ByteArray, ad: ByteArray): ByteArray {
        val k = key ?: throw GeneralSecurityException("gone")
        return Gcm.open(k, sealed, ad)
    }

    fun lose() {
        key = null
    }
}
