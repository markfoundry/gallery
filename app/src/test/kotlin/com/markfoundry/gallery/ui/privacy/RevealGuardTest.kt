package com.markfoundry.gallery.ui.privacy

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

class RevealGuardTest {
    /** A screen may mark a folder blurred; lifting the blur goes through [RevealGate.unblur], which asks the Vault's lock. */
    @Test
    fun noScreenLiftsTheBlurOfAFolderWithoutTheRevealGate() {
        val offenders = SourceScan.files().filter { it.first != "ui/privacy/RevealGate.kt" && it.first != "ui/privacy/PrivateBlur.kt" }.flatMap { (rel, f) ->
            SourceScan.calls(SourceScan.code(f), "setBlurred").filter { (_, a) -> a.getOrNull(1) != "true" }.map { "$rel:${it.first}" }
        }
        assertTrue("Use RevealGate.unblur(folderKey):\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }
}
