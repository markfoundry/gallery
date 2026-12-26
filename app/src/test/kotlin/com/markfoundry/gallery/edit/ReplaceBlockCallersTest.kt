package com.markfoundry.gallery.edit

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The editor asked [ReplaceRules.block] without `backupKept`, so a second "Replace original" inside the hour was offered and
 * took the first edit's place as the kept backup: Undo then restored edit one and the camera original was gone. Every caller
 * must say whether the one-hour backup exists.
 */
class ReplaceBlockCallersTest {
    @Test
    fun everyCallerSaysWhetherABackupIsKept() {
        val callers = SourceScan.files().flatMap { (rel, f) ->
            SourceScan.calls(SourceScan.code(f), "ReplaceRules.block").map { (line, args) -> Triple(rel, line, args.joinToString(" ")) }
        }
        assertTrue("the editor and Compress both ask", callers.size >= 2)
        val missing = callers.filter { !it.third.contains("backupKept") }.map { "${it.first}:${it.second}" }
        assertEquals("ReplaceRules.block(...) without backupKept:", emptyList<String>(), missing)
    }
}
