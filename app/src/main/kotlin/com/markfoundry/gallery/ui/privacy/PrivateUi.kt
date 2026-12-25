package com.markfoundry.gallery.ui.privacy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.ui.components.SegmentedListItem
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.settings.PageContext
import com.markfoundry.gallery.ui.settings.RowContent
import com.markfoundry.gallery.ui.settings.RowSurface
import com.markfoundry.gallery.ui.settings.SettingSwitch
import com.markfoundry.gallery.ui.theme.Spacing

/** The words of the private-folder screens, in one place (docs/PRIVATE-BLUR.md). */
object PrivateText {
    const val NOT_SECURITY = "Blur only hides thumbnails from a glance. The photos stay in their folders where other apps can see them. To lock photos away, use the Vault."
    const val ALBUM_ACTION = "Blur thumbnails"
    const val ALBUM_ACTION_OFF = "Unblur thumbnails"
    const val ALBUM_SUPPORT = "Hides pictures from a glance. Not security"

    fun foldersLine(count: Int): String = if (count == 1) "1 folder is blurred" else "$count folders are blurred"
    fun shownLine(shown: Boolean): String = if (shown) "Shown until you leave the app" else "Blurred again whenever you leave the app"
}

/** A folder's name for a list: its bucket name from [items], else the last part of its path. */
fun folderLabel(key: String, items: List<MediaItem>): String =
    items.firstOrNull { Albums.keyOf(it) == key }?.bucket?.takeIf { it.isNotEmpty() }
        ?: key.trimEnd('/').substringAfterLast('/').ifEmpty { key }

/**
 * The Library tab's row for blurred folders (only while some are blurred): how many, and a button that shows them for
 * this session (after the Vault's lock, [RevealGate]) or blurs them again. A slim row, not a card: it is a control, not
 * a feature.
 */
@Composable
fun PrivateRevealRow(folders: PrivateFolders, onShow: () -> Unit, onHide: () -> Unit, modifier: Modifier = Modifier) {
    val shown = folders.revealed
    SegmentedListItem(
        headline = PrivateText.foldersLine(folders.keys.size),
        shape = segmentShape(0, 1),
        supporting = PrivateText.shownLine(shown),
        icon = if (shown) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
        modifier = modifier,
        trailing = {
            TextButton(onClick = if (shown) onHide else onShow) { Text(dotCase(if (shown) "Blur again" else "Show")) }
        },
    )
}

/**
 * The "Blurred folders" card on Settings > Privacy: each blurred folder with Unblur, and "Show blurred folders" for
 * this session. Nothing is blurred yet: one line that says where to start.
 */
@Composable
fun PrivateFoldersRows(ctx: PageContext, flash: Boolean, onOpenVault: (() -> Unit)?) {
    val folders = PrivateBlur.current
    val keys = remember(folders.keys) { folders.keys.sorted() }
    val names = remember(keys, ctx.items) { keys.associateWith { folderLabel(it, ctx.items) } }
    var note by remember { mutableStateOf<String?>(null) }
    val gate = rememberRevealGate(onOpenVault) { note = it }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        if (keys.isEmpty()) {
            RowSurface(segmentShape(0, 1), highlight = flash) {
                RowContent("No folder is blurred", "Touch and hold a folder in Library and choose ${PrivateText.ALBUM_ACTION}", icon = Icons.Outlined.BlurOn)
            }
        } else {
            val rows = keys.size + 1
            keys.forEachIndexed { i, key ->
                SegmentedListItem(
                    headline = names.getValue(key),
                    shape = segmentShape(i, rows),
                    supporting = key.trimEnd('/').ifEmpty { null },
                    icon = Icons.Outlined.BlurOn,
                    trailing = { TextButton(onClick = { PrivateBlur.global.setBlurred(key, false) }) { Text(dotCase("Unblur")) } },
                )
            }
            val shown = folders.revealed
            RowSurface(
                segmentShape(rows - 1, rows),
                highlight = flash,
                onClick = {
                    note = null
                    if (shown) PrivateBlur.global.reveal(false) else gate.request { PrivateBlur.global.reveal(true) }
                },
                role = Role.Switch,
                semantics = { toggleableState = ToggleableState(shown) },
            ) {
                RowContent("Show blurred folders", note ?: PrivateText.shownLine(shown), icon = Icons.Outlined.Visibility) {
                    SettingSwitch(shown, enabled = true, onChange = null)
                }
            }
        }
        Text(
            PrivateText.NOT_SECURITY,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Spacing.xs, top = Spacing.xs),
        )
    }
}
