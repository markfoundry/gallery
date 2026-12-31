package com.markfoundry.gallery.ui.library

import androidx.compose.ui.unit.Dp
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.ToolStatus
import com.markfoundry.gallery.ui.theme.Spacing

/** One part of what follows the last photo on the Photos tab (layout A). */
enum class EndPart { MARKER, ALBUMS, COLLECTIONS, UTILITIES }

/** What the Albums part shows: tiles, placeholders while the albums are worked out, or the way to hidden ones. */
enum class AlbumsShow { TILES, PLACEHOLDERS, ALL_HIDDEN }

/** A row of the short Utilities part: the Vault and the Trash, with the status line their tool cards have. */
data class UtilityRow(val kind: Kind, val status: String?) {
    enum class Kind(val title: String) { VAULT("Vault"), TRASH("Trash") }
}

/** How the album button gets to the Albums: straight there, or an animated scroll when they are close. */
enum class JumpStep { JUMP, ANIMATE }

/** What the album button does: go to the Albums after the last photo, or open All albums when there is no grid. */
enum class AlbumButton { JUMP, ALL_ALBUMS }

/**
 * The decisions of the Photos tab's end content (layout A, docs/PLAN.md section 11): after the last photo an end
 * marker, then Albums, Collections and a short Utilities part (Vault, Trash); in a bottom-up grid the same parts sit
 * below the newest photos, as in iOS Photos. A part is left out only where the old Library tab left it out (no albums
 * at all; an empty Collections row). The top-bar album button goes there ([albumsRow], [jump]).
 */
object PhotosEnd {
    /** The Albums row shows this many tiles at most; See all opens every one. */
    const val ROW_ALBUMS = 10

    /** The album button animates when the Albums are within this many screens of what is on screen. */
    const val NEAR_SCREENS = 2

    /**
     * What the Albums part shows, or null for no Albums part: placeholders while [loading] (the list is derived a
     * moment after the library loads), the tiles when some are [visible], the way to the [hidden] ones when every album
     * is hidden.
     */
    fun albums(loading: Boolean, visible: Int, hidden: Int): AlbumsShow? = when {
        loading -> AlbumsShow.PLACEHOLDERS
        visible > 0 -> AlbumsShow.TILES
        hidden > 0 -> AlbumsShow.ALL_HIDDEN
        else -> null
    }

    /**
     * The parts in the order they show, top to bottom; Albums always comes first among the sections, so the album
     * button lands on it. A top-down grid marks the end of the photos after the oldest one. A bottom-up grid has no
     * marker: its newest photos end at the bottom of the screen and the sections follow, as in iOS Photos.
     */
    fun parts(albums: AlbumsShow?, collectionCards: Int, bottomUp: Boolean): List<EndPart> {
        val sections = buildList {
            if (albums != null) add(EndPart.ALBUMS)
            if (collectionCards > 0) add(EndPart.COLLECTIONS)
            add(EndPart.UTILITIES)
        }
        return if (bottomUp) sections else listOf(EndPart.MARKER) + sections
    }

    /** The grid row the album button goes to: the end content, the grid's last line in both directions. */
    fun albumsRow(rowCount: Int): Int = (rowCount - 1).coerceAtLeast(0)

    /**
     * Whether Back goes to where the grid was before the album button took it to the Albums, as it would from a screen:
     * only after such a jump ([jumped]) and while the Albums are still on screen ([lastVisible] is the last row shown).
     * Scrolled away from them by hand, Back is the tab's own again. Without this, Back after the button left the app.
     */
    fun backReturns(jumped: Boolean, lastVisible: Int, rowCount: Int): Boolean = jumped && rowCount > 0 && lastVisible >= albumsRow(rowCount)

    /**
     * The space above the parts. Bottom-up it is the bar's [clearance]: at the newest end the parts start at the bottom
     * edge of the screen, none of them under the bar, and scrolling down brings them up.
     */
    fun topSpace(bottomUp: Boolean, clearance: Dp): Dp = if (bottomUp) maxOf(clearance, Spacing.m) else Spacing.m

    /** How far into the end content the album button lands: the Albums heading at the top, the usual space above it. */
    fun albumsOffset(bottomUp: Boolean, clearance: Dp): Dp = topSpace(bottomUp, clearance) - Spacing.m

    /**
     * The album button: with photos on screen ([grid]) it goes to the Albums after the last one; with none ([empty]: no
     * photos yet, partial access with none chosen, or only screenshots while they are hidden) it opens All albums, the one way left to Hidden albums and New album. While
     * the library loads or cannot be read there is no button.
     */
    fun albumButton(grid: Boolean, empty: Boolean): AlbumButton? = when {
        grid -> AlbumButton.JUMP
        empty -> AlbumButton.ALL_ALBUMS
        else -> null
    }

    /** The first [ROW_ALBUMS] of the albums as All albums lists them (pinned first, then the chosen sort). */
    fun rowAlbums(visible: List<Album>): List<Album> = visible.take(ROW_ALBUMS)

    /**
     * Vault then Trash, always both. The Vault says only whether it is set up ([ToolStatus.vault]): never what it
     * holds, locked or not; the Trash says how many items wait there.
     */
    fun utilities(vaultSetUp: Boolean?, trashed: Int): List<UtilityRow> = listOf(
        UtilityRow(UtilityRow.Kind.VAULT, ToolStatus.vault(vaultSetUp)),
        UtilityRow(UtilityRow.Kind.TRASH, ToolStatus.trash(trashed)),
    )

    /**
     * How to reach row [target] from the rows on screen ([firstVisible] to [lastVisible], [visibleCount] of them): an
     * animated scroll within [NEAR_SCREENS] screens, a jump from further (a 40,000 photo library is far) or whenever
     * motion is [reduced].
     */
    fun jump(target: Int, firstVisible: Int, lastVisible: Int, visibleCount: Int, reduced: Boolean): JumpStep {
        val distance = when {
            target < firstVisible -> firstVisible - target
            target > lastVisible -> target - lastVisible
            else -> 0
        }
        return if (reduced || distance > visibleCount.coerceAtLeast(1) * NEAR_SCREENS) JumpStep.JUMP else JumpStep.ANIMATE
    }
}
