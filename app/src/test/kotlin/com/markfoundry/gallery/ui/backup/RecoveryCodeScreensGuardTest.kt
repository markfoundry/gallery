package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The screens that show or take the recovery code are secure windows: no screenshot, no recording, a blank card in recent apps. */
class RecoveryCodeScreensGuardTest {
    /** The text of the top-level function [function]: from its `fun` to the closing brace in the first column. */
    private fun body(file: String, function: String): String {
        // The scan's text has no newline at its end: a function that closes the file is found all the same.
        val text = SourceScan.code(SourceScan.files().first { it.first == file }.second) + "\n"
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
        val dialog = body("ui/backup/RecoveryCodeDialog.kt", "RecoveryCodeDialog")
        assertTrue("the activity's window", dialog.contains("VaultSecureWindow()"))
        assertTrue("a dialog is a window of its own", dialog.contains("SecureFlagPolicy.SecureOn"))
    }

    @Test
    fun theDialogThatTakesATypedCopyIsASecureWindowToo() {
        val dialog = body("ui/backup/RecoveryCodeCard.kt", "CheckCodeDialog")
        assertTrue("the activity's window", dialog.contains("VaultSecureWindow()"))
        assertTrue("the dialog's own window", dialog.contains("SecureFlagPolicy.SecureOn"))
        assertFalse("what is typed is never saved with the screen's state: $dialog", dialog.contains("rememberSaveable"))
    }

    @Test
    fun theScreensThatOpenAfterTheScreenLockCloseWhenTheAppLeavesTheFront() {
        assertTrue(body("ui/backup/RecoveryCodeDialog.kt", "RecoveryCodeDialog").contains("CloseWhenAppLeaves(guard, onDismiss)"))
        assertTrue(body("ui/backup/RecoveryCodeCard.kt", "CheckCodeDialog").contains("CloseWhenAppLeaves("))
        val guard = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/CodeViewGuard.kt" }.second)
        assertTrue("the activity's stop and start, not a navigation entry's", guard.contains("LocalActivity.current as? LifecycleOwner") && guard.contains("Lifecycle.Event.ON_STOP") && guard.contains("Lifecycle.Event.ON_START"))
    }

    @Test
    fun theNewCodeScreenOffersTheSheetAndTheReShowToo() {
        assertTrue(body("ui/backup/CloudSetupPage.kt", "NewCodeStep").contains("RecoverySheetActions(code, config, guard = null)"))
        assertTrue(body("ui/backup/RecoveryCodeDialog.kt", "RecoveryCodeDialog").contains("RecoverySheetActions(c, cloud, guard)"))
    }

    @Test
    fun theRecoveryCodeDialogReadsTheCodeThroughTheOneReaderAndZeroesTheMasterKeyAndTheCodeWhenItGoes() {
        val dialog = body("ui/backup/RecoveryCodeDialog.kt", "RecoveryCodeDialog")
        assertTrue("the code is read by the one reader: $dialog", dialog.contains("SavedCode.read(context)"))
        // The engine opens the file, so the master key never reaches Kotlin; its code object is wiped once the screen's copy is made.
        val reader = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/engine/EngineKeysOf.kt" }.second).substringAfter("fun Repository.keptCode(")
        assertTrue("the engine's code is discarded: $reader", Regex("""finally\s*\{\s*held\.discard\(\)""").containsMatchIn(reader))
        assertTrue("the code's bytes go with the dialog", dialog.contains("onDispose { code?.wipe() }"))
    }

    @Test
    fun everyPlaceThatLoadsTheSavedSecretsZeroesTheCodeAsWellAsTheMasterKey() {
        val flow = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/CloudSetupFlow.kt" }.second)
        val existing = flow.substringAfter("fun finishExisting(").substringBefore("\n    fun ").substringBefore("private fun keepOpened")
        assertTrue("a typed code is wiped after its one try: $existing", Regex("""finally\s*\{\s*code\.wipe\(\)""").containsMatchIn(existing))
        assertTrue("and also when the check of the destination throws: $existing", existing.indexOf("try {") in 0 until existing.indexOf("refusedFor(a.config)"))
        // The secrets read to compare keys are loaded by the package's setup attempt (step 8), not by the flow.
        val setup = SourceScan.code(SourceScan.oracle("backup/cloud/KotlinBucketSetup.kt"))
        val held = setup.substringAfter("override fun heldBefore(", "").substringBefore("\n    }\n")
        assertEquals("the secrets read to compare keys give up their code", 1, Regex(Regex.escape("stored.code.wipe()")).findAll(held).count())
        assertEquals("and their master key", 1, Regex(Regex.escape("stored.master.fill(0)")).findAll(held).count())
        assertFalse("the flow loads no secrets itself", flow.contains("secrets.load()"))
        // A run's secrets are loaded by the package's Repository (step 8); the screens' session still loads its own in CloudStores.kt.
        val repository = SourceScan.code(SourceScan.oracle("backup/cloud/KotlinRepository.kt"))
        val run = repository.substringAfter("fun backupTarget(", "").substringBefore("\n    }\n")
        assertEquals("a run that cannot start, or throws on the way, gives up what it loaded", 2, Regex(Regex.escape("saved?.wipe()")).findAll(run).count())
        val made = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/Repository.kt" }.second).substringAfter("override fun backup(", "").substringBefore("\n    }\n")
        assertTrue("the app's own run loads no secrets in Kotlin, the engine does: $made", made.contains("cannotStart()") && !made.contains("load()"))
        val wipe = repository.substringAfter("private fun CloudSecrets.Saved.wipe() {", "").substringBefore("}")
        assertTrue("the code with the key: $wipe", wipe.contains("master.fill(0)") && wipe.contains("code.wipe()"))
        // The screens' session is the package's too (stage C): a reason, no door or a throw gives up what it loaded. Its body is the one
        // Repository.session that reader and Free up space's checkReader share.
        assertTrue(repository.contains("fun reader(scope: CoroutineScope, link: () -> Link): Reader = session(scope, link, Reader::Cannot)"))
        assertTrue(repository.contains("fun checkReader(scope: CoroutineScope, link: () -> Link): CheckReader = session(scope, link, CheckReader::Cannot)"))
        val session = repository.substringAfter("private fun <T> session(", "").substringBefore("\n    }\n")
        assertEquals("a session that cannot open, or that throws, gives up what it loaded", 2, Regex(Regex.escape("saved?.wipe()")).findAll(session).count())
        assertEquals("and so does one with no door to that place", 1, Regex(Regex.escape("saved.wipe()")).findAll(session).count())
    }
}
