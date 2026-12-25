package com.markfoundry.gallery.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.data.IndexProgress
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.HeaderMetrics
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.delay

/**
 * The Photos tab with nothing to show (design 5.46): no photos at all (with partial access, a way to choose more),
 * or only screenshots while they are hidden from the timeline (a way to show them).
 */
@Composable
internal fun PhotosEmptyState(
    onlyScreenshots: Boolean,
    partialAccess: Boolean,
    onChoosePhotos: () -> Unit,
    onShowScreenshots: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (onlyScreenshots) {
        EmptyState(
            icon = Icons.Outlined.Screenshot,
            title = "Only screenshots here",
            body = "Screenshots are hidden in the timeline.",
            actionLabel = "Show screenshots",
            onAction = onShowScreenshots,
            modifier = modifier,
        )
    } else {
        EmptyState(
            icon = Icons.Outlined.PhotoLibrary,
            title = "No photos yet",
            body = "Photos and videos on this phone show up here as soon as they are taken or saved.",
            actionLabel = if (partialAccess) "Choose which photos to show" else null,
            onAction = if (partialAccess) onChoosePhotos else null,
            modifier = modifier,
        )
    }
}

/** First launch reads longer than this before the screen says so (design 5.4). */
private const val SLOW_READ_MS = 400L

/**
 * The first read of the library (design 5.4 and 5.46): a header skeleton and tile placeholders for one screen in the
 * final layout, `surfaceContainer`, no shimmer; "Reading your library..." appears only when it takes over 400 ms,
 * "Reading 4,120 of 15,312" once the count is known ([progress], from the library index).
 */
@Composable
internal fun PhotosLoading(modifier: Modifier = Modifier, progress: IndexProgress? = null) {
    val tokens = LocalLookTokens.current
    val motion = LocalMotion.current
    val placeholder = MaterialTheme.colorScheme.surfaceContainer
    val dot = LocalUiStyle.current.isDot
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(SLOW_READ_MS)
        slow = true
    }
    Column(modifier.fillMaxSize().semantics { contentDescription = "Reading your library" }) {
        AnimatedVisibility(slow, enter = fadeIn(motion.effects())) {
            ReadingLine(progress)
        }
        Canvas(Modifier.fillMaxSize()) {
            val edge = tokens.gridEdge.toPx()
            val gap = tokens.gap.toPx()
            val cols = tokens.columns
            val cell = (size.width - edge * 2 - gap * (cols - 1)) / cols
            val tile = cell / tokens.tileAspect
            val corner = CornerRadius(tokens.tileCorner.toPx())
            val bar = Size(Spacing.xxl.toPx() * 2, Spacing.m.toPx())
            val header = HeaderMetrics.padding(tokens.headerStyle)
            var y = 0f
            var section = 0
            while (y < size.height) {
                y += header.top.toPx()
                // Dot headers are dots, not rounded bars.
                drawRoundRect(placeholder, Offset(header.start.toPx(), y), bar, CornerRadius(if (dot) 0f else Corners.s.toPx()))
                y += bar.height + header.bottom.toPx()
                repeat(if (section % 2 == 0) 2 else 3) {
                    for (c in 0 until cols) drawRoundRect(placeholder, Offset(edge + c * (cell + gap), y), Size(cell, tile), corner)
                    y += tile + gap
                }
                section++
            }
        }
    }
}
