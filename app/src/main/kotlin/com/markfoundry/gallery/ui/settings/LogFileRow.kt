package com.markfoundry.gallery.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.log.LogFile
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The words of the log file's buttons (plain constants so a unit test can read them). */
object LogFileText {
    const val SHARE = "Share log"
    const val CLEAR = "Clear log"
    const val CLEARED = "The log was cleared."
    const val NOTHING = "There is nothing in the log to share."
    const val NO_SHEET = "The log could not be shared."
    const val NOT_CLEARED = "The log could not be cleared."
}

/**
 * Settings > Privacy > Log file: the two buttons under the "Keep a log file" switch. Share log hands a copy of the log to the system share
 * sheet ([LogShare]); Clear log deletes the file. The answer is a line of text under them, read out by TalkBack.
 */
@Composable
fun LogFileRow(shape: Shape, flash: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    RowSurface(shape, highlight = flash) {
        Column(Modifier.padding(Spacing.cardPadding), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                OutlinedButton(
                    onClick = {
                        busy = true
                        scope.launch {
                            val file = withContext(Dispatchers.IO) { LogShare.prepare(context) }
                            note = when {
                                file == null -> LogFileText.NOTHING
                                LogShare.share(context, file) -> null
                                else -> LogFileText.NO_SHEET
                            }
                            busy = false
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f).heightIn(min = Spacing.touchTarget).testTag("privacy-log-share-btn"),
                ) { Text(dotCase(LogFileText.SHARE)) }
                OutlinedButton(
                    onClick = {
                        busy = true
                        scope.launch {
                            note = if (withContext(Dispatchers.IO) { LogFile.clear() }) LogFileText.CLEARED else LogFileText.NOT_CLEARED
                            busy = false
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f).heightIn(min = Spacing.touchTarget).testTag("privacy-log-clear-btn"),
                ) { Text(dotCase(LogFileText.CLEAR)) }
            }
            note?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}
