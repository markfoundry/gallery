package com.markfoundry.sealedbucket.oracle.diff

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The oracle is the trunk code of 44c47874 (namespace `com.markfoundry.gallery.`) with one change, the namespace
 * `com.markfoundry.sealedbucket.oracle.`: undo it and every file is again the git blob oracle-sources.txt names. Since kind 6 (a batch of
 * user data, docs/USER_DATA_SYNC.md) `CloudFormat.kt` has two more: the constant and its place in the row of 64 KiB kinds. They are undone here
 * as exact text, so anything else that file gains or loses still fails.
 */
class OracleCopyTest {
    private val root = File(System.getProperty("oracle.root") ?: ".")

    private fun blobId(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").apply { update("blob ${bytes.size}\u0000".toByteArray()); update(bytes) }.digest().joinToString("") { "%02x".format(it) }

    /** [text] without the two additions of kind 6, each of which must be there exactly once. */
    private fun withoutKindSix(text: String): String {
        val constant = "\n    /** A batch of user data, `u/<32 hex>`: the one kind added to this copy since the trunk code it was taken from (OracleCopyTest undoes it). */\n" +
            "    const val KIND_USER_DATA = 6\n"
        val row = "KIND_SHARE, KIND_USER_DATA -> LOG2_SMALL"
        assertEquals("the constant of kind 6", 1, text.split(constant).size - 1)
        assertEquals("its place in the row", 1, text.split(row).size - 1)
        assertEquals("kind 6 is named nowhere else", 2, text.split("KIND_USER_DATA").size - 1)
        return text.replace(constant, "").replace(row, "KIND_SHARE -> LOG2_SMALL")
    }

    @Test
    fun everyOracleFileIsTheTrunkFileWithOnlyTheNamespaceChanged() {
        val listed = File(root, "oracle-sources.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split(" ", limit = 2) }
        assertEquals("files listed", 12, listed.size)
        for ((blob, path) in listed) {
            // The driver (tools/vectors/OracleDriver.java) has one more change, its class name.
            val copied = if (path.startsWith("../")) File(root, path).readText().replace("OracleDriver", "KotlinDriver") else File(root, "src/main/kotlin/com/markfoundry/sealedbucket/oracle/$path").readText()
            val trunk = if (path == "backup/cloud/CloudFormat.kt") withoutKindSix(copied) else copied
            val back = trunk.replace("com.markfoundry.sealedbucket.oracle.", "com.markfoundry.gallery.").toByteArray(Charsets.UTF_8)
            assertEquals(path, blob, blobId(back))
        }
        // Nothing else lives beside the copies but the harness package.
        val copiedDirs = File(root, "src/main/kotlin/com/markfoundry/sealedbucket/oracle").walkTopDown().filter { it.isFile }.map { it.relativeTo(File(root, "src/main/kotlin/com/markfoundry/sealedbucket/oracle")).path }.filterNot { it.startsWith("diff/") }.toSet()
        assertEquals(listed.map { it[1] }.filterNot { it.startsWith("../") }.toSet(), copiedDirs)
    }
}
