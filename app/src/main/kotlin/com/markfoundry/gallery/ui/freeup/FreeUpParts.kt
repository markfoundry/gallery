package com.markfoundry.gallery.ui.freeup

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.WellSize
import com.markfoundry.gallery.ui.components.WellTone
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.HeaderSizes
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing

/**
 * A headline's words as they are drawn: the number at its start in the display type, the words after it in a title type. A headline
 * that is a size ("17.6 GB") is all number; one that starts with no number ("Moved 212 items to Trash.") is all words. Nothing is
 * left out or reordered: [figure] and [words] joined by a space are the headline.
 */
internal data class HeadlineParts(val figure: String?, val words: String?) {
    companion object {
        private val NUMBER = Regex("""\p{Nd}[\p{Nd}.,]*""")
        private val UNIT = Regex("""\p{L}{1,2}""")

        fun of(big: String): HeadlineParts {
            val first = big.substringBefore(' ')
            if (!NUMBER.matches(first)) return HeadlineParts(null, big)
            val rest = big.substringAfter(' ', "")
            return when {
                rest.isEmpty() -> HeadlineParts(big, null)
                UNIT.matches(rest) -> HeadlineParts(big, null)
                else -> HeadlineParts(first, rest)
            }
        }
    }
}

/** The first moment of the page, before the engine has answered: a title and a moving bar, so the page is never blank under its title. */
@Composable
internal fun LoadingCard(title: String, modifier: Modifier = Modifier) {
    Surface(
        color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
        shape = containerShape(GalleryShape.l),
        modifier = modifier.fillMaxWidth().dotOutlined().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(Spacing.cardPadding), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

/**
 * Why Free up space cannot start, as the top of the page: the state in a few words, one sentence, and the way on as the page's one
 * filled button. [alone]: nothing else is on the page, so the well is the large one of an empty state.
 */
@Composable
internal fun BlockedHero(title: String, note: FreeUpBlock.Note, alone: Boolean, onAction: (FreeUpAction) -> Unit, modifier: Modifier = Modifier) {
    val (icon, well) = when (note.tone) {
        NoteTone.WARNING -> Icons.Outlined.Warning to WellTone.ERROR
        NoteTone.INFO -> Icons.Outlined.HourglassEmpty to WellTone.TERTIARY
        NoteTone.NEUTRAL -> Icons.Outlined.SdStorage to WellTone.SECONDARY
    }
    Column(
        modifier.fillMaxWidth().padding(horizontal = Spacing.s, vertical = if (alone) Spacing.xl else Spacing.m).semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconWell(icon, size = if (alone) WellSize.LARGE else WellSize.MEDIUM, tone = well)
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = if (alone) Spacing.l else Spacing.m).semantics { heading() },
        )
        Text(
            note.text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Spacing.s).widthIn(max = HeaderSizes.emptyBodyMaxWidth),
        )
        note.actions.forEachIndexed { i, a ->
            val button = Modifier.fillMaxWidth().padding(top = if (i == 0) Spacing.l else Spacing.s).testTag(a.action.tag)
            if (i == 0) {
                Button(onClick = { onAction(a.action) }, enabled = a.enabled, modifier = button) { Text(dotCase(a.label)) }
            } else {
                OutlinedButton(onClick = { onAction(a.action) }, enabled = a.enabled, modifier = button) { Text(dotCase(a.label)) }
            }
        }
    }
}

/**
 * The longer words of a step behind one row: closed until asked for, so the page leads with its number and its button. It opens in
 * place (the text is read where the question was), and says whether it is open to a screen reader.
 */
@Composable
internal fun DetailsRow(title: String, lines: List<String>, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    val motion = LocalMotion.current
    val turn by animateFloatAsState(if (open) HALF_TURN else 0f, motion.effects(), label = "detailsChevron")
    Surface(
        color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
        shape = containerShape(GalleryShape.l),
        modifier = modifier.fillMaxWidth().dotOutlined(),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = Spacing.touchTarget)
                    .clickable(role = Role.Button) { open = !open }
                    .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                    .testTag("freeup-details-toggle-btn")
                    .padding(horizontal = Spacing.cardPadding, vertical = Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Icon(Icons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(Spacing.icon))
                Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Icon(
                    Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.graphicsLayer { rotationZ = turn },
                )
            }
            // In: the fade with the row growing. Out: quicker, so closing never feels slower than opening. Reduced motion: the fade only.
            AnimatedVisibility(
                open,
                enter = fadeIn(motion.effects()) + expandVertically(motion.spatial(IntSize.VisibilityThreshold)),
                exit = fadeOut(motion.effectsFast()) + shrinkVertically(motion.spatial(IntSize.VisibilityThreshold)),
            ) {
                Column(
                    Modifier.padding(start = Spacing.cardPadding, end = Spacing.cardPadding, bottom = Spacing.cardPadding),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    for (line in lines) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private const val HALF_TURN = 180f
