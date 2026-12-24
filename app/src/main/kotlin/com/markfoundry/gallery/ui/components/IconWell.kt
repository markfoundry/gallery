package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Icon well sizes (design 2.8 and 6.5): lists and tool cards, medium cards, empty states. */
enum class WellSize(val box: Dp, val corner: Dp, val icon: Dp) {
    SMALL(40.dp, 14.dp, 24.dp),
    MEDIUM(72.dp, 26.dp, 36.dp),
    LARGE(112.dp, 40.dp, 48.dp),
}

/** Which container the well sits on: secondary for most, error for failures, tertiary for "the phone is working". */
enum class WellTone { SECONDARY, TERTIARY, ERROR, PRIMARY }

/** Container and content colours of a [tone]. */
fun WellTone.colors(scheme: ColorScheme): Pair<Color, Color> = when (this) {
    WellTone.SECONDARY -> scheme.secondaryContainer to scheme.onSecondaryContainer
    WellTone.TERTIARY -> scheme.tertiaryContainer to scheme.onTertiaryContainer
    WellTone.ERROR -> scheme.errorContainer to scheme.onErrorContainer
    WellTone.PRIMARY -> scheme.primaryContainer to scheme.onPrimaryContainer
}

/**
 * An icon on a tonal rounded square, used in lists, tool cards, onboarding and empty states. Decorative by default
 * (no [contentDescription]): the text next to it says what it is.
 */
@Composable
fun IconWell(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    size: WellSize = WellSize.SMALL,
    tone: WellTone = WellTone.SECONDARY,
    contentDescription: String? = null,
) {
    val (container, content) = tone.colors(MaterialTheme.colorScheme)
    Box(
        modifier.size(size.box).background(container, RoundedCornerShape(size.corner)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = content, modifier = Modifier.size(size.icon))
    }
}
