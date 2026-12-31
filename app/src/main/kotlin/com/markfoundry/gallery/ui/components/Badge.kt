package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.markfoundry.gallery.settings.BadgeStyle
import com.markfoundry.gallery.ui.theme.BadgeSizes
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/** Black 55%: the lightest pill white text may sit on over any photo (4.7:1 on white, design 2.9). */
private val BadgePill = Color.Black.copy(alpha = 0.55f)
private val PlainShadow = Color.Black.copy(alpha = 0.7f)
private val BadgeInset = BadgeSizes.inset
private val PlayGlyph = BadgeSizes.playGlyph
private val HeartGlyph = BadgeSizes.heartGlyph
private val PillPadStart = BadgeSizes.pillPadStart
private val PillPadEnd = BadgeSizes.pillPadEnd
private val PillGap = BadgeSizes.pillGap
private val PillPadVertical = BadgeSizes.pillPadVertical
private val CirclePad = BadgeSizes.circlePad
private val ShadowOffset = 1.dp
private val BackedUpGlyph = BadgeSizes.backedUpGlyph

/** The backup mark is quiet: a little under full white over its shadow, so it reads on a light and on a dark photo and does not shout. */
private const val BACKED_UP_ALPHA = 0.85f

// Dot (DESIGN-DOT 5, "Badges"): black 70% pills, an 11 dp play glyph, a 16 dp signal-red heart with a 2 dp shadow.
private val DotPill = Color.Black.copy(alpha = 0.7f)
private val DotPlayGlyph = BadgeSizes.dotPlayGlyph
private val DotHeartGlyph = BadgeSizes.dotHeartGlyph
private val DotHeartShadow = BadgeSizes.dotHeartShadow

/** Text on tile badges grows with the font up to 1.3 times (design 8), then stops. */
private const val BADGE_MAX_FONT_SCALE = 1.3f

/**
 * Everything a tile needs to draw its badges in its own draw pass (design 8: badges are not composables with their
 * own layers). One instance per grid; the painters are shared by every tile.
 */
@Immutable
internal class TileBadges(
    val showVideo: Boolean,
    val showFavorite: Boolean,
    val style: BadgeStyle,
    val play: Painter,
    val heart: Painter,
    val check: Painter,
    /** The backup mark: a cloud with a tick (docs/CLOUD_GRID.md, "Backup marks"). Not the cloud-only badge's plain cloud. */
    val backedUp: Painter,
    val measurer: TextMeasurer,
    val text: TextStyle,
    val dot: Boolean = false,
    val signal: Color = Color.Unspecified,
    /** formats: the "GIF" label, laid out once per grid (null: no GIF badge). */
    val gif: TextLayoutResult? = null,
)

@Composable
internal fun rememberTileBadges(
    showVideo: Boolean,
    showFavorite: Boolean,
    style: BadgeStyle,
    measurer: TextMeasurer,
    fontScale: Float,
): TileBadges {
    val play = rememberVectorPainter(Icons.Filled.PlayArrow)
    val heart = rememberVectorPainter(Icons.Filled.Favorite)
    val check = rememberVectorPainter(Icons.Filled.Check)
    val backedUp = rememberVectorPainter(Icons.Filled.CloudDone)
    val base = MaterialTheme.typography.labelSmall
    val dot = LocalUiStyle.current.isDot
    val signal = MaterialTheme.colorScheme.error
    return remember(showVideo, showFavorite, style, play, heart, check, backedUp, measurer, base, fontScale, dot, signal) {
        // Undo the part of the font scale above the cap, so the pill never outgrows a small tile.
        val cap = if (fontScale > BADGE_MAX_FONT_SCALE) BADGE_MAX_FONT_SCALE / fontScale else 1f
        val text = base.copy(color = Color.White, fontSize = base.fontSize * cap, lineHeight = 14.sp * cap)
        TileBadges(showVideo, showFavorite, style, play, heart, check, backedUp, measurer, text, dot, signal, gif = measurer.measure("GIF", text))
    }
}

/** Duration text laid out once per video tile; null when the tile is too small for it or the style has none. */
internal fun TileBadges.durationLayout(durationMs: Long, roomy: Boolean): TextLayoutResult? =
    if (!showVideo || style != BadgeStyle.PILL || !roomy) null else measurer.measure(formatDuration(durationMs), text)

/**
 * The video badge at the bottom end and the favourite at the bottom start of [box], each [BadgeInset] in (design 2.9).
 * PILL: a black 55% capsule (circle for the heart) behind white glyphs and the duration. PLAIN: white glyphs with a
 * small black shadow, no duration.
 */
internal fun DrawScope.drawTileBadges(
    box: Rect,
    badges: TileBadges,
    video: Boolean,
    favorite: Float,
    favoriteScale: Float,
    duration: TextLayoutResult?,
    gif: Boolean = false,
) {
    val inset = BadgeInset.toPx()
    val rtl = layoutDirection == LayoutDirection.Rtl
    // formats: a GIF says so where a video shows its play badge, under the same setting and style.
    val gifLabel = badges.gif
    if (gif && !video && badges.showVideo && gifLabel != null) {
        val textW = gifLabel.size.width.toFloat()
        val textH = gifLabel.size.height.toFloat()
        val h = textH + PillPadVertical.toPx() * 2
        val w = textW + PillPadEnd.toPx() * 2
        val left = if (rtl) box.left + inset else box.right - inset - w
        val top = box.bottom - inset - h
        if (badges.style == BadgeStyle.PILL) {
            drawRoundRect(if (badges.dot) DotPill else BadgePill, Offset(left, top), Size(w, h), CornerRadius(h / 2))
        } else {
            drawText(gifLabel, color = PlainShadow, topLeft = Offset(left + PillPadEnd.toPx(), top + (h - textH) / 2 + ShadowOffset.toPx()))
        }
        drawText(gifLabel, topLeft = Offset(left + PillPadEnd.toPx(), top + (h - textH) / 2))
    }
    if (video && badges.showVideo) {
        val glyph = (if (badges.dot) DotPlayGlyph else PlayGlyph).toPx()
        val textW = duration?.size?.width?.toFloat() ?: 0f
        val textH = duration?.size?.height?.toFloat() ?: 0f
        val h = maxOf(glyph, textH) + PillPadVertical.toPx() * 2
        val w = if (duration != null) PillPadStart.toPx() + glyph + PillGap.toPx() + textW + PillPadEnd.toPx() else h
        val left = if (rtl) box.left + inset else box.right - inset - w
        val top = box.bottom - inset - h
        if (badges.style == BadgeStyle.PILL) {
            drawRoundRect(if (badges.dot) DotPill else BadgePill, Offset(left, top), Size(w, h), CornerRadius(h / 2))
            val glyphLeft = if (duration != null) left + PillPadStart.toPx() else left + (w - glyph) / 2
            drawGlyph(badges.play, glyphLeft, top + (h - glyph) / 2, glyph, Color.White)
            if (duration != null) {
                drawText(duration, topLeft = Offset(glyphLeft + glyph + PillGap.toPx(), top + (h - textH) / 2))
            }
        } else {
            val x = if (rtl) box.left + inset else box.right - inset - glyph
            drawShadowedGlyph(badges.play, x, box.bottom - inset - glyph, glyph)
        }
    }
    if (favorite > 0f && badges.showFavorite && badges.dot) {
        // Dot: the heart is the one red thing on the grid, with no pill (open question 7).
        val glyph = DotHeartGlyph.toPx()
        val left = if (rtl) box.right - inset - glyph else box.left + inset
        val top = box.bottom - inset - glyph
        scale(favoriteScale, Offset(left + glyph / 2, top + glyph / 2)) {
            drawGlyph(badges.heart, left, top + DotHeartShadow.toPx(), glyph, Color.Black, favorite)
            drawGlyph(badges.heart, left, top, glyph, badges.signal, favorite)
        }
    } else if (favorite > 0f && badges.showFavorite) {
        val glyph = HeartGlyph.toPx()
        val d = if (badges.style == BadgeStyle.PILL) glyph + CirclePad.toPx() * 2 else glyph
        val left = if (rtl) box.right - inset - d else box.left + inset
        val top = box.bottom - inset - d
        scale(favoriteScale, Offset(left + d / 2, top + d / 2)) {
            if (badges.style == BadgeStyle.PILL) {
                drawCircle(BadgePill, d / 2, Offset(left + d / 2, top + d / 2), alpha = favorite)
                drawGlyph(badges.heart, left + CirclePad.toPx(), top + CirclePad.toPx(), glyph, Color.White, favorite)
            } else {
                drawShadowedGlyph(badges.heart, left, top, glyph, favorite)
            }
        }
    }
}

/**
 * The backup mark at the top end of [box], [BadgeInset] in: a small white cloud with a tick over its own shadow, no pill. The bottom
 * corners are the favourite's and the video's, the top start is the selection ring's. Drawn in the tile's own pass: no node, no layout.
 */
internal fun DrawScope.drawBackedUpMark(box: Rect, badges: TileBadges) {
    val inset = BadgeInset.toPx()
    val glyph = BackedUpGlyph.toPx()
    val left = if (layoutDirection == LayoutDirection.Rtl) box.left + inset else box.right - inset - glyph
    drawShadowedGlyph(badges.backedUp, left, box.top + inset, glyph, BACKED_UP_ALPHA)
}

/** How long a favourite heart takes to pop in or out. */
internal const val HEART_POP_MS = 260

/**
 * The heart's scale at [amount] of the way in (0 hidden, 1 shown): from half size up to 1.3 by 60%, then back to 1
 * (design 7.8, "heart 1 to 1.3 to 1"). Going out it runs backwards. Under reduced motion it stays at 1 and only fades.
 */
fun heartPop(amount: Float, reduced: Boolean = false): Float {
    if (reduced) return 1f
    val a = amount.coerceIn(0f, 1f)
    return if (a <= HEART_PEAK_AT) {
        HEART_FROM + (HEART_PEAK - HEART_FROM) * (a / HEART_PEAK_AT)
    } else {
        HEART_PEAK + (1f - HEART_PEAK) * ((a - HEART_PEAK_AT) / (1f - HEART_PEAK_AT))
    }
}

private const val HEART_FROM = 0.5f
internal const val HEART_PEAK = 1.3f
private const val HEART_PEAK_AT = 0.6f

internal fun DrawScope.drawGlyph(painter: Painter, left: Float, top: Float, size: Float, color: Color, alpha: Float = 1f) {
    translate(left, top) {
        with(painter) { draw(Size(size, size), alpha = alpha, colorFilter = ColorFilter.tint(color)) }
    }
}

private fun DrawScope.drawShadowedGlyph(painter: Painter, left: Float, top: Float, size: Float, alpha: Float = 1f) {
    drawGlyph(painter, left, top + ShadowOffset.toPx(), size, PlainShadow, alpha)
    drawGlyph(painter, left, top, size, Color.White, alpha)
}

/**
 * A badge as a composable, for places that are not tiles in a large grid (Trash "days left", "Pinned", "Keep",
 * "Best"): labelSmall on a pill. [warning] uses `errorContainer` (1 to 3 days left); otherwise black 55% and white.
 * Dot: mono capitals on black 70%, and a warning is the signal fill.
 */
@Composable
fun MediaBadge(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, warning: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val dot = LocalUiStyle.current.isDot
    val container = when {
        warning && dot -> scheme.error
        warning -> scheme.errorContainer
        dot -> DotPill
        else -> BadgePill
    }
    val content = when {
        warning && dot -> scheme.onError
        warning -> scheme.onErrorContainer
        else -> Color.White
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PillGap),
        modifier = modifier
            .background(container, GalleryShape.full)
            .padding(horizontal = Spacing.s, vertical = PillPadVertical),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(Spacing.badgeIcon))
        Text(if (dot) text.uppercase() else text, style = MaterialTheme.typography.labelSmall, color = content)
    }
}
