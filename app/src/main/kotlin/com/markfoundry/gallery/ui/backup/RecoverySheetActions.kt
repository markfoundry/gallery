package com.markfoundry.gallery.ui.backup

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Save as a file" and "Print" for the recovery sheet, under a code that is on the screen already. The file goes only where the user picks it, through the
 * system's create-document picker, and is written straight to what they chose: there is no temporary file, nothing in the app's folders and nothing sent anywhere.
 * The text of the sheet is held in memory from the press until the picker answers. [guard] (the re-show's) is told the app is about to be left on purpose.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecoverySheetActions(code: CloudCode, config: CloudConfig, guard: CodeViewGuard?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = pending
        pending = null
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { RecoverySheetFile.save(context.contentResolver, uri, text) }
                status = if (ok) RecoveryText.SHEET_SAVED else RecoveryText.SHEET_NOT_SAVED
            }
        }
    }
    fun sheet() = RecoverySheet.of(code, config, LocalDate.now())
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        // At large text the two buttons go on two lines instead of being cut off.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            OutlinedButton(
                onClick = {
                    status = null
                    pending = sheet().text()
                    guard?.leavingOnPurpose()
                    save.launch(RecoveryText.SHEET_FILE_NAME)
                },
            ) { Text(dotCase(RecoveryText.SAVE_AS_FILE)) }
            OutlinedButton(
                onClick = {
                    status = null
                    guard?.leavingOnPurpose()
                    if (!RecoverySheetPrint.print(context, sheet())) {
                        guard?.stayed()
                        status = RecoveryText.PRINT_FAILED
                    }
                },
            ) { Text(dotCase(RecoveryText.PRINT)) }
        }
        Text(RecoveryText.SHEET_NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(RecoveryText.PRINT_NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    }
}

/** Writes the sheet to the document the user chose, and to nothing else. */
internal object RecoverySheetFile {
    /**
     * True when [text] was written. The picker has already made the document: when there is nothing to write into it ([text] is null, the screen that asked was rebuilt while
     * the picker was open) or the write failed, the empty file is removed again, so that it does not look like a saved sheet.
     */
    fun save(resolver: ContentResolver, to: Uri, text: String?): Boolean {
        if (text != null && write(resolver, to, text)) return true
        discard(resolver, to)
        return false
    }

    private fun write(resolver: ContentResolver, to: Uri, text: String): Boolean = try {
        val out = resolver.openOutputStream(to, "wt")
        out?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        out != null
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** Best effort: a place that does not let the app delete what it just made keeps an empty file, and the words already said the sheet was not saved. */
    private fun discard(resolver: ContentResolver, to: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, to)
        } catch (_: IOException) {
        } catch (_: SecurityException) {
        } catch (_: IllegalArgumentException) {
        } catch (_: UnsupportedOperationException) {
        }
    }
}
