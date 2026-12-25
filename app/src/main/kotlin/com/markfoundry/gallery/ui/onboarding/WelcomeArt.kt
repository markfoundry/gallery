package com.markfoundry.gallery.ui.onboarding

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import com.markfoundry.gallery.ui.components.dot.photoShape
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** What a card of the welcome illustration shows: a few flat shapes, so nothing is downloaded and nothing is a real photo. */
enum class ArtScene { PEAKS, SEA, HILLS, PEAK }

/** One card in mockup units (a [WelcomeArtSpec.WIDTH] x [WelcomeArtSpec.HEIGHT] box, design 5.1 and `design.html`). */
@Immutable
data class ArtCard(val x: Float, val y: Float, val width: Float, val height: Float, val rotation: Float, val scene: ArtScene)

/** The welcome illustration's geometry: four tilted cards, laid out as in the mockup and scaled to the space given. */
object WelcomeArtSpec {
    const val WIDTH = 360f
    const val HEIGHT = 330f
    const val CORNER = 22f

    /** The art is 330 dp on a 780 dp tall phone; it shrinks with shorter windows (landscape). */
    private const val REFERENCE_SCREEN_HEIGHT = 780f

    /** At 150% text it is 200 dp, so the text and the pinned button keep their room. */
    private const val LARGE_TEXT_HEIGHT = 200f
    private const val LARGE_TEXT_SCALE = 1.5f

    /** How far a card travels when the welcome leaves, in mockup units: about one art width. */
    private const val FLY_DISTANCE = WIDTH

    val cards = listOf(
        ArtCard(26f, 34f, 150f, 190f, -7f, ArtScene.PEAKS),
        ArtCard(186f, 14f, 140f, 140f, 6f, ArtScene.SEA),
        ArtCard(150f, 150f, 170f, 150f, -2f, ArtScene.HILLS),
        ArtCard(40f, 216f, 104f, 104f, 5f, ArtScene.PEAK),
    )

    /** Height of the art in dp for a window of [widthDp] x [heightDp] at [fontScale] (system scale x the text-size setting). */
    fun heightDp(widthDp: Float, heightDp: Float, fontScale: Float): Float {
        val full = min(widthDp * HEIGHT / WIDTH, heightDp * HEIGHT / REFERENCE_SCREEN_HEIGHT)
        val large = ((fontScale - 1f) / (LARGE_TEXT_SCALE - 1f)).coerceIn(0f, 1f)
        return full * (1f - large * (1f - LARGE_TEXT_HEIGHT / HEIGHT))
    }

    /** Pixels per mockup unit for a box of [width] x [height] pixels; the art keeps its proportions and is centred. */
    fun scale(width: Float, height: Float): Float = min(width / WIDTH, height / HEIGHT)

    /** A card's offset when the welcome is [progress] (0 to 1) gone, in mockup units: straight away from the middle of the art. */
    fun flyOffset(card: ArtCard, progress: Float): Offset {
        val dx = card.x + card.width / 2 - WIDTH / 2
        val dy = card.y + card.height / 2 - HEIGHT / 2
        val length = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
        val distance = FLY_DISTANCE * progress
        return Offset(dx / length * distance, dy / length * distance)
    }
}

/**
 * The sky colours of one card, from the scheme: the photo is art, so only its silhouettes use black and white. [sun] is
 * the disc's colour and [edge] (Dot only) the card's 1 dp outline, since flat cards have no shadow to set them apart.
 */
@Immutable
private data class ArtPalette(val top: Color, val bottom: Color, val sun: Color = Color.White.copy(alpha = SUN_ALPHA), val edge: Color? = null)

/**
 * The four tilted cards of the welcome (design 5.1). [appear] is each card's entrance (0 hidden 24 dp low, 1 in place);
 * [leaving] (0 to 1) sends them flying apart; with [reduced] motion they neither rise nor fly, they only fade.
 * Decorative: hidden from TalkBack.
 */
@Composable
internal fun WelcomeArt(appear: (Int) -> Float, leaving: () -> Float, reduced: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val dot = LocalUiStyle.current.isDot
    val palettes = remember(scheme, dot) {
        fun sky(container: Color, accent: Color) = ArtPalette(container, lerp(container, accent, SKY_DEPTH))
        ArtScene.entries.associateWith { scene ->
            if (dot) {
                // Dot: primary, secondary and tertiary containers are all white here (the sun would vanish), so the
                // cards are greys from the surface ladder, outlined, with a sun that is the text colour.
                val grey = when (scene) {
                    ArtScene.PEAKS -> sky(scheme.surfaceContainerHigh, scheme.outline)
                    ArtScene.SEA -> sky(scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
                    ArtScene.HILLS -> sky(scheme.surfaceContainerHigh, scheme.onSurfaceVariant)
                    ArtScene.PEAK -> sky(scheme.surfaceContainerHighest, scheme.outline)
                }
                grey.copy(sun = scheme.onSurface.copy(alpha = SUN_ALPHA), edge = scheme.outline)
            } else {
                when (scene) {
                    ArtScene.PEAKS -> sky(scheme.primaryContainer, scheme.primary)
                    ArtScene.SEA -> sky(scheme.tertiaryContainer, scheme.tertiary)
                    ArtScene.HILLS -> sky(scheme.secondaryContainer, scheme.secondary)
                    ArtScene.PEAK -> sky(scheme.surfaceContainerHighest, scheme.outline)
                }
            }
        }
    }
    val density = LocalDensity.current
    val rise = if (reduced) 0f else with(density) { Spacing.l.toPx() }
    val shadow = with(density) { Spacing.s.toPx() }
    BoxWithConstraints(modifier.clearAndSetSemantics {}) {
        val scale = WelcomeArtSpec.scale(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val left = (constraints.maxWidth - WelcomeArtSpec.WIDTH * scale) / 2
        val top = (constraints.maxHeight - WelcomeArtSpec.HEIGHT * scale) / 2
        // Dot: square cards, upright and flat (DESIGN-DOT 5, "Onboarding").
        val shape = photoShape(remember(scale) { RoundedCornerShape(WelcomeArtSpec.CORNER * scale) })
        WelcomeArtSpec.cards.forEachIndexed { i, card ->
            val palette = palettes.getValue(card.scene)
            Box(
                Modifier
                    .offset { IntOffset((left + card.x * scale).roundToInt(), (top + card.y * scale).roundToInt()) }
                    .size(with(density) { (card.width * scale).toDp() }, with(density) { (card.height * scale).toDp() })
                    .graphicsLayer {
                        val shown = appear(i)
                        val gone = if (reduced) 0f else leaving()
                        val fly = WelcomeArtSpec.flyOffset(card, gone)
                        translationX = fly.x * scale
                        translationY = (1f - shown) * rise + fly.y * scale
                        rotationZ = if (dot) 0f else card.rotation * (1f + gone)
                        alpha = shown.coerceIn(0f, 1f)
                        shadowElevation = if (dot) 0f else shadow
                        this.shape = shape
                        clip = true
                    }
                    .drawBehind { drawScene(card.scene, palette) },
            )
        }
    }
}

private const val SKY_DEPTH = 0.55f
private const val SUN_ALPHA = 0.9f

private fun DrawScope.drawScene(scene: ArtScene, palette: ArtPalette) {
    drawRect(Brush.verticalGradient(listOf(palette.top, palette.bottom)))
    val unit = min(size.width, size.height)
    fun at(x: Float, y: Float) = Offset(x * size.width, y * size.height)
    fun shape(alpha: Float, vararg points: Pair<Float, Float>) {
        val path = Path().apply {
            points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * size.width, y * size.height) else lineTo(x * size.width, y * size.height) }
            close()
        }
        drawPath(path, Color.Black.copy(alpha = alpha))
    }
    val sun = palette.sun
    when (scene) {
        ArtScene.PEAKS -> {
            drawCircle(sun, radius = unit * 0.11f, center = at(0.27f, 0.3f))
            shape(0.18f, 0f to 0.8f, 0.24f to 0.56f, 0.4f to 0.68f, 0.64f to 0.48f, 1f to 0.74f, 1f to 1f, 0f to 1f)
            // The Horizon icon's twin peaks (design 9), stretched to the card.
            shape(0.42f, -0.05f to 1f, 0.35f to 0.62f, 0.47f to 0.76f, 0.62f to 0.55f, 1.05f to 1f)
        }
        ArtScene.SEA -> {
            drawCircle(sun, radius = unit * 0.13f, center = at(0.66f, 0.5f))
            drawRect(Color.Black.copy(alpha = 0.32f), topLeft = at(0f, 0.6f), size = Size(size.width, size.height * 0.4f))
            drawRect(Color.White.copy(alpha = 0.28f), topLeft = at(0.56f, 0.66f), size = Size(size.width * 0.2f, size.height * 0.03f))
            drawRect(Color.White.copy(alpha = 0.18f), topLeft = at(0.6f, 0.74f), size = Size(size.width * 0.12f, size.height * 0.025f))
        }
        ArtScene.HILLS -> {
            drawCircle(sun, radius = unit * 0.1f, center = at(0.72f, 0.28f))
            drawOval(Color.Black.copy(alpha = 0.22f), topLeft = at(-0.3f, 0.62f), size = Size(size.width * 1.1f, size.height * 0.8f))
            drawOval(Color.Black.copy(alpha = 0.4f), topLeft = at(0.25f, 0.72f), size = Size(size.width * 1.2f, size.height * 0.8f))
        }
        ArtScene.PEAK -> {
            drawCircle(sun, radius = unit * 0.12f, center = at(0.7f, 0.3f))
            shape(0.4f, -0.1f to 1f, 0.42f to 0.5f, 1.1f to 1f)
        }
    }
    palette.edge?.let { edge ->
        val w = DotSizes.outline.toPx()
        drawRect(edge, topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w), style = Stroke(w))
    }
}
