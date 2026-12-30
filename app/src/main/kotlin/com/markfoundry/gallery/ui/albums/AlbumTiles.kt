package com.markfoundry.gallery.ui.albums

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.RowCard
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ui.components.CoverCard
import com.markfoundry.gallery.ui.components.DOT_PILL_ALPHA
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.thumbs.MediaThumb

/** A section the eye sees but TalkBack should still announce: "Collections", "Tools" (design 5.16). */
internal fun Modifier.hiddenHeading(name: String) = semantics { heading(); contentDescription = name }

/**
 * The Collections row (design 5.16): Memories, the smart collections and the albums added to it, as cover cards in a
 * row that reaches the screen edges ([bleed]: how far its parent is padded on each side). A long press on an added
 * album opens its options ([onOptions]).
 */
@Composable
internal fun CollectionsRow(
    cards: List<RowCard>,
    names: AlbumPrefs,
    onOpen: (RowCard) -> Unit,
    onOptions: (Album) -> Unit,
    modifier: Modifier = Modifier,
    bleed: Dp = 0.dp,
) {
    // The card grows with the text size, so "Memories" and "Screenshots" are not cut to "Memori..." at 1.3x or more.
    val cardSize = OrganizeSizes.collectionCard * LocalDensity.current.fontScale.coerceIn(1f, 2f)
    val px = thumbPx(cardSize)
    Column(modifier) {
        LazyRow(
            modifier = Modifier.bleedHorizontally(bleed),
            contentPadding = PaddingValues(horizontal = Spacing.screenMargin),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            items(cards, key = { it.key }) { card ->
                // Dot style: the caption sits under the square photo, so only the width is fixed.
                val dot = LocalUiStyle.current.isDot
                val size = itemMotion().then(if (dot) Modifier.width(cardSize) else Modifier.size(cardSize))
                when (card) {
                    is RowCard.Memories -> CoverCard("Memories", MediaThumb.of(card.cover, px), onClick = { onOpen(card) }, modifier = size)
                    is RowCard.Collection -> {
                        val s = card.summary
                        val cover = s.cover
                        if (cover == null && dot) {
                            CoverCard(s.kind.title, null, onClick = { onOpen(card) }, subtitle = SizeFormat.count(s.count), modifier = size) {
                                Icon(Icons.Outlined.FavoriteBorder, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
                            }
                        } else if (cover == null) {
                            EmptyCollectionCard(s.kind.title, Icons.Outlined.FavoriteBorder, onClick = { onOpen(card) }, modifier = size)
                        } else {
                            CoverCard(s.kind.title, MediaThumb.of(cover, px), onClick = { onOpen(card) }, subtitle = SizeFormat.count(s.count), modifier = size)
                        }
                    }
                    is RowCard.PinnedAlbum -> {
                        val cover = card.album.cover
                        val options = { onOptions(card.album) }
                        if (cover != null) {
                            CoverCard(
                                names.nameOf(card.album),
                                MediaThumb.of(cover, px),
                                onClick = { onOpen(card) },
                                subtitle = SizeFormat.count(card.album.count),
                                onLongClick = options,
                                onLongClickLabel = ALBUM_OPTIONS,
                                modifier = size,
                            )
                        } else if (dot) {
                            CoverCard(names.nameOf(card.album), null, onClick = { onOpen(card) }, subtitle = SizeFormat.count(card.album.count), onLongClick = options, onLongClickLabel = ALBUM_OPTIONS, modifier = size) {
                                Icon(Icons.Outlined.PhotoAlbum, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
                            }
                        } else {
                            EmptyCollectionCard(names.nameOf(card.album), Icons.Outlined.PhotoAlbum, onClick = { onOpen(card) }, onLongClick = options, modifier = size)
                        }
                    }
                }
            }
        }
    }
}

/** TalkBack's name for a long press on an album card (album tiles and the Collections row). */
internal const val ALBUM_OPTIONS = "Album options"

/**
 * Favorites with nothing in it yet: an outlined heart on the tonal container and "0" (design 5.16). An album of the
 * user's own added to the row that has nothing in it now shows the same way, with the album icon.
 */
@Composable
private fun EmptyCollectionCard(title: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .pressScale(interaction)
            .clip(GalleryShape.l)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .combinedClickable(interaction, ripple(), role = Role.Button, onClick = onClick, onLongClick = onLongClick, onLongClickLabel = if (onLongClick != null) ALBUM_OPTIONS else null, hapticFeedbackEnabled = false)
            .semantics(mergeDescendants = true) { contentDescription = "$title, 0" },
    ) {
        // The icon takes what the label leaves; at very large font sizes the label needs the card, so the icon goes
        // (design 8: nothing overlaps).
        Column(Modifier.fillMaxSize().padding(Spacing.sm)) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (LocalDensity.current.fontScale <= LARGE_FONT) Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("0", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Above this font scale an empty card shows only its label (design 8: 1.5 is the size every layout is drawn for). */
private const val LARGE_FONT = 1.5f

/**
 * An album tile: a square cover with the album corner, a "Pinned" pill, the name and count under it. An album the
 * user made carries a small badge at the top end, and its icon where the cover is while it is empty. Dot
 * (DESIGN-DOT 5, "Cover cards"): square, name and count in mono capitals under the photo. The one tile of every
 * album list (All albums, the Photos tab's Albums row).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AlbumCover(album: Album, name: String, pinned: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    val corner = LocalLookTokens.current.albumCorner
    val motion = LocalMotion.current
    val interaction = remember { MutableInteractionSource() }
    val px = thumbPx(OrganizeSizes.albumThumb)
    val dot = LocalUiStyle.current.isDot
    Column(
        modifier
            .pressScale(interaction)
            // The cover's corner on top only: a large album corner would clip the count under the name.
            .clip(if (dot) RectangleShape else RoundedCornerShape(topStart = corner, topEnd = corner, bottomStart = Corners.s, bottomEnd = Corners.s))
            .combinedClickable(interaction, ripple(), onClick = onClick, onLongClick = onLongClick, onLongClickLabel = ALBUM_OPTIONS, hapticFeedbackEnabled = false)
            .semantics(mergeDescendants = true) { contentDescription = Albums.describe(name, album.count, pinned, virtual = album.virtual) },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceContainer)) {
            val cover = album.cover
            if (cover != null) {
                // A new cover cross-fades in (a chosen cover, or the newest photo after a change).
                AnimatedContent(cover, transitionSpec = { motion.fadeThrough() }, contentKey = { it.id }, label = "albumCover") { shown ->
                    AsyncImage(model = MediaThumb.of(shown, px), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            } else {
                Icon(Icons.Outlined.PhotoAlbum, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
            }
            if (album.virtual) OwnAlbumBadge(Modifier.align(Alignment.TopEnd).padding(Spacing.s))
            // The plain overload: this Box sits in a Column, whose scoped AnimatedVisibility would otherwise win.
            androidx.compose.animation.AnimatedVisibility(
                visible = pinned,
                modifier = Modifier.align(Alignment.TopStart).padding(Spacing.s),
                enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = PILL_FROM_SCALE),
                exit = fadeOut(motion.effects()) + scaleOut(motion.spatialFast(), targetScale = PILL_FROM_SCALE),
            ) { Pill("Pinned") }
        }
        Text(
            dotCase(name),
            style = if (dot) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = Spacing.xs / 2, end = Spacing.xs / 2, top = Spacing.s),
        )
        Text(
            dotCase(SizeFormat.count(album.count)),
            style = if (dot) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = Spacing.xs / 2),
        )
    }
}

/** Pills pop in from this scale (design 7: small parts with `spatialFast`). */
private const val PILL_FROM_SCALE = 0.6f

/** The mark of an album the user made: a small album icon on the dark capsule of the pills over photos. */
@Composable
private fun OwnAlbumBadge(modifier: Modifier = Modifier) {
    Box(
        modifier
            .background(Color.Black.copy(alpha = if (LocalUiStyle.current.isDot) DOT_PILL_ALPHA else 0.55f), GalleryShape.full)
            .padding(OrganizeSizes.pillVertical + OrganizeSizes.hairline),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.PhotoAlbum, contentDescription = null, tint = Color.White, modifier = Modifier.size(Spacing.badgeIcon + Spacing.xs))
    }
}

@Composable
internal fun AlbumPlaceholder(modifier: Modifier = Modifier) {
    val corner = LocalLookTokens.current.albumCorner
    Column(modifier) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceContainer))
        Box(Modifier.padding(top = Spacing.s).fillMaxWidth(0.6f).height(Spacing.sm).clip(GalleryShape.full).background(MaterialTheme.colorScheme.surfaceContainer))
    }
}

/**
 * An [AlbumCover] while the albums are worked out: the square and two blank lines in the tile's own type, so a row of
 * them is exactly as tall as the tiles that replace them.
 */
@Composable
internal fun AlbumCoverPlaceholder(modifier: Modifier = Modifier) {
    val corner = LocalLookTokens.current.albumCorner
    val dot = LocalUiStyle.current.isDot
    Column(modifier.clearAndSetSemantics { }) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceContainer))
        Text(" ", style = if (dot) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.padding(top = Spacing.s))
        Text(" ", style = if (dot) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall, maxLines = 1)
    }
}

/** White text on a black 55% capsule, for labels over photos ("Pinned", days left); Dot: mono capitals on 70%. */
@Composable
internal fun Pill(text: String, modifier: Modifier = Modifier, container: Color = Color.Black.copy(alpha = if (LocalUiStyle.current.isDot) DOT_PILL_ALPHA else 0.55f), content: Color = Color.White) {
    Text(
        dotCase(text),
        style = MaterialTheme.typography.labelSmall,
        color = content,
        maxLines = 1,
        modifier = modifier
            .background(container, GalleryShape.full)
            .padding(horizontal = Spacing.s, vertical = OrganizeSizes.pillVertical),
    )
}

/** Lets a horizontal row reach the screen edges although its parent is padded by [padding] on each side. */
internal fun Modifier.bleedHorizontally(padding: Dp): Modifier = layout { measurable, constraints ->
    val extra = padding.roundToPx() * 2
    val width = constraints.maxWidth + extra
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
}

/** Corner of thumbnails in list rows (design 2.5: small thumbnails in lists are 10). */
internal val ListThumbShape = RoundedCornerShape(Corners.thumb)
