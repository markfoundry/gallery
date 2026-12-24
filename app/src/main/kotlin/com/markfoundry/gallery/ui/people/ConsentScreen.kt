package com.markfoundry.gallery.ui.people

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.delay

/**
 * People: consent (design 5.23). The filled button is the only way to turn People on; nothing face-related runs
 * before it (the engine opens nothing and no work is enqueued until then). Back, the close icon and "Not now" are
 * the same thing. The text scrolls at large font sizes; the two buttons stay pinned.
 */
@Composable
fun ConsentScreen(onTurnOn: () -> Unit, onNotNow: () -> Unit) {
    BackHandler(onBack = onNotNow)
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.windowInsetsPadding(WindowInsets.statusBars).padding(start = Spacing.xs, top = Spacing.xs)) {
            ToolbarIconButton(ToolbarAction("Close", Icons.Outlined.Close, onNotNow))
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            ConsentFaces(Modifier.align(Alignment.CenterHorizontally).padding(top = Spacing.s))
            Text(
                "Group photos by who is in them",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() }.appear(),
            )
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                Fact(Icons.Outlined.PhoneAndroid, "Stays on this phone", "Face data is stored only here, encrypted, and is never backed up or shared.", 0)
                Fact(Icons.Outlined.BatteryChargingFull, "Works while charging", "Scanning runs in the background when the phone is charging.", 1)
                Fact(Icons.Outlined.DeleteOutline, "You can delete it any time", "Turning People off removes all face data.", 2)
            }
            Text(
                "It will not guess age, gender or mood, and it skips the Vault, hidden albums and Trash.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = Spacing.m),
            )
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Button(onClick = onTurnOn, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.xxl + Spacing.s)) {
                Text("Turn on People")
            }
            TextButton(onClick = onNotNow, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) { Text("Not now") }
        }
    }
}

/**
 * Three overlapping neutral circles with generic face glyphs (never real photos). On entry each drops in and settles
 * with the fast spatial spring's small overshoot (design 5.23), 60 ms after the one before; reduced motion shows them.
 */
@Composable
private fun ConsentFaces(modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val circles = 3
    Box(modifier.size(width = PeopleSizes.bigFace + PeopleSizes.consentStep * (circles - 1), height = PeopleSizes.bigFace)) {
        for (i in 0 until circles) {
            val p = remember { Animatable(if (motion.reduced) 1f else 0f) }
            LaunchedEffect(Unit) {
                if (p.value < 1f) {
                    delay(i * CIRCLE_STAGGER_MS)
                    p.animateTo(1f, motion.spatialFast())
                }
            }
            Box(
                Modifier
                    .offset(x = PeopleSizes.consentStep * i)
                    .size(PeopleSizes.bigFace)
                    .graphicsLayer {
                        val v = p.value
                        alpha = v.coerceIn(0f, 1f)
                        scaleX = FROM_SCALE + (1f - FROM_SCALE) * v
                        scaleY = scaleX
                        translationY = (1f - v) * Spacing.m.toPx()
                    }
                    .border(PeopleSizes.circleGap, MaterialTheme.colorScheme.background, CircleShape)
                    .padding(PeopleSizes.circleGap)
                    .background(
                        if (i == 1) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerHigh,
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Face, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(PeopleSizes.bigFace / 2))
            }
        }
    }
}

/** One fact: an icon well, a short title and one sentence; they fade in one after another. */
@Composable
private fun Fact(icon: ImageVector, title: String, body: String, index: Int) {
    val motion = LocalMotion.current
    val p = remember { Animatable(if (motion.reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (p.value < 1f) {
            delay(FACT_DELAY_MS + index * FACT_STAGGER_MS)
            p.animateTo(1f, motion.effectsSlow())
        }
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        modifier = Modifier.graphicsLayer {
            alpha = p.value
            translationY = (1f - p.value) * Spacing.s.toPx()
        },
    ) {
        IconWell(icon)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private const val CIRCLE_STAGGER_MS = 60L
private const val FACT_DELAY_MS = 120L
private const val FACT_STAGGER_MS = 40L
private const val FROM_SCALE = 0.6f
