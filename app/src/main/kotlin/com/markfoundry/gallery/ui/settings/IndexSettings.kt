package com.markfoundry.gallery.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import com.markfoundry.gallery.AppName
import com.markfoundry.gallery.data.AppLibraryIndex
import com.markfoundry.gallery.data.IndexStatus
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.library.ReadingText
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The row's line: what it does and the index's size, or how far a rebuild has read. */
internal object IndexRowText {
    const val IDLE = "Reads every photo and video again. Photos are not changed"

    fun supporting(status: IndexStatus, sizeBytes: Long?, locale: Locale): String = when {
        status.rebuilding -> ReadingText.of(status.reading, locale)
        sizeBytes != null && sizeBytes > 0 -> "$IDLE · ${SizeFormat.bytes(sizeBytes, locale)}"
        else -> IDLE
    }
}

/**
 * "Rebuild library index" (design 5.44, Privacy > Advanced): asks first ([RebuildIndexDialog]), then shows how far the
 * read is under the title with a progress bar; tapped again while it runs, nothing happens.
 */
@Composable
fun RebuildIndexRow(status: IndexStatus, shape: Shape, flash: Boolean, onRebuild: () -> Unit) {
    val context = LocalContext.current
    val motion = LocalMotion.current
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val running = status.rebuilding
    val size by produceState<Long?>(null, running) { value = withContext(Dispatchers.IO) { AppLibraryIndex.sizeBytes(context) } }
    RowSurface(shape, highlight = flash, enabled = !running, onClick = onRebuild, role = Role.Button, onClickLabel = "Rebuild") {
        RowContent("Rebuild library index", IndexRowText.supporting(status, size, locale), icon = Icons.Outlined.Sync)
        AnimatedVisibility(
            running,
            enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
            exit = shrinkVertically(motion.spatial()) + fadeOut(motion.effects()),
        ) {
            val reading = status.reading
            val bar = Modifier
                .fillMaxWidth()
                .padding(start = Spacing.listItemHorizontal, end = Spacing.listItemHorizontal, bottom = Spacing.sm)
            if (reading != null && reading.total > 0) {
                val fraction by animateFloatAsState(reading.read.toFloat() / reading.total, motion.effects(), label = "rebuild")
                LinearProgressIndicator(progress = { fraction }, modifier = bar)
            } else {
                LinearProgressIndicator(modifier = bar)
            }
        }
    }
}

/** The confirm before a rebuild: what it does, that photos are safe, and that the grid stays meanwhile. */
@Composable
fun RebuildIndexDialog(onCancel: () -> Unit, onRebuild: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Rebuild library index?") },
        text = {
            Text(
                "${AppName.NAME} reads your whole library again and replaces the list it keeps to open quickly. " +
                    "You can keep using the app meanwhile. Photos, albums and edits are not changed.",
            )
        },
        confirmButton = { Button(onClick = onRebuild) { Text("Rebuild") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
