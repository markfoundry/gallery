package com.markfoundry.gallery.ui.albums

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.launch

/** The exact explanation of design 5.18: hiding is not a privacy feature. */
const val HIDDEN_ALBUMS_EXPLANATION = "Hidden albums stay on this phone and other apps can still see them. To lock photos away, use the Vault."

/**
 * Hidden albums (design 5.18): an honest explanation, then every hidden folder with an Unhide button. Tapping a row
 * opens the album; unhiding collapses the row and offers Undo.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HiddenAlbumsScreen(vm: LibraryViewModel, onOpenAlbum: (key: String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { OrganizeStores.albumPrefs(context) }
    val prefs by store.flow.collectAsStateWithLifecycle()
    val folders by vm.albums.collectAsStateWithLifecycle()
    // Albums the user made can be hidden too (their photos stay in the timeline: they still live in their folders).
    val mine = LocalAlbumHub.current?.mine.orEmpty()
    val hidden = remember(folders, mine, prefs) { Albums.arrange(folders + mine, prefs).hidden }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = { PushedTopBar("Hidden albums", onBack, scroll) },
    ) { padding ->
        if (hidden.isEmpty()) {
            EmptyState(Icons.Outlined.VisibilityOff, "No hidden albums", Modifier.padding(padding).appear(), body = HIDDEN_ALBUMS_EXPLANATION)
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = Spacing.screenMargin,
                end = Spacing.screenMargin,
                top = padding.calculateTopPadding(),
                bottom = barClearance() + Spacing.m,
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
        ) {
            item(key = "explanation") {
                Text(
                    HIDDEN_ALBUMS_EXPLANATION,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = Spacing.xs, end = Spacing.xs, bottom = Spacing.m),
                )
            }
            itemsIndexed(hidden, key = { _, a -> a.key }) { i, album ->
                val name = prefs.nameOf(album)
                ThumbRow(
                    headline = name,
                    supporting = SizeFormat.count(album.count),
                    shape = segmentShape(i, hidden.size),
                    onClick = { onOpenAlbum(album.key) },
                    leading = { AlbumThumb(album.cover, thumbPx(OrganizeSizes.listThumb), ListThumbShape) },
                    trailing = {
                        FilledTonalButton(
                            onClick = {
                                val before = prefs
                                store.update { it.unhide(album.key) }
                                scope.launch {
                                    snackbar.currentSnackbarData?.dismiss()
                                    val r = snackbar.showSnackbar("$name is back in Library", actionLabel = "Undo", duration = SnackbarDuration.Long)
                                    if (r == SnackbarResult.ActionPerformed) store.update { it.restore(album.key, before) }
                                }
                            },
                            modifier = Modifier.semantics { contentDescription = "Unhide $name" },
                        ) { Text(dotCase("Unhide")) }
                    },
                    modifier = itemMotion(),
                )
            }
        }
    }
}
