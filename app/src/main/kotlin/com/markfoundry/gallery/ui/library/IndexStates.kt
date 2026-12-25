package com.markfoundry.gallery.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.IndexProgress
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.dot.SignalDot
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import java.util.Locale

/** The line under the title while the library is first read (design 5.4). */
internal object ReadingText {
    /** "Reading 4,120 of 15,312" once MediaStore said how many, "Reading your library..." before. */
    fun of(progress: IndexProgress?, locale: Locale): String {
        if (progress == null || progress.total <= 0) return "Reading your library..."
        val read = progress.read.coerceIn(0, progress.total)
        return "Reading ${SizeFormat.count(read, locale)} of ${SizeFormat.count(progress.total, locale)}"
    }
}

/**
 * [ReadingText] in the title's margin, above the grid or the placeholders. Dot: the count in mono, after the signal
 * dot of a running read (DESIGN-DOT 3.1, "live").
 */
@Composable
internal fun ReadingLine(progress: IndexProgress?, modifier: Modifier = Modifier) {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val text = ReadingText.of(progress, locale)
    val margin = modifier.padding(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = Spacing.s)
    if (LocalUiStyle.current.isDot) {
        Row(margin, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DotSizes.gap)) {
            SignalDot()
            Text(text, style = MaterialTheme.typography.bodyMedium.monoIfDot(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = margin,
    )
}

/** The library could not be read and nothing is saved to show (design 5.4 and 5.46): "Rebuild" reads it again. */
@Composable
internal fun PhotosReadError(onRebuild: () -> Unit, modifier: Modifier = Modifier) {
    EmptyState(
        icon = Icons.Outlined.ErrorOutline,
        title = "Could not read your library",
        modifier = modifier,
        body = "The photos are safe. ${AppInfo.NAME} will rebuild its index.",
        actionLabel = "Rebuild",
        onAction = onRebuild,
        tone = EmptyTone.ERROR,
    )
}
