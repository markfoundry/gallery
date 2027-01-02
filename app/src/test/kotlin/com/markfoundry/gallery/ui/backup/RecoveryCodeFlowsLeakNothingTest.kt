package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The recovery code has no road out but the screen it is shown on, the clipboard through the sensitive-marked copy, and the file or print job the user starts:
 * not a log line, a notification, a toast or snackbar, saved state, the app's own folders or the bucket. A source scan of every file of the recovery-code flows
 * (the sheet, its save and print, the re-show, the check, the typed-copy comparison) and of the new-code step, so a later change that adds one fails here.
 */
class RecoveryCodeFlowsLeakNothingTest {
    private val flowFiles = listOf(
        "ui/backup/RecoverySheet.kt", "ui/backup/RecoverySheetActions.kt", "ui/backup/RecoverySheetPrint.kt", "ui/backup/RecoveryCodeDialog.kt",
        "ui/backup/RecoveryCodeCard.kt", "ui/backup/CodeAccess.kt", "ui/backup/CodeViewGuard.kt", "backup/cloud/RecoveryProof.kt",
    )

    private fun code(path: String) = SourceScan.code(SourceScan.files().first { it.first == path }.second)

    /** The new-code step of the setup page: the one function there that holds the code. */
    private fun newCodeStep(): String = code("ui/backup/CloudSetupPage.kt").let { text ->
        val start = text.indexOf("fun NewCodeStep(")
        assertTrue(start >= 0)
        text.substring(start, text.indexOf("\n}\n", start))
    }

    private val roads = mapOf(
        "a log line" to Regex("""\b(\w*Log|LogFile|log|logger)(\?|!!)?\s*\.\s*\w+\(|println|printStackTrace"""),
        "the clipboard, but through the marked copy" to Regex("""ClipboardManager|ClipData|setPrimaryClip|primaryClip"""),
        "a notification" to Regex("""Notification|NotificationManager|NotificationCompat"""),
        "a toast or a snackbar" to Regex("""\bToast\b|showSnackbar|SnackbarHost"""),
        "the app's own folders or shared storage" to Regex("""filesDir|cacheDir|noBackupFilesDir|externalFilesDir|externalCacheDir|dataDir|\bFile\(|FileWriter|createTempFile|FileProvider|MediaStore|Environment\."""),
        "saved state or preferences" to Regex("""rememberSaveable|onSaveInstanceState|SavedStateHandle|SharedPreferences|DataStore"""),
        "the network" to Regex("""java\.net|HttpURLConnection|okhttp|BucketGateway|JdkTransport|CloudSession\.transports"""),
    )

    @Test
    fun noFileOfTheRecoveryCodeFlowsLogsNotifiesSavesOrSendsAnything() {
        val found = flowFiles.flatMap { path -> roads.filterValues { it.containsMatchIn(code(path)) }.keys.map { "$path: $it" } }
        assertEquals("a way out for the code: $found", emptyList<String>(), found)
    }

    @Test
    fun theNewCodeStepHasNoWayOutBeyondTheMarkedCopyAndTheSheet() {
        val step = newCodeStep()
        val found = roads.filterKeys { it != "the clipboard, but through the marked copy" }.filterValues { it.containsMatchIn(step) }.keys
        assertEquals("a way out for the new code: $found", emptySet<String>(), found)
        assertTrue("the only copy to the clipboard is the marked one", Regex("""SensitiveClip\.copy\(""").findAll(step).count() == 1 && !step.contains("ClipboardManager"))
    }

    @Test
    fun theCopyButtonsUseTheSensitiveCopyThatIsClearedAfterAMinute() {
        for (text in listOf(code("ui/backup/RecoveryCodeDialog.kt"), newCodeStep())) {
            assertTrue("a copy of the code goes through SensitiveClip: $text", text.contains("SensitiveClip.copy(context, activity, \"Recovery code\", "))
        }
        val clip = code("ui/vault/VaultUi.kt").substringAfter("internal object SensitiveClip")
        assertTrue("marked sensitive, so Android hides it from the clipboard preview", Regex("""putBoolean\("android\.content\.extra\.IS_SENSITIVE",\s*true\)""").containsMatchIn(clip))
        assertTrue("and cleared later", clip.contains("clearPrimaryClip()") && clip.contains("CLEAR_AFTER_MS = 60_000L"))
    }

    @Test
    fun theSheetIsMadeOnlyWhereTheUserStartsASaveOrAPrint() {
        val users = SourceScan.appFiles().filter { (path, f) -> path != "ui/backup/RecoverySheet.kt" && Regex("""\bRecoverySheet\b""").containsMatchIn(SourceScan.code(f)) }.map { it.first }
        assertEquals(listOf("ui/backup/RecoverySheetActions.kt", "ui/backup/RecoverySheetPrint.kt"), users)
        val actions = code("ui/backup/RecoverySheetActions.kt")
        assertEquals("one place makes it", 1, Regex("""RecoverySheet\.of\(""").findAll(actions).count())
        assertTrue("the user picks where the file goes", actions.contains("ActivityResultContracts.CreateDocument(") && actions.contains("openOutputStream(to, \"wt\")"))
        assertEquals("and nothing else writes it", 1, Regex("""openOutputStream\(""").findAll(actions).count())
        assertTrue("a document the picker made and nothing was written into is removed, not left looking like a saved sheet", actions.contains("discard(resolver, to)") && actions.contains("DocumentsContract.deleteDocument("))
        // The print job writes to the descriptor the print service gives, and to no file of the app's.
        val print = code("ui/backup/RecoverySheetPrint.kt")
        assertTrue(print.contains("FileOutputStream(destination.fileDescriptor)") && Regex("""FileOutputStream\(""").findAll(print).count() == 1)
    }

    @Test
    fun theSheetIsMadeFromTheCodeAndTheDestinationAndNothingElse() {
        val sheet = code("ui/backup/RecoverySheet.kt")
        assertTrue(sheet.contains("fun of(code: CloudCode, config: CloudConfig, made: LocalDate, locale: Locale = Locale.getDefault())"))
        assertTrue("the destination's lines are the settings page's own, which carry no key", sheet.contains("CloudText.detailLines(config)"))
        assertTrue(!Regex("""(?i)keyId|secret|CloudSecrets|master""").containsMatchIn(sheet))
    }
}
