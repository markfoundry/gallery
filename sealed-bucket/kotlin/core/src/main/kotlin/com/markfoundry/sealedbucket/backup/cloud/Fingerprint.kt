package com.markfoundry.sealedbucket.backup.cloud

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** The size and SHA-256 of some bytes: how a replace tells the original, its backup and the new file apart. */
data class Fingerprint(val size: Long, val sha256: String) {
    companion object {
        fun of(file: File): Fingerprint = file.inputStream().use(::of)

        /** The fingerprint of what [input] holds; [each] sees every chunk on the way (the first n bytes of the buffer), for a second look in the same pass. */
        fun of(input: InputStream, each: ((ByteArray, Int) -> Unit)? = null): Fingerprint {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(256 * 1024)
            var size = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                digest.update(buf, 0, n)
                each?.invoke(buf, n)
                size += n
            }
            return Fingerprint(size, digest.digest().joinToString("") { "%02x".format(it) })
        }
    }
}
