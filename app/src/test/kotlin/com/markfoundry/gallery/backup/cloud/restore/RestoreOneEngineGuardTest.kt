package com.markfoundry.gallery.backup.cloud.restore

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One engine owns the restore queue (docs/RUST_WIRING.md section 5): the app reaches `cloud-restore.json` only through the package's restore
 * job. No app file names the Kotlin queue file, its engine or its session, which the package keeps as the tests' oracle.
 */
class RestoreOneEngineGuardTest {
    private val kotlinEngine = Regex("""\b(RestoreQueueFile|RestoreQueueLog|RestoreEngine|KotlinRestore\w*)\b""")

    @Test
    fun noAppFileNamesTheKotlinRestoreEngineOrItsQueueFile() {
        val named = SourceScan.main.walkTopDown().filter { it.extension == "kt" && kotlinEngine.containsMatchIn(SourceScan.code(it)) }.map { it.name }.toList()
        assertEquals(emptyList<String>(), named)
    }

    @Test
    fun theGuardSeesWhatItShould() {
        // A scan of the wrong folder, or a pattern that matches nothing, would pass for the wrong reason.
        assertTrue(SourceScan.main.walkTopDown().count { it.extension == "kt" } > 400)
        for (name in listOf("RestoreQueueFile(file, null)", "RestoreEngine(", "KotlinRestoreQueueOps(file)")) assertTrue(name, kotlinEngine.containsMatchIn(name))
    }
}
