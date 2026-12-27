package com.markfoundry.gallery.ui.components.dot

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.markfoundry.gallery.domain.HeaderText
import com.markfoundry.gallery.ui.theme.DOT_TRACKING
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot

/** Between the parts of a dot header and other dot rows. */
internal val DotGap = DotSizes.gap

/** [style] in system monospace, tracked 0.08 em: the Dot label voice, whatever the current typography. */
fun TextStyle.mono(): TextStyle = copy(fontFamily = FontFamily.Monospace, letterSpacing = DOT_TRACKING.em)

/** [text] as the Dot style writes labels (upper case), or unchanged in Standard. */
@Composable
fun dotCase(text: String): String = if (LocalUiStyle.current.isDot) text.uppercase() else text

/**
 * The words of a DOT section header (DESIGN-DOT 4, `DotHeader`): the signal dot when it is today, the dot date, the
 * mono "TODAY / 14", then a dotted rule to the end. TalkBack hears only the spoken form. [reveal] is the grid's
 * ripple-in, shared by every header so scrolling never replays it.
 */
@Composable
fun RowScope.DotHeaderContent(text: HeaderText, reveal: () -> Float = FullReveal) {
    val scheme = MaterialTheme.colorScheme
    if (text.now) SignalDot(Modifier.padding(end = DotGap))
    DotText(
        text.title,
        DotType.header,
        color = scheme.onSurface,
        spoken = text.spoken ?: listOfNotNull(text.title, text.subtitle).joinToString(", "),
        reveal = reveal,
        fallback = MaterialTheme.typography.titleMedium,
    )
    if (text.subtitle != null) {
        Text(
            text.subtitle.uppercase(),
            style = MaterialTheme.typography.labelMedium.mono(),
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(start = DotGap).clearAndSetSemantics {},
        )
    }
    DotDivider(Modifier.weight(1f).padding(start = DotGap).align(Alignment.CenterVertically))
}

/**
 * The ripple-in progress for every dot header of one grid (D1): 0 to 1 over 240 ms when the grid first shows, then
 * 1 for good, so headers that scroll in later appear at once and flings stay free. Always 1 outside the Dot style.
 */
@Composable
fun rememberHeaderReveal(): () -> Float {
    if (!LocalUiStyle.current.isDot) return FullReveal
    val motion = LocalMotion.current
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(Unit) { reveal.animateTo(1f, motion.tweenOrFade(RIPPLE_MS, easing = LinearEasing)) }
    return remember(reveal) { { reveal.value } }
}

/**
 * A tab root's title (DESIGN-DOT 5, "Tab top bar"): in Dot the expanded title is dot.title ("PHOTOS") and the pinned
 * 64 dp bar shows it in mono; in Standard the usual text. The large bar calls this for both of its rows, each with its
 * own text style, which tells them apart.
 */
@Composable
fun TabTitle(title: String, modifier: Modifier = Modifier) {
    if (!LocalUiStyle.current.isDot) {
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.semantics { heading() })
        return
    }
    val expanded = LocalTextStyle.current.fontSize >= MaterialTheme.typography.headlineSmall.fontSize
    if (expanded) {
        DotText(title, DotType.title, modifier, spoken = title, heading = true, fallback = MaterialTheme.typography.headlineSmall)
    } else {
        Text(title.uppercase(), style = MaterialTheme.typography.labelLarge.mono(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.semantics { heading() })
    }
}

/**
 * Whether a pushed screen's [title] is drawn from dots: it is short enough for dot text ([DotType.MAX_CHARS], the pitch
 * shrinks to fit the bar) and every letter is on the dot sheet. One rule for every pushed screen, so the title of a page
 * never changes family from the page next to it; a title that breaks it (a long album name, another script) is mono.
 */
fun pushedTitleInDots(title: String): Boolean = title.length <= DotType.MAX_CHARS && DotFont.supports(title)

/** Pushed screens: dot.header when [pushedTitleInDots], else mono labelLarge (DESIGN-DOT 5); a heading. */
@Composable
fun PushedTitle(title: String, modifier: Modifier = Modifier) {
    when {
        !LocalUiStyle.current.isDot -> Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.semantics { heading() })
        pushedTitleInDots(title) ->
            DotText(title, DotType.header, modifier, spoken = title, heading = true, fallback = MaterialTheme.typography.titleMedium)
        else -> Text(title.uppercase(), style = MaterialTheme.typography.labelLarge.mono(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.semantics { heading() })
    }
}
