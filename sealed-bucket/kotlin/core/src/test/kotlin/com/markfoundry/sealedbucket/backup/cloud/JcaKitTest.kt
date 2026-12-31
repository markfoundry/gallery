@file:OptIn(com.markfoundry.sealedbucket.oracle.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.oracle.diff.Oracle
import com.markfoundry.sealedbucket.oracle.diff.SealCase
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudFormat as OracleFormat

/** The fixtures' JCA pieces ([JcaKit]) are the oracle's, byte for byte: the same keys, nonces, associated data and blocks, and a reader of its objects. */
class JcaKitTest {
    private val master = ByteArray(32) { (it * 5 + 3).toByte() }
    private val id = ByteArray(32) { (it * 11).toByte() }
    private val salt = ByteArray(16) { (it + 40).toByte() }

    @Test
    fun theKeysNoncesAndAssociatedDataAreTheOracles() {
        for (kind in 1..6) {
            val header = OracleFormat.header(kind, salt)
            val fresh = JcaKit.withSalt(master, kind, id, salt)
            assertArrayEquals(header, fresh.header)
            assertArrayEquals("kind $kind", Oracle.objectKey(master, kind, id, header), fresh.key)
            assertArrayEquals(Oracle.objectKey(master, kind, id, header), JcaKit.objectKey(master, kind, id, salt))
            assertArrayEquals(OracleFormat.aad(header, id), JcaKit.aad(header, id))
        }
        for (counter in listOf(0L, 1L, 255L, 256L, 1L shl 40, Long.MAX_VALUE)) {
            for (last in listOf(false, true)) assertArrayEquals(OracleFormat.nonce(counter, last), JcaKit.nonce(counter, last))
        }
    }

    @Test
    fun aBlockIsTheOraclesAndTheReaderOpensTheOraclesObjects() {
        val header = OracleFormat.header(CloudFormat.KIND_ORIGINAL, salt)
        val json = """{"id":"x","size":3}""".toByteArray()
        assertArrayEquals(OracleFormat.sealMeta(master, id, header, json), JcaKit.sealMeta(master, id, header, json))
        val chunk = CloudFormat.chunkSize(CloudFormat.KIND_THUMB)
        for (n in listOf(0, 1, chunk - 1, chunk, chunk + 1, 2 * chunk + 5)) {
            val plain = ByteArray(n).also { Random(n.toLong()).nextBytes(it) }
            val sealed = Oracle.seal(SealCase(CloudFormat.KIND_THUMB, master, id, plain, null, salt, intArrayOf(n), "thumb"), salt)
            val key = JcaKit.objectKey(master, CloudFormat.KIND_THUMB, id, salt)
            val body = sealed.copyOfRange(CloudFormat.HEADER, sealed.size)
            assertArrayEquals("$n bytes", plain, JcaKit.Opening(body.inputStream(), key, sealed.copyOf(CloudFormat.HEADER), id, chunk).readBytes())
        }
    }
}
