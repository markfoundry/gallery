package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

/** The screens that show or take the recovery code are secure windows: no screenshot, no recording, a blank card in recent apps. */
class RecoveryCodeScreensGuardTest {
    /** The text of the top-level function [function]: from its `fun` to the closing brace in the first column. */
    private fun body(file: String, function: String): String {
        val text = SourceScan.code(SourceScan.files().first { it.first == file }.second)
        val start = text.indexOf("fun $function(")
        assertTrue("$function is not in $file", start >= 0)
        val end = text.indexOf("\n}\n", start)
        assertTrue(end > start)
        return text.substring(start, end)
    }

    @Test
    fun theNewCodeScreenAndTheTypedCodeScreenAreSecureWindows() {
        assertTrue(body("ui/backup/CloudSetupPage.kt", "NewCodeStep").contains("VaultSecureWindow()"))
        assertTrue(body("ui/backup/CloudSetupPage.kt", "ExistingStep").contains("VaultSecureWindow()"))
    }

    @Test
    fun theRecoveryCodeDialogIsASecureWindowAndSoIsTheWindowOfItsOwn() {
        val dialog = body("ui/backup/BackupEntry.kt", "RecoveryCodeDialog")
        assertTrue("the activity's window", dialog.contains("VaultSecureWindow()"))
        assertTrue("a dialog is a window of its own", dialog.contains("SecureFlagPolicy.SecureOn"))
    }

    @Test
    fun theRecoveryCodeDialogZeroesTheMasterKeyItLoadsAndTheCodeWhenItGoes() {
        val dialog = body("ui/backup/BackupEntry.kt", "RecoveryCodeDialog")
        assertTrue("the master key that comes with the code is zeroed at once: $dialog", dialog.contains("saved.master.fill(0)"))
        assertTrue("the code's bytes go with the dialog", dialog.contains("onDispose { code?.wipe() }"))
    }

    @Test
    fun everyPlaceThatLoadsTheSavedSecretsZeroesTheCodeAsWellAsTheMasterKey() {
        val flow = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/CloudSetupFlow.kt" }.second)
        val existing = flow.substringAfter("fun finishExisting(").substringBefore("\n    fun ").substringBefore("private fun keepOpened")
        assertTrue("a typed code is wiped after its one try: $existing", Regex("""finally\s*\{\s*code\.wipe\(\)""").containsMatchIn(existing))
        assertTrue("the secrets read to compare keys give up their code", flow.contains("stored?.code?.wipe()"))
        val stores = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/CloudStores.kt" }.second)
        assertTrue("a run that cannot start gives up the code it loaded", stores.contains("secrets?.code?.wipe()"))
    }
}
