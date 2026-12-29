package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.markfoundry.gallery.ui.components.dot.DotFont
import com.markfoundry.gallery.ui.components.dot.DotText
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.tour.TourTarget
import com.markfoundry.gallery.ui.tour.tourTarget

/**
 * True where a tool card is one row of a list that opens a page (the cards under the Cleanup categories): it then ends in the chevron
 * the category rows above it have. Everywhere else (the Utilities grid) a tool card has none.
 */
val LocalToolCardIsRow = compositionLocalOf { false }

/**
 * A Utilities tool (People, Vault, Cleanup, Trash): a filled `surfaceContainer` card with a 40 dp icon well, a title and
 * a live status line ("3 items", "Locked"), padded 12 x 14, pressing to 0.97 (design 6.5).
 * Dot (DESIGN-DOT 5): the Utilities tab draws its tools as [ToolGroup], so a tool card only shows under Cleanup there, next to its outlined
 * category rows: it is drawn the same way, an outline with no fill, the row's title and status type, and the chevron.
 */
@Composable
fun ToolCard(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    status: String? = null,
    tone: WellTone = WellTone.SECONDARY,
) {
    val interaction = remember { MutableInteractionSource() }
    val dot = LocalUiStyle.current.isDot
    val chevron = LocalToolCardIsRow.current
    val scheme = MaterialTheme.colorScheme
    val content: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            IconWell(icon, tone = tone)
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = if (dot) MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium) else MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (status != null) {
                    // Design 8: supporting text wraps to two lines at large font sizes rather than cutting off.
                    Text(
                        status,
                        style = if (dot) MaterialTheme.typography.bodyMedium.monoIfDot() else MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (chevron) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = scheme.onSurfaceVariant)
        }
    }
    if (dot) {
        Surface(
            onClick = onClick,
            interactionSource = interaction,
            shape = containerShape(GalleryShape.l),
            color = containerFill(scheme.surfaceContainer),
            modifier = modifier.pressScale(interaction).dotOutlined(),
        ) { content() }
    } else {
        Card(
            onClick = onClick,
            interactionSource = interaction,
            shape = GalleryShape.l,
            colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainer),
            modifier = modifier.pressScale(interaction),
        ) { content() }
    }
}

/** One Utilities tool for [ToolGroup]. */
@Immutable
data class Tool(val icon: ImageVector, val title: String, val status: String?, val onClick: () -> Unit, val target: TourTarget? = null)

/**
 * The Dot form of the Utilities tools (DESIGN-DOT 5, "tool cards"): one outlined group of rows, each an outlined icon,
 * the mono name and the value at the end, a count in dot type ("3 items" shows "3") or the mono status ("LOCKED").
 * Each row is one button that speaks the name and the full status.
 */
@Composable
fun ToolGroup(tools: List<Tool>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        tools.forEachIndexed { i, t -> ToolRow(t, segmentShape(i, tools.size)) }
    }
}

@Composable
private fun ToolRow(tool: Tool, shape: Shape) {
    val scheme = MaterialTheme.colorScheme
    Surface(onClick = tool.onClick, shape = shape.forDot(), color = Color.Transparent, modifier = Modifier.fillMaxWidth().tourTarget(tool.target).dotSegmentOutline(shape)) {
        Row(
            Modifier
                .heightIn(min = LocalLookTokens.current.listItemMinHeight)
                .padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            IconWell(tool.icon)
            Text(
                tool.title.uppercase(),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clearAndSetSemantics { contentDescription = tool.title },
            )
            val status = tool.status ?: return@Row
            val count = toolCount(status)
            if (count != null) {
                DotText(count, DotType.small, color = scheme.onSurface, spoken = status, fallback = MaterialTheme.typography.labelLarge)
            } else {
                Text(
                    status.uppercase(),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = status },
                )
            }
        }
    }
}

/** The count a tool status leads with ("3 items" to "3", "1,204 people" to "1,204"), or null for words ("Locked"). */
internal fun toolCount(status: String): String? {
    val head = status.substringBefore(' ')
    return head.takeIf { it.isNotEmpty() && it.first().isDigit() && it.length <= COUNT_CHARS && DotFont.supports(it) }
}

private const val COUNT_CHARS = 6
