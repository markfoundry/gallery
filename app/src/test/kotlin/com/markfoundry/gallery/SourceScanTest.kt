package com.markfoundry.gallery

import org.junit.Assert.assertTrue
import org.junit.Test

/** The guards that read "every main source" read the cloud package's too, under the same paths, so a file that moved there is still checked. */
class SourceScanTest {
    @Test
    fun theScanReadsTheAppAndThePackage() {
        val files = SourceScan.files().toMap()
        assertTrue("an app file", files.getValue("log/Log.kt").path.startsWith("src/main/"))
        assertTrue("a package file, by its package path", files.getValue("backup/cloud/CloudFormat.kt").path.startsWith(SourceScan.packageModule.path))
        assertTrue("both sides in full", files.keys.count { files.getValue(it).path.startsWith(SourceScan.packageModule.path) } >= 11 && files.size > 500)
    }
}
