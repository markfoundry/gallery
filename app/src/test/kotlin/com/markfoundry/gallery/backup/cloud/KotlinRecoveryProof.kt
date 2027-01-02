package com.markfoundry.gallery.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.engine.CodeVerdict
import java.security.MessageDigest

/** The Kotlin check the app shipped before the engine's, kept as the oracle the engine's is held against. */
internal object KotlinRecoveryProof {
    fun accepts(code: CloudCode, typed: String): Boolean {
        val groups = code.groups
        val want = groups.joinToString("").toByteArray(Charsets.UTF_8)
        val tail = groups.last().toByteArray(Charsets.UTF_8)
        val got = CloudCode.normalize(typed).toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(got, tail) or MessageDigest.isEqual(got, want)
    }

    /** A key file Kotlin does not open reads as no code; the engine says it did not open ([CodeVerdict.UNREADABLE]). */
    fun check(store: CloudSecrets, typed: String, place: String): CodeVerdict {
        val saved = store.load() ?: return CodeVerdict.NO_CODE
        if (saved.targetId.isNotEmpty() && saved.targetId != place) return CodeVerdict.NO_CODE
        return if (accepts(saved.code, typed)) CodeVerdict.RIGHT else CodeVerdict.WRONG
    }
}
