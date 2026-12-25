package com.markfoundry.gallery.ui.components.dot

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.Spacing

/** The bubble's dot form of a scroller label: "Dec 2026" to "DEC 26"; a year, an initial or a size only go to capitals. */
fun bubbleDots(label: String): String {
    val month = label.substringBefore(' ')
    val year = label.substringAfter(' ', "")
    val isMonthYear = month.isNotEmpty() && year.length == 4 && year.all(Char::isDigit)
    return if (isMonthYear) "$month ${year.takeLast(2)}".uppercase() else label.uppercase()
}

/**
 * The fast-scroller bubble under Dot (DESIGN-DOT 4, `DotBubble`): a capsule on `surface` with a 1 dp `onSurface`
 * outline and the label in dot type at dot.small, no ghost dots. Changed characters roll by dot rows (7.D6) in the
 * direction of the drag ([roll]: +1 dragging towards the end, -1 back); TalkBack hears [label] as written.
 */
@Composable
fun DotBubble(label: String, roll: Int, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier
            .clip(CircleShape)
            .background(scheme.surface)
            .border(DotSizes.outline, scheme.onSurface, CircleShape)
            .padding(horizontal = Spacing.sm, vertical = Spacing.s),
    ) {
        DotSwapText(
            bubbleDots(label), DotType.small, Modifier, scheme.onSurface, spoken = label, live = false, ghost = false,
            fallback = MaterialTheme.typography.labelLarge, roll = if (roll < 0) -1 else 1,
        )
    }
}
