package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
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
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing

/** Black 55%: the lightest pill white text may sit on over any photo (4.7:1 on white, design 2.9). */
val BadgePill = Color.Black.copy(alpha = 0.55f)
private val PlainShadow = Color.Black.copy(alpha = 0.7f)
private val BadgeInset = 5.dp
private val PlayGlyph = 12.dp
private val HeartGlyph = 14.dp
private val PillPadStart = 4.dp
private val PillPadEnd = 7.dp
private val PillGap = 2.dp
private val PillPadVertical = 2.dp
private val CirclePad = 3.dp
private val ShadowOffset = 1.dp

/** Text on tile badges grows with the font up to 1.3 times (design 8), then stops. */
const val BADGE_MAX_FONT_SCALE = 1.3f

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
    val measurer: TextMeasurer,
    val text: TextStyle,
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
    val base = MaterialTheme.typography.labelSmall
    return remember(showVideo, showFavorite, style, play, heart, check, measurer, base, fontScale) {
        // Undo the part of the font scale above the cap, so the pill never outgrows a small tile.
        val cap = if (fontScale > BADGE_MAX_FONT_SCALE) BADGE_MAX_FONT_SCALE / fontScale else 1f
        val text = base.copy(color = Color.White, fontSize = base.fontSize * cap, lineHeight = 14.sp * cap)
        TileBadges(showVideo, showFavorite, style, play, heart, check, measurer, text)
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
internal fun DrawScope.drawTileBadges(box: Rect, badges: TileBadges, video: Boolean, favorite: Boolean, duration: TextLayoutResult?) {
    val inset = BadgeInset.toPx()
    val rtl = layoutDirection == LayoutDirection.Rtl
    if (video && badges.showVideo) {
        val glyph = PlayGlyph.toPx()
        val textW = duration?.size?.width?.toFloat() ?: 0f
        val textH = duration?.size?.height?.toFloat() ?: 0f
        val h = maxOf(glyph, textH) + PillPadVertical.toPx() * 2
        val w = if (duration != null) PillPadStart.toPx() + glyph + PillGap.toPx() + textW + PillPadEnd.toPx() else h
        val left = if (rtl) box.left + inset else box.right - inset - w
        val top = box.bottom - inset - h
        if (badges.style == BadgeStyle.PILL) {
            drawRoundRect(BadgePill, Offset(left, top), Size(w, h), CornerRadius(h / 2))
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
    if (favorite && badges.showFavorite) {
        val glyph = HeartGlyph.toPx()
        if (badges.style == BadgeStyle.PILL) {
            val d = glyph + CirclePad.toPx() * 2
            val left = if (rtl) box.right - inset - d else box.left + inset
            val top = box.bottom - inset - d
            drawCircle(BadgePill, d / 2, Offset(left + d / 2, top + d / 2))
            drawGlyph(badges.heart, left + CirclePad.toPx(), top + CirclePad.toPx(), glyph, Color.White)
        } else {
            val x = if (rtl) box.right - inset - glyph else box.left + inset
            drawShadowedGlyph(badges.heart, x, box.bottom - inset - glyph, glyph)
        }
    }
}

internal fun DrawScope.drawGlyph(painter: Painter, left: Float, top: Float, size: Float, color: Color, alpha: Float = 1f) {
    translate(left, top) {
        with(painter) { draw(Size(size, size), alpha = alpha, colorFilter = ColorFilter.tint(color)) }
    }
}

private fun DrawScope.drawShadowedGlyph(painter: Painter, left: Float, top: Float, size: Float) {
    drawGlyph(painter, left, top + ShadowOffset.toPx(), size, PlainShadow)
    drawGlyph(painter, left, top, size, Color.White)
}

/**
 * A badge as a composable, for places that are not tiles in a large grid (Trash "days left", "Pinned", "Keep",
 * "Best"): labelSmall on a pill. [warning] uses `errorContainer` (1 to 3 days left); otherwise black 55% and white.
 */
@Composable
fun MediaBadge(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, warning: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val container = if (warning) scheme.errorContainer else BadgePill
    val content = if (warning) scheme.onErrorContainer else Color.White
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PillGap),
        modifier = modifier
            .background(container, GalleryShape.full)
            .padding(horizontal = Spacing.s, vertical = PillPadVertical),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(Spacing.badgeIcon))
        Text(text, style = MaterialTheme.typography.labelSmall, color = content)
    }
}
