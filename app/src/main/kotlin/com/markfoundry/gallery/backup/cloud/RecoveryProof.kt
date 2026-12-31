package com.markfoundry.gallery.backup.cloud

import android.content.Context
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import java.security.MessageDigest

/**
 * Whether what the user typed shows they hold a copy of the recovery code: its last four characters, or all of it (typed or pasted, in any case, with or
 * without the dashes). Both comparisons are made on byte arrays in constant time (`MessageDigest.isEqual`) and both always run, so the time says nothing about
 * how much of a guess was right. The arrays are zeroed when done; the typed text is a String, which cannot be.
 */
internal object RecoveryProof {
    fun accepts(code: CloudCode, typed: String): Boolean {
        val groups = code.groups
        val want = groups.joinToString("").toByteArray(Charsets.UTF_8)
        val tail = groups.last().toByteArray(Charsets.UTF_8)
        val got = CloudCode.normalize(typed).toByteArray(Charsets.UTF_8)
        try {
            val last = MessageDigest.isEqual(got, tail)
            val whole = MessageDigest.isEqual(got, want)
            return last or whole
        } finally {
            want.fill(0)
            tail.fill(0)
            got.fill(0)
        }
    }
}

/**
 * The only ways a screen opens the sealed recovery code: to check a typed copy ([check]) or to show it ([read]). Read at that moment, never kept, logged or written;
 * the master key that comes with it is zeroed at once. Both read the file: off the main thread.
 */
internal object SavedCode {
    sealed interface Verdict {
        data object Right : Verdict
        data object Wrong : Verdict

        /** No code on this phone to compare with: no file, a Keystore key that is gone, or keys that are another destination's. */
        data object NoCode : Verdict
    }

    /**
     * [place] is the destination the page is for ([com.markfoundry.gallery.domain.CloudConfig.target]): keys made for another one are not what the page is about.
     * A file an earlier build wrote names no destination at all, and its code is checked all the same: the check proves a copy and opens nothing.
     */
    fun check(store: CloudSecrets, typed: String, place: String): Verdict {
        val saved = store.load() ?: return Verdict.NoCode
        try {
            if (saved.targetId.isNotEmpty() && saved.targetId != place) return Verdict.NoCode
            return if (RecoveryProof.accepts(saved.code, typed)) Verdict.Right else Verdict.Wrong
        } finally {
            saved.master.fill(0)
            saved.code.wipe()
        }
    }

    fun check(context: Context, typed: String, place: String): Verdict = check(CloudStores.secrets(context), typed, place)

    /** The code, to be shown: null when this phone has none (or its key is gone). The caller wipes it when its screen goes. */
    fun read(context: Context): CloudCode? {
        val saved = CloudStores.secrets(context).load() ?: return null
        saved.master.fill(0)
        return saved.code
    }
}
