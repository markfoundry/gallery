package com.markfoundry.gallery.ui.albums

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import kotlin.math.roundToInt

private val HeroShape = RoundedCornerShape(28.dp)

/**
 * A top bar with a hero card under it. Scrolling the content up folds the hero away (it slides under
 * the bar and fades) and fades the title into the bar; scrolling back to the top unfolds it. Drive it with
 * `TopAppBarDefaults.exitUntilCollapsedScrollBehavior()` and put its `nestedScrollConnection` on the Scaffold.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollapsingHeader(
    title: String,
    state: TopAppBarState,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    hero: @Composable () -> Unit,
) {
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        TopAppBar(
            title = {
                Text(
                    title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer { alpha = state.collapsedFraction },
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            },
            actions = actions,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
        )
        Layout(
            content = { Box(Modifier.graphicsLayer { alpha = 1f - state.collapsedFraction }) { hero() } },
            modifier = Modifier.clipToBounds(),
        ) { measurables, constraints ->
            val hero = measurables.first().measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
            // The hero's own height is how far it can fold; it changes only with the font size or the text.
            val limit = -hero.height.toFloat()
            if (state.heightOffsetLimit != limit) state.heightOffsetLimit = limit
            val visible = (hero.height + state.heightOffset).roundToInt().coerceIn(0, hero.height)
            layout(constraints.maxWidth, visible) { hero.place(0, visible - hero.height) }
        }
    }
}

/** The cover photo with the name and details over it, or a tonal card with [icon] when there is no cover. */
@Composable
fun PhotoHero(cover: MediaItem?, icon: ImageVector, title: String, lines: List<String>) {
    val onPhoto = cover != null
    Box(
        Modifier
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            .fillMaxWidth()
            .heightIn(min = 196.dp)
            .graphicsLayer { clip = true; shape = HeroShape }
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        if (cover != null) {
            AsyncImage(
                model = MediaThumb(cover.uri, 1024),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f)),
                ),
            )
        } else {
            Box(
                Modifier.padding(20.dp).size(56.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(28.dp))
            }
        }
        Column(Modifier.align(Alignment.BottomStart).padding(start = 20.dp, end = 20.dp, top = 92.dp, bottom = 20.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                color = if (onPhoto) Color.White else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            lines.forEachIndexed { i, line ->
                Text(
                    line,
                    style = if (i == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                    color = when {
                        onPhoto -> Color.White.copy(alpha = if (i == 0) 0.92f else 0.75f)
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = if (i == 0) 4.dp else 2.dp),
                )
            }
        }
    }
}
