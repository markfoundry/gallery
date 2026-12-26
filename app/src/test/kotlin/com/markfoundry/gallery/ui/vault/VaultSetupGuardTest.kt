package com.markfoundry.gallery.ui.vault

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Create Vault" writes files: on a nearly full disk that throws an IOException, which ended the app at the button. The
 * screen catches it (the draft stays, a retry finishes the setup) and keeps the button off while the keys are derived.
 */
class VaultSetupGuardTest {
    private val code = SourceScan.code(SourceScan.files().single { it.first == "ui/vault/VaultSetup.kt" }.second)

    @Test
    fun theFinishCallIsInsideATryThatCatchesIOException() {
        val call = code.indexOf("controller.finishSetup(")
        assertTrue(call > 0)
        val tryAt = code.lastIndexOf("try {", call)
        assertTrue("finishSetup must be called inside a try", tryAt in 0 until call)
        val end = SourceScan.close(code, code.indexOf('{', tryAt))
        assertTrue("the try must catch IOException", code.substring(end).trimStart().startsWith("} catch (_: IOException)") || code.substring(end, end + 40).contains("catch (_: IOException)"))
    }

    @Test
    fun theButtonIsOffWhileTheVaultIsBeingCreated() {
        assertTrue(code.contains("busy = creating"))
        assertTrue(code.contains("if (!creating)"))
    }
}
