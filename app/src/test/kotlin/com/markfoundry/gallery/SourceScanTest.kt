package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The guards that read "every main source" read the cloud package's modules too, under the same paths, so a file that moved there is
 * still checked; and a root that is gone fails them instead of dropping out.
 */
class SourceScanTest {
    @Test
    fun theScanReadsTheAppAndThePackage() {
        val files = SourceScan.files().toMap()
        assertTrue("an app file", files.getValue("net/ModelGateway.kt").invariantSeparatorsPath.startsWith("src/main/"))
        for (moved in listOf("net/SigV4.kt", "backup/cloud/CloudFormat.kt")) {
            assertTrue("$moved, by its package path", files.getValue(moved).invariantSeparatorsPath.startsWith("../sealed-bucket/kotlin/core/src/main/"))
        }
        for (moved in listOf("net/JdkTransport.kt", "net/BucketGateway.kt", "net/ShareGateway.kt")) {
            assertTrue("$moved, by its package path", files.getValue(moved).invariantSeparatorsPath.startsWith("../sealed-bucket/kotlin/transport-jdk/src/main/"))
        }
        assertTrue("both sides in full", files.values.count { it.invariantSeparatorsPath.startsWith("../sealed-bucket/kotlin/core/") } >= 19 && files.size > 500)
        assertEquals("a rule about what the app builds reads only the app", null, SourceScan.appFiles().toMap()["net/SigV4.kt"])
    }

    @Test
    fun aRootThatIsGoneFailsTheScanInsteadOfDroppingOut() {
        assertThrows(IllegalStateException::class.java) { SourceScan.present(listOf(File("src"), File("../no-such-module/src"))) }
        assertEquals(listOf("src", "../sealed-bucket/kotlin/core/src", "../sealed-bucket/kotlin/transport-jdk/src", "../sealed-bucket/kotlin/rust-bridge/src"), SourceScan.modules().map { it.invariantSeparatorsPath })
    }
}
