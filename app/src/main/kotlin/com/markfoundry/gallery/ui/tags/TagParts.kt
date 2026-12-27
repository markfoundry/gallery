package com.markfoundry.gallery.ui.tags

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import com.markfoundry.gallery.domain.ColourLabels
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalThemeFlags
import com.markfoundry.gallery.ui.theme.Spacing

/**
 * The six hues of colour labels and tag colours. They are fixed on purpose, not taken from the colour scheme: a "red"
 * label must stay red under every accent, dynamic colour and Look (the one place the app's colours are data, not
 * theme). One set for light surfaces, one lighter set for dark and AMOLED.
 */
private val LightHues = longArrayOf(0xFFD93025, 0xFFE8710A, 0xFFF9AB00, 0xFF1E8E3E, 0xFF1A73E8, 0xFF9334E6)
private val DarkHues = longArrayOf(0xFFF28B82, 0xFFFCAD70, 0xFFFDD663, 0xFF81C995, 0xFF8AB4F8, 0xFFC58AF9)

/** The hue of label or tag colour [index] (1 to 6), or null for none. */
@Composable
internal fun hueOf(index: Int): Color? {
    if (index !in 1..ColourLabels.COUNT) return null
    val hues = if (LocalThemeFlags.current.dark) DarkHues else LightHues
    return Color(hues[index - 1])
}

/** A round colour swatch: filled with the hue, a ring for "none"; [selected] puts a check on it. */
@Composable
internal fun ColourDot(index: Int, size: Dp, modifier: Modifier = Modifier, selected: Boolean = false) {
    val hue = hueOf(index)
    val ring = MaterialTheme.colorScheme.outline
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .then(if (hue != null) Modifier.background(hue) else Modifier.border(BorderStroke(Spacing.xs / 2, ring), CircleShape)),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            // Black or white over a hue, as the selection check over photos is.
            val dark = LocalThemeFlags.current.dark
            val check = if (dark || index == YELLOW) Color.Black else Color.White
            Icon(Icons.Filled.Check, contentDescription = null, tint = check, modifier = Modifier.size(size - Spacing.xs - Spacing.xs))
        }
    }
}

private const val YELLOW = 3

/**
 * Five stars to set a rating. [stars] is null for photos that disagree (the stars are then empty and the caller says
 * "Mixed"). Tapping the star that is already the rating clears it. One radio group for TalkBack.
 */
@Composable
internal fun StarRating(stars: Int?, onSet: (Int) -> Unit, modifier: Modifier = Modifier) {
    val haptics = LocalHaptics.current
    Row(modifier.selectableGroup()) {
        for (n in 1..MAX_STARS) {
            Star(n, on = stars != null && n <= stars, current = stars == n) {
                haptics.perform(if (stars == n) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                onSet(if (stars == n) 0 else n)
            }
        }
    }
}

private const val MAX_STARS = 5

/** How far a star's 28 dp glyph sits inside its 48 dp target: the Info sheet pulls the rows left by it so the glyphs start on the text column. */
internal val STAR_GLYPH_INSET = (Spacing.touchTarget - (Spacing.l + Spacing.xs)) / 2

@Composable
private fun Star(n: Int, on: Boolean, current: Boolean, onClick: () -> Unit) {
    val motion = LocalMotion.current
    val scale by animateFloatAsState(if (on) 1f else OFF_SCALE, motion.spatialFast(), label = "star")
    Box(
        Modifier
            .size(Spacing.touchTarget)
            .selectable(selected = current, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = TagText.starLabel(n) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (on) Icons.Filled.Star else Icons.Outlined.StarBorder,
            contentDescription = null,
            tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(Spacing.l + Spacing.xs).graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        )
    }
}

private const val OFF_SCALE = 0.86f

/**
 * The six colour labels to pick one from. [label] is null for photos that disagree. Tapping the one chosen clears it.
 * Each swatch is a 48 dp target with the label's name for TalkBack.
 */
@Composable
internal fun LabelPicker(label: Int?, onSet: (Int) -> Unit, modifier: Modifier = Modifier, spread: Boolean = true) {
    val haptics = LocalHaptics.current
    // [spread]: across the whole width (the sheets); otherwise from the start, one swatch under each star (the Info sheet).
    Row(
        modifier.then(if (spread) Modifier.fillMaxWidth() else Modifier).selectableGroup(),
        horizontalArrangement = if (spread) Arrangement.SpaceBetween else Arrangement.Start,
    ) {
        for (n in 1..ColourLabels.COUNT) {
            val chosen = label == n
            Box(
                Modifier
                    .size(Spacing.touchTarget)
                    .selectable(selected = chosen, role = Role.RadioButton, onClick = {
                        haptics.perform(if (chosen) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                        onSet(if (chosen) 0 else n)
                    })
                    .semantics {
                        contentDescription = ColourLabels.name(n)
                        stateDescription = if (chosen) "Selected" else "Not selected"
                    },
                contentAlignment = Alignment.Center,
            ) {
                ColourDot(n, Spacing.l, selected = chosen)
            }
        }
    }
}
