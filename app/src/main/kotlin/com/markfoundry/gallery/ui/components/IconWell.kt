package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import com.markfoundry.gallery.ui.components.dot.dotOutline
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.WellSizes
import com.markfoundry.gallery.ui.theme.isDot

/** Icon well sizes (design 2.8 and 6.5): lists and tool cards, medium cards, empty states. */
enum class WellSize(val box: Dp, val corner: Dp, val icon: Dp) {
    SMALL(WellSizes.smallBox, WellSizes.smallCorner, WellSizes.smallIcon),
    MEDIUM(WellSizes.mediumBox, WellSizes.mediumCorner, WellSizes.mediumIcon),
    LARGE(WellSizes.largeBox, WellSizes.largeCorner, WellSizes.largeIcon),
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
 * (no [contentDescription]): the text next to it says what it is. Dot (DESIGN-DOT 3.4): an outlined circle, no fill,
 * `onSurface` icon (`error` for [WellTone.ERROR]).
 */
@Composable
fun IconWell(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    size: WellSize = WellSize.SMALL,
    tone: WellTone = WellTone.SECONDARY,
    contentDescription: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val dot = LocalUiStyle.current.isDot
    val (container, content) = if (dot) Color.Transparent to (if (tone == WellTone.ERROR) scheme.error else scheme.onSurface) else tone.colors(scheme)
    Box(
        modifier.size(size.box).then(if (dot) Modifier.dotOutline(CircleShape) else Modifier.background(container, RoundedCornerShape(size.corner))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = content, modifier = Modifier.size(size.icon))
    }
}
