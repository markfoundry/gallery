package com.markfoundry.gallery.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.LastResult
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.CollectionKind
import com.markfoundry.gallery.domain.CollectionSummary
import com.markfoundry.gallery.domain.RowCard
import com.markfoundry.gallery.settings.TabNames
import com.markfoundry.gallery.ui.Route
import com.markfoundry.gallery.ui.albums.AlbumCover
import com.markfoundry.gallery.ui.albums.AlbumCoverPlaceholder
import com.markfoundry.gallery.ui.albums.CollectionsRow
import com.markfoundry.gallery.ui.albums.HiddenAlbumsRow
import com.markfoundry.gallery.ui.albums.LocalAlbumHub
import com.markfoundry.gallery.ui.albums.itemMotion
import com.markfoundry.gallery.ui.albums.rememberVaultSetUp
import com.markfoundry.gallery.ui.components.LocalBarClearance
import com.markfoundry.gallery.ui.components.SegmentedListItem
import com.markfoundry.gallery.ui.components.Tool
import com.markfoundry.gallery.ui.components.ToolGroup
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.AlbumRowSizes
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** "Recently added" moves with the clock, so the counts are kept for an hour at most. */
private const val HOUR_MS = 3_600_000L

/** Kept across visits (a new load is a new list): coming back to Photos does not count the library again. */
private val summariesOf = LastResult<List<MediaItem>, List<MediaItem>, List<CollectionSummary>> { v, t -> Albums.summaries(v, t) }

/** The line under the last photo (layout A): where the timeline ends and the Albums begin. */
internal const val END_OF_PHOTOS = "End of photos"
internal const val SEE_ALL = "See all"

/**
 * What follows the last photo on the Photos tab (layout A, [PhotosEnd]): the end marker, Albums (a row of the first
 * albums with See all), Collections and a short Utilities part (Vault, Trash). The grid composes this line only when
 * it lays it out (scrolled to, or the album button; [bottomUp], at once, as its top is under the bar), so nothing here
 * is read or counted before. Bottom-up it starts below the bar's clearance, so at the newest end nothing of it shows
 * under the bar and scrolling down brings the Albums up from the bottom edge. A long press on an album asks the tab
 * for its options sheet ([onOptions]); the sheet lives with the tab, not in this lazy line.
 */
@Composable
internal fun PhotosEndContent(
    vm: LibraryViewModel,
    bottomUp: Boolean,
    onOpenAlbum: (key: String) -> Unit,
    onOpenCollection: (CollectionKind) -> Unit,
    onOpenRoute: (route: String) -> Unit,
    onOptions: (Album) -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { OrganizeStores.albumPrefs(context) }
    val prefs by store.flow.collectAsStateWithLifecycle()
    val folders by vm.albums.collectAsStateWithLifecycle()
    val mine = LocalAlbumHub.current?.mine.orEmpty()
    val albums = remember(folders, mine) { folders + mine }
    val all by vm.items.collectAsStateWithLifecycle()
    val trashed by vm.trashed.collectAsStateWithLifecycle()
    val visible = remember(all, prefs.hidden) { Albums.visibleItems(all.orEmpty(), prefs.hidden) }
    // Counted off the main thread: bottom-up this line composes as Photos opens (a pass over every item). A kept count
    // shows at once; until then the Collections row has its Memories card, at the same height.
    val hour = System.currentTimeMillis() / HOUR_MS
    val summaries by produceState(summariesOf.peek(visible, trashed, hour).orEmpty(), visible, trashed, hour) {
        value = withContext(Dispatchers.Default) { summariesOf(visible, trashed, hour) }
    }
    val arranged = remember(albums, prefs) { Albums.arrange(albums, prefs) }
    val cards = remember(summaries, albums, prefs, visible) { Albums.row(summaries, Albums.rowAlbums(albums, prefs), visible.firstOrNull()) }
    val vaultSetUp = rememberVaultSetUp()
    val shows = PhotosEnd.albums(loading = folders.isEmpty() && !all.isNullOrEmpty(), visible = arranged.visible.size, hidden = arranged.hidden.size)

    val top = PhotosEnd.topSpace(bottomUp, LocalBarClearance.current)
    Column(Modifier.fillMaxWidth().padding(top = top, bottom = Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.l)) {
        for (part in PhotosEnd.parts(shows, cards.size, bottomUp)) {
            when (part) {
                EndPart.MARKER -> EndMarker()
                EndPart.ALBUMS -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    EndHeading("Albums", action = SEE_ALL to { onOpenRoute(Route.ALL_ALBUMS) })
                    when (shows) {
                        AlbumsShow.TILES -> AlbumsRow(PhotosEnd.rowAlbums(arranged.visible), prefs::nameOf, prefs::isPinned, onOpenAlbum, onOptions)
                        AlbumsShow.PLACEHOLDERS -> AlbumsRowPlaceholder()
                        AlbumsShow.ALL_HIDDEN, null -> HiddenAlbumsRow(onOpen = { onOpenRoute(Route.HIDDEN_ALBUMS) }, Modifier.padding(horizontal = Spacing.screenMargin))
                    }
                }
                EndPart.COLLECTIONS -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    EndHeading("Collections")
                    CollectionsRow(
                        cards = cards,
                        names = prefs,
                        onOpen = { card ->
                            when (card) {
                                is RowCard.Memories -> onOpenRoute(Route.MEMORIES)
                                is RowCard.Collection -> onOpenCollection(card.summary.kind)
                                is RowCard.PinnedAlbum -> onOpenAlbum(card.album.key)
                            }
                        },
                        onOptions = onOptions,
                    )
                }
                EndPart.UTILITIES -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    EndHeading(TabNames.UTILITIES)
                    UtilityRows(
                        PhotosEnd.utilities(vaultSetUp, trashed.size),
                        onOpen = { kind ->
                            when (kind) {
                                // As the Utilities tab's card does: set up a vault first, or open its lock.
                                UtilityRow.Kind.VAULT -> onOpenRoute(if (vaultSetUp == false) Route.VAULT_SETUP else Route.VAULT)
                                UtilityRow.Kind.TRASH -> onOpenCollection(CollectionKind.TRASH)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun EndMarker() {
    Text(
        dotCase(END_OF_PHOTOS),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.screenMargin),
    )
}

/** A section title (a heading for TalkBack), with a text button at its end when there is [action]. */
@Composable
private fun EndHeading(title: String, action: Pair<String, () -> Unit>? = null) {
    Row(Modifier.fillMaxWidth().padding(start = Spacing.screenMargin, end = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
        DotHeading(title, Modifier.weight(1f).padding(vertical = Spacing.s))
        if (action != null) {
            val (label, onClick) = action
            TextButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = "$label $title" }) { Text(dotCase(label)) }
        }
    }
}

@Composable
private fun AlbumsRow(albums: List<Album>, nameOf: (Album) -> String, pinned: (String) -> Boolean, onOpen: (String) -> Unit, onOptions: (Album) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = Spacing.screenMargin),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        items(albums, key = { it.key }) { album ->
            AlbumCover(
                album = album,
                name = nameOf(album),
                pinned = pinned(album.key),
                onClick = { onOpen(album.key) },
                onLongClick = { onOptions(album) },
                modifier = itemMotion().width(AlbumRowSizes.tile),
            )
        }
    }
}

/** Three tiles' worth of placeholders, as tall as the row they stand in for. */
@Composable
private fun AlbumsRowPlaceholder() {
    Row(Modifier.padding(horizontal = Spacing.screenMargin), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        repeat(PLACEHOLDER_TILES) { AlbumCoverPlaceholder(Modifier.width(AlbumRowSizes.tile)) }
    }
}

private const val PLACEHOLDER_TILES = 3

/** The Vault and Trash rows: a name and the short status their tool cards show. Dot: the tools' outlined group. */
@Composable
private fun UtilityRows(rows: List<UtilityRow>, onOpen: (UtilityRow.Kind) -> Unit) {
    val padded = Modifier.padding(horizontal = Spacing.screenMargin)
    if (LocalUiStyle.current.isDot) {
        ToolGroup(rows.map { Tool(it.kind.icon(), it.kind.title, it.status, onClick = { onOpen(it.kind) }) }, padded)
        return
    }
    Column(padded, verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        rows.forEachIndexed { i, row ->
            SegmentedListItem(
                headline = row.kind.title,
                shape = segmentShape(i, rows.size),
                icon = row.kind.icon(),
                onClick = { onOpen(row.kind) },
                trailing = row.status?.let { status ->
                    { Text(status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
                },
            )
        }
    }
}

private fun UtilityRow.Kind.icon() = when (this) {
    UtilityRow.Kind.VAULT -> Icons.Outlined.Lock
    UtilityRow.Kind.TRASH -> Icons.Outlined.Delete
}
