package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The guards that hold for every line of code read the cloud package's modules as well as the app, and a root that is gone fails them. */
class SourceScanTest {
    @Test
    fun theWholeTreeScansReadThePackageToo() {
        val all = SourceScan.allFiles().toMap()
        assertTrue(all.getValue("net/JdkTransport.kt").invariantSeparatorsPath.startsWith("src/main/"))
        assertTrue(all.getValue("net/SigV4.kt").invariantSeparatorsPath.startsWith("../cloudcore/src/main/"))
        assertEquals("the app's own list stays the app's", null, SourceScan.files().toMap()["net/SigV4.kt"])
    }

    @Test
    fun aRootThatIsGoneFailsTheScanInsteadOfDroppingOut() {
        assertThrows(IllegalStateException::class.java) { SourceScan.present(listOf(File("src"), File("../no-such-module/src"))) }
        assertEquals(listOf("src", "../cloudcore/src"), SourceScan.modules().map { it.invariantSeparatorsPath })
    }
}
