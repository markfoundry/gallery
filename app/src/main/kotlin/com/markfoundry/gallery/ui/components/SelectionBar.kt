package com.markfoundry.gallery.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.AppSettings

/**
 * Replaces the screen's top bar while photos are selected. [items] is the list the selection was made in.
 * [onTrashed] gets what was just moved to the trash (for an Undo snackbar, see [rememberTrashUndo]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionBar(
    selection: SelectionState,
    items: List<MediaItem>,
    settings: AppSettings,
    actions: MediaActions,
    modifier: Modifier = Modifier,
    onTrashed: (List<MediaItem>) -> Unit = {},
) {
    TopAppBar(
        modifier = modifier,
        title = { SelectionCount(selection) },
        navigationIcon = { ClearSelectionButton(selection) },
        actions = { SelectionActions(selection, items, settings, actions, onTrashed) },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    )
}

@Composable
fun ClearSelectionButton(selection: SelectionState) {
    IconButton(onClick = selection::clear) { Icon(Icons.Rounded.Close, contentDescription = "Clear selection") }
}

/** "12 selected", with the number rolling up or down as it changes. */
@Composable
fun SelectionCount(selection: SelectionState, modifier: Modifier = Modifier, style: TextStyle? = null) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        AnimatedContent(
            targetState = selection.count,
            transitionSpec = {
                val up = targetState > initialState
                (slideInVertically(tween(180)) { if (up) it / 2 else -it / 2 } + fadeIn(tween(180)))
                    .togetherWith(slideOutVertically(tween(150)) { if (up) -it / 2 else it / 2 } + fadeOut(tween(120)))
                    .using(SizeTransform(clip = false))
            },
            label = "count",
        ) { n ->
            if (style != null) Text("$n", style = style) else Text("$n")
        }
        if (style != null) Text(" selected", style = style) else Text(" selected")
    }
}

/**
 * Share, favorite (filled when every selected item already is one; tapping removes it then), trash,
 * and an overflow with select all / deselect all. Emits icon buttons into the caller's row.
 */
@Composable
fun SelectionActions(
    selection: SelectionState,
    items: List<MediaItem>,
    settings: AppSettings,
    actions: MediaActions,
    onTrashed: (List<MediaItem>) -> Unit = {},
) {
    val allFavorite by remember(items, selection) {
        derivedStateOf {
            val s = selection.ids
            s.isNotEmpty() && items.none { it.id in s && !it.favorite }
        }
    }
    val allSelected by remember(items, selection) { derivedStateOf { selection.isAllSelected(items) } }
    var menu by remember { mutableStateOf(false) }

    IconButton(onClick = { actions.share(selection.selected(items), settings.stripLocationOnShare) }) {
        Icon(Icons.Rounded.Share, contentDescription = "Share")
    }
    IconButton(onClick = { actions.setFavorite(selection.selected(items), favorite = !allFavorite) }) {
        Crossfade(allFavorite, animationSpec = tween(180), label = "favorite") { fav ->
            Icon(
                if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = if (fav) "Remove from favorites" else "Add to favorites",
            )
        }
    }
    IconButton(onClick = {
        val chosen = selection.selected(items)
        actions.trash(chosen)
        selection.clear()
        onTrashed(chosen)
    }) { Icon(Icons.Outlined.Delete, contentDescription = "Move to trash") }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "More options") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (allSelected) {
                DropdownMenuItem(
                    text = { Text("Deselect all") },
                    leadingIcon = { Icon(Icons.Rounded.Deselect, contentDescription = null) },
                    onClick = {
                        menu = false
                        selection.clear()
                    },
                )
            } else {
                DropdownMenuItem(
                    text = { Text("Select all") },
                    leadingIcon = { Icon(Icons.Rounded.SelectAll, contentDescription = null) },
                    onClick = {
                        menu = false
                        selection.selectAll(items)
                    },
                )
            }
        }
    }
}
