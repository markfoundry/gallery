package com.markfoundry.gallery.ui.tour

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.ui.components.dot.DotContainerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutline
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.TourSizes
import com.markfoundry.gallery.ui.theme.isDot

/**
 * The card of one tour stop: its one sentence, Skip, the step dots and Next (Done on the last). It is a dialog-like pane for
 * TalkBack: focus moves to the sentence ("Tip 1 of 4. ..."), then Skip, then Next; the dots are not stops of their own. Skip and
 * Next are 48 dp tall at least; Next is drawn as a 40 dp pill inside its 48 dp target. Colours are the theme's: the card is
 * `onSurface` on `surfaceContainerHigh` (a plain surface with an outline under Dot).
 */
@Composable
internal fun CoachCard(
    state: TourState,
    swipeDownToClose: Boolean,
    onSkip: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val dot = LocalUiStyle.current.isDot
    val sentence = TourCopy.sentence(state.stop, swipeDownToClose)
    val spoken = TourCopy.spoken(state.index, state.count, sentence)
    val focus = remember(state.stop) { FocusRequester() }
    LaunchedEffect(state.stop) { focus.requestFocus() }
    val shape = if (dot) DotContainerShape else GalleryShape.l
    Surface(
        color = if (dot) scheme.surface else scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        shape = shape,
        shadowElevation = if (dot) androidx.compose.ui.unit.Dp.Hairline else Spacing.xs,
        modifier = modifier
            .widthIn(max = TourSizes.cardMaxWidth)
            .fillMaxWidth()
            .then(if (dot) Modifier.dotOutline(shape) else Modifier)
            .semantics { paneTitle = TourCopy.position(state.index, state.count); isTraversalGroup = true },
    ) {
        Column(Modifier.padding(start = Spacing.m, end = Spacing.s, top = Spacing.m, bottom = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(
                sentence,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .padding(end = Spacing.s)
                    .focusRequester(focus)
                    .focusable()
                    .clearAndSetSemantics { contentDescription = spoken },
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // The last tip has Done: Skip would do the same thing, so it is not offered there. Its place stays (unseen, unheard,
                // not pressable) so the dots do not move when it goes.
                val skip = TourFlow.offersSkip(state)
                TextButton(
                    onClick = onSkip,
                    enabled = skip,
                    modifier = Modifier.heightIn(min = Spacing.touchTarget).then(if (skip) Modifier else Modifier.alpha(0f).clearAndSetSemantics {}),
                ) { Text(dotCase(TourCopy.SKIP)) }
                Spacer(Modifier.weight(1f))
                TourDots(state.index, state.count)
                Spacer(Modifier.weight(1f))
                // The pill is 40 dp; Material keeps its touch target at 48.
                Button(onClick = onNext, modifier = Modifier.height(TourSizes.nextPillHeight)) { Text(dotCase(TourCopy.advance(state.isLast))) }
            }
        }
    }
}

/**
 * One dot for each tip; the current one is a wider bar, so which tip it is does not rest on colour. Not focusable: the sentence
 * already says "Tip 2 of 4". The widths follow with the fast spatial spring (a step under Dot).
 */
@Composable
internal fun TourDots(index: Int, count: Int, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val dot = LocalUiStyle.current.isDot
    val motion = LocalMotion.current
    Row(modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(TourSizes.dotGap), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { i ->
            val current = i == index
            val width by animateDpAsState(if (current) TourSizes.dotCurrentWidth else TourSizes.dot, motion.spatialFast(), label = "tourDot")
            Box(
                Modifier
                    .width(width)
                    .height(TourSizes.dot)
                    .background(if (current) scheme.onSurface else scheme.outlineVariant, if (dot) RectangleShape else RoundedCornerShape(percent = 50)),
            )
        }
    }
}
