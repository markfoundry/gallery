package com.markfoundry.sealedbucket.oracle.diff

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The oracle is the trunk code of 44c47874 (namespace `com.markfoundry.gallery.`) with one change, the namespace
 * `com.markfoundry.sealedbucket.oracle.`: undo it and every file is again the git blob oracle-sources.txt names.
 */
class OracleCopyTest {
    private val root = File(System.getProperty("oracle.root") ?: ".")

    private fun blobId(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").apply { update("blob ${bytes.size}\u0000".toByteArray()); update(bytes) }.digest().joinToString("") { "%02x".format(it) }

    @Test
    fun everyOracleFileIsTheTrunkFileWithOnlyTheNamespaceChanged() {
        val listed = File(root, "oracle-sources.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split(" ", limit = 2) }
        assertEquals("files listed", 12, listed.size)
        for ((blob, path) in listed) {
            // The driver (tools/vectors/OracleDriver.java) has one more change, its class name.
            val copied = if (path.startsWith("../")) File(root, path).readText().replace("OracleDriver", "KotlinDriver") else File(root, "src/main/kotlin/com/markfoundry/sealedbucket/oracle/$path").readText()
            val back = copied.replace("com.markfoundry.sealedbucket.oracle.", "com.markfoundry.gallery.").toByteArray(Charsets.UTF_8)
            assertEquals(path, blob, blobId(back))
        }
        // Nothing else lives beside the copies but the harness package.
        val copiedDirs = File(root, "src/main/kotlin/com/markfoundry/sealedbucket/oracle").walkTopDown().filter { it.isFile }.map { it.relativeTo(File(root, "src/main/kotlin/com/markfoundry/sealedbucket/oracle")).path }.filterNot { it.startsWith("diff/") }.toSet()
        assertEquals(listed.map { it[1] }.filterNot { it.startsWith("../") }.toSet(), copiedDirs)
    }
}
