package com.markfoundry.gallery.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import com.markfoundry.gallery.ui.components.dot.dotOutline
import com.markfoundry.gallery.ui.components.dot.photoShape
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.SetupSizes
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.tour.SampleBackground
import com.markfoundry.gallery.ui.tour.SampleSubject
import kotlin.math.min
import kotlin.math.roundToInt

/** What a part of the step's picture shows. */
enum class SmartArtPart { PHOTO, SUBJECT, TEXT, TILE, PILL }

/** One part in drawing units ([SetupSizes.ART_WIDTH] by [SetupSizes.ART_HEIGHT]). */
@Immutable
data class SmartArtItem(val x: Float, val y: Float, val width: Float, val height: Float, val rotation: Float, val part: SmartArtPart)

/** The step's illustration: a photo, the person lifted out of it, a text card, a small tile and the search pill. */
object SmartFeaturesArtSpec {
    val items = listOf(
        SmartArtItem(12f, 14f, 104f, 132f, -6f, SmartArtPart.PHOTO),
        SmartArtItem(34f, -4f, 108f, 144f, 4f, SmartArtPart.SUBJECT),
        SmartArtItem(164f, 4f, 118f, 84f, 5f, SmartArtPart.TEXT),
        SmartArtItem(248f, 86f, 56f, 56f, 8f, SmartArtPart.TILE),
        SmartArtItem(136f, 104f, 112f, 32f, -2f, SmartArtPart.PILL),
    )

    /** The example word of the search pill: the same one the tour's search tip uses. */
    const val PILL_TEXT = "christmas tree"

    /**
     * The art's height in dp: the welcome's rule (it shrinks first when the window is short or the text large, so the
     * pinned buttons and the text keep their room), for this picture's proportions.
     */
    fun heightDp(widthDp: Float, heightDp: Float, fontScale: Float): Float =
        WelcomeArtSpec.heightDp(widthDp, heightDp, fontScale) * SetupSizes.ART_HEIGHT / WelcomeArtSpec.HEIGHT

    /** Pixels per drawing unit for a box of [width] x [height] pixels (the art keeps its proportions and is centred). */
    fun scale(width: Float, height: Float): Float = min(width / SetupSizes.ART_WIDTH, height / SetupSizes.ART_HEIGHT)
}

/**
 * The illustration of the smart features step. [appear] is each part's entrance (0 hidden 24 dp low, 1 in place); with
 * [reduced] motion nothing rises, parts only fade. Dot (DESIGN-DOT 5, "Onboarding"): square, upright, outlined. Decorative:
 * hidden from TalkBack.
 */
@Composable
internal fun SmartFeaturesArt(appear: (Int) -> Float, reduced: Boolean, modifier: Modifier = Modifier) {
    val dot = LocalUiStyle.current.isDot
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val rise = if (reduced) 0f else with(density) { Spacing.l.toPx() }
    val shadow = with(density) { SetupSizes.artShadow.toPx() }
    BoxWithConstraints(modifier.clearAndSetSemantics {}) {
        val scale = SmartFeaturesArtSpec.scale(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val left = (constraints.maxWidth - SetupSizes.ART_WIDTH * scale) / 2
        val top = (constraints.maxHeight - SetupSizes.ART_HEIGHT * scale) / 2
        val corner = remember(scale) { RoundedCornerShape(SetupSizes.ART_CORNER * scale) }
        val shape = photoShape(corner)
        SmartFeaturesArtSpec.items.forEachIndexed { i, item ->
            val w = with(density) { (item.width * scale).toDp() }
            val h = with(density) { (item.height * scale).toDp() }
            val placed = Modifier
                .offset { IntOffset((left + item.x * scale).roundToInt(), (top + item.y * scale).roundToInt()) }
                .size(w, h)
                .graphicsLayer {
                    val shown = appear(i)
                    translationY = (1f - shown) * rise
                    rotationZ = if (dot) 0f else item.rotation
                    alpha = shown.coerceIn(0f, 1f)
                }
            when (item.part) {
                SmartArtPart.PHOTO -> Box(
                    placed.graphicsLayer { shadowElevation = if (dot) 0f else shadow; this.shape = shape; clip = true }.then(if (dot) Modifier.dotOutline(shape) else Modifier),
                ) {
                    SampleBackground(Modifier.size(w, h))
                    // The person is still in the photo, faintly: lifting leaves a place behind.
                    SampleSubject(Modifier.size(w, h), tint = Color.Black.copy(alpha = GHOST_ALPHA))
                }
                // The person lifted out: no card behind them, a soft edge round them.
                SmartArtPart.SUBJECT -> Box(placed) { SampleSubject(Modifier.size(w, h), outline = if (dot) scheme.onSurface else Color.White) }
                SmartArtPart.TEXT -> Box(
                    placed.graphicsLayer { shadowElevation = if (dot) 0f else shadow; this.shape = shape; clip = true }
                        .then(if (dot) Modifier.dotOutline(shape) else Modifier)
                        .background(if (dot) scheme.surface else PAPER)
                        .drawBehind { drawTextCard(dot, scheme.onSurface) },
                )
                SmartArtPart.TILE -> Box(
                    placed.graphicsLayer { shadowElevation = if (dot) 0f else shadow; this.shape = shape; clip = true }.then(if (dot) Modifier.dotOutline(shape) else Modifier),
                ) { SampleBackground(Modifier.size(w, h)) }
                SmartArtPart.PILL -> Row(
                    placed
                        .graphicsLayer { shadowElevation = if (dot) 0f else shadow; this.shape = RoundedCornerShape(percent = 50) }
                        .background(scheme.surfaceContainerHigh, RoundedCornerShape(percent = 50))
                        .then(if (dot) Modifier.dotOutline(RoundedCornerShape(percent = 50)) else Modifier)
                        .padding(horizontal = Spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Search, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(Spacing.m))
                    Text(
                        SmartFeaturesArtSpec.PILL_TEXT,
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurface,
                        maxLines = 1,
                        modifier = Modifier.padding(start = Spacing.s),
                    )
                }
            }
        }
    }
}

/** A page of text with two lines picked out, the way Live Text marks what it can read. Flat shapes: nothing here is real text. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawTextCard(dot: Boolean, ink: Color) {
    val text = if (dot) ink else INK
    fun bar(x: Float, y: Float, w: Float, h: Float, color: Color) =
        drawRoundRect(color, Offset(x * size.width, y * size.height), Size(w * size.width, h * size.height), CornerRadius(h * size.height / 2))
    bar(0.12f, 0.17f, 0.47f, 0.09f, text)
    bar(0.09f, 0.36f, 0.78f, 0.17f, MARK.copy(alpha = if (dot) 0.35f else 0.8f))
    bar(0.12f, 0.41f, 0.73f, 0.08f, text)
    bar(0.09f, 0.55f, 0.56f, 0.17f, MARK.copy(alpha = if (dot) 0.35f else 0.8f))
    bar(0.12f, 0.6f, 0.5f, 0.08f, text)
    bar(0.12f, 0.8f, 0.37f, 0.07f, text.copy(alpha = 0.4f))
}

private const val GHOST_ALPHA = 0.2f
private val PAPER = Color(0xFFEFE3D0)
private val INK = Color(0xFF5A4636)
private val MARK = Color(0xFFFFB599)
