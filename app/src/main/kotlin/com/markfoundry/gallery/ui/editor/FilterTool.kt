package com.markfoundry.gallery.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.markfoundry.gallery.edit.EditOp
import com.markfoundry.gallery.edit.EditState
import com.markfoundry.gallery.edit.FilterChoice
import com.markfoundry.gallery.edit.Filters
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.photoShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import kotlin.math.roundToInt

/**
 * Filters (5.14): the intensity slider (hidden for None) above a row of 64 dp previews, each the current photo with
 * that filter. Tap to apply; tap the selected one again to jump back to 70. The ring and label colour move to the
 * selected preview.
 */
@Composable
internal fun FilterControls(
    state: EditState,
    thumbs: Map<String, ImageBitmap>,
    onPending: (EditOp) -> Unit,
    onPush: (EditOp) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val f = state.filter
    val selectedId = f.id
    val spec = Filters.byId(selectedId)
    val list = rememberLazyListState()
    LaunchedEffect(selectedId) {
        val i = Filters.all.indexOfFirst { it.id == selectedId }
        if (i >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == i && it.offset >= 0 && it.offset + it.size <= list.layoutInfo.viewportEndOffset }) {
            list.animateScrollToItem((i - 1).coerceAtLeast(0))
        }
    }
    Column(modifier.controlsWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedVisibility(
            visible = f.id != Filters.NONE,
            enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
            exit = shrinkVertically(motion.spatial()) + fadeOut(motion.effects()),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                ValueLabel(spec.name, f.intensity.toString(), active = true)
                EditSlider(
                    value = f.intensity.toFloat(),
                    range = 0f..100f,
                    label = EditorCopy.INTENSITY,
                    valueText = "${f.intensity} percent",
                    toOp = { v -> EditOp.Filter(f.id, v.roundToInt()) },
                    onPending = onPending,
                    onPush = onPush,
                    key = f.id,
                    enabled = enabled,
                    modifier = Modifier.padding(horizontal = Spacing.m),
                )
            }
        }
        LazyRow(
            state = list,
            contentPadding = PaddingValues(horizontal = Spacing.m, vertical = Spacing.s),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            modifier = Modifier.selectableGroup(),
        ) {
            items(Filters.all, key = { it.id }) { s ->
                val selected = s.id == f.id
                FilterPreview(
                    name = s.name,
                    description = EditorCopy.filterSpoken(s, selected),
                    image = thumbs[s.id] ?: thumbs[Filters.NONE],
                    selected = selected,
                    enabled = enabled,
                    onClick = {
                        // Again on the selected filter: back to the default strength. Switching keeps the strength.
                        val intensity = when {
                            selected -> FilterChoice.DEFAULT_INTENSITY
                            f.id != Filters.NONE -> f.intensity
                            else -> FilterChoice.DEFAULT_INTENSITY
                        }
                        onPush(EditOp.Filter(s.id, intensity))
                    },
                )
            }
        }
    }
}

@Composable
private fun FilterPreview(name: String, description: String, image: ImageBitmap?, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    // A spring overshoots below 0 on the way out: clamp, padding and borders must not go negative.
    val ringOn by animateFloatAsState(if (selected) 1f else 0f, motion.spatialFast(), label = "filterRing")
    val ring = EditorMetrics.filterRing * ringOn.coerceAtLeast(0f)
    val ringColour by animateColorAsState(if (selected) scheme.primary else Color.Transparent, motion.effects(), label = "filterRingColour")
    val label by animateColorAsState(if (selected) scheme.primary else scheme.onSurfaceVariant, motion.effects(), label = "filterLabel")
    // Dot: a photo is square (DESIGN-DOT 3.3); the chosen one is framed in white.
    val shape = photoShape(RoundedCornerShape(EditorMetrics.filterCorner))
    Column(
        Modifier
            .width(EditorMetrics.filterPreview)
            .alpha(if (enabled) 1f else DISABLED)
            .selectable(selected = selected, enabled = enabled, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(EditorMetrics.filterPreview)
                .clip(shape)
                .background(scheme.surfaceContainer)
                .border(ring, ringColour, shape),
        ) {
            if (image != null) {
                Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().padding(ring))
            }
        }
        Spacer(Modifier.height(Spacing.xs))
        Text(dotCase(name), style = MaterialTheme.typography.labelMedium, color = label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private const val DISABLED = 0.38f
