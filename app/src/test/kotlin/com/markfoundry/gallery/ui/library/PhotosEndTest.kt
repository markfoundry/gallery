package com.markfoundry.gallery.ui.library

import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.testItem
import com.markfoundry.gallery.ui.albums.HIDDEN_ALBUMS_ROW
import com.markfoundry.gallery.ui.components.RowsWithEnds
import com.markfoundry.gallery.ui.theme.Spacing
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Layout A: what follows the last photo on the Photos tab, and how the album button gets there. */
class PhotosEndTest {
    @Test
    fun theAlbumsPartShowsTilesPlaceholdersOrTheWayToHiddenOnes() {
        assertEquals(AlbumsShow.TILES, PhotosEnd.albums(loading = false, visible = 3, hidden = 1))
        assertEquals(AlbumsShow.PLACEHOLDERS, PhotosEnd.albums(loading = true, visible = 0, hidden = 0))
        // Every album hidden: the part stays, so Hidden albums can still be reached from Photos.
        assertEquals(AlbumsShow.ALL_HIDDEN, PhotosEnd.albums(loading = false, visible = 0, hidden = 2))
        assertNull(PhotosEnd.albums(loading = false, visible = 0, hidden = 0))
    }

    @Test
    fun aNormalLibraryHasEveryPartWithTheMarkerNextToThePhotos() {
        assertEquals(
            listOf(EndPart.MARKER, EndPart.ALBUMS, EndPart.COLLECTIONS, EndPart.UTILITIES),
            PhotosEnd.parts(AlbumsShow.TILES, collectionCards = 4, bottomUp = false),
        )
        // Bottom-up the sections sit below the newest photos, as in iOS Photos: no marker, the Albums first.
        assertEquals(
            listOf(EndPart.ALBUMS, EndPart.COLLECTIONS, EndPart.UTILITIES),
            PhotosEnd.parts(AlbumsShow.TILES, collectionCards = 4, bottomUp = true),
        )
    }

    @Test
    fun theAlbumButtonGoesToTheEndContentInBothDirections() {
        // The end content is the grid's last line either way: after the oldest photo, or below the newest ones.
        val base = listOf<Row>(Row.Tile(testItem(1)), Row.Tile(testItem(2)))
        for (bottomUp in listOf(false, true)) {
            val rows = RowsWithEnds(base, top = true, end = true, bottomUp = bottomUp)
            assertEquals("bottomUp=$bottomUp", Row.End, rows[PhotosEnd.albumsRow(rows.size)])
        }
        assertEquals(0, PhotosEnd.albumsRow(0))
    }

    @Test
    fun bottomUpTheSectionsStartBelowTheBarAndTheButtonLandsOnTheAlbumsHeading() {
        val bar = 130.dp
        // At the newest end the parts start at the screen's bottom edge: the space above them is the bar's clearance.
        assertEquals(bar, PhotosEnd.topSpace(bottomUp = true, clearance = bar))
        assertEquals(Spacing.m, PhotosEnd.topSpace(bottomUp = true, clearance = 0.dp))
        assertEquals(Spacing.m, PhotosEnd.topSpace(bottomUp = false, clearance = bar))
        // The album button skips that space, leaving the usual margin above the heading; top-down it lands on the marker.
        assertEquals(bar - Spacing.m, PhotosEnd.albumsOffset(bottomUp = true, clearance = bar))
        assertEquals(0.dp, PhotosEnd.albumsOffset(bottomUp = false, clearance = bar))
    }

    @Test
    fun partsWithNothingInThemAreLeftOutButUtilitiesAlwaysShow() {
        assertEquals(listOf(EndPart.MARKER, EndPart.UTILITIES), PhotosEnd.parts(null, collectionCards = 0, bottomUp = false))
        assertEquals(listOf(EndPart.MARKER, EndPart.ALBUMS, EndPart.UTILITIES), PhotosEnd.parts(AlbumsShow.ALL_HIDDEN, collectionCards = 0, bottomUp = false))
        assertEquals(listOf(EndPart.COLLECTIONS, EndPart.UTILITIES), PhotosEnd.parts(null, collectionCards = 1, bottomUp = true))
    }

    @Test
    fun theUtilitiesPartIsTheVaultThenTheTrashAndTheVaultNeverSaysWhatItHolds() {
        val locked = PhotosEnd.utilities(vaultSetUp = true, trashed = 0)
        assertEquals(listOf(UtilityRow.Kind.VAULT, UtilityRow.Kind.TRASH), locked.map { it.kind })
        assertEquals(listOf("Vault", "Trash"), locked.map { it.kind.title })
        assertEquals("Locked", locked[0].status)
        assertEquals("Empty", locked[1].status)
        assertEquals("Not set up", PhotosEnd.utilities(vaultSetUp = false, trashed = 0)[0].status)
        // Not known yet: no line rather than a guess; the Trash still counts.
        val unknown = PhotosEnd.utilities(vaultSetUp = null, trashed = 1_204)
        assertNull(unknown[0].status)
        assertEquals(SizeFormat.items(1_204), unknown[1].status)
        for (trashed in listOf(0, 7, 40_000)) {
            val vault = PhotosEnd.utilities(vaultSetUp = true, trashed = trashed)[0].status.orEmpty()
            assertTrue("the Vault line has no number: $vault", vault.none { it.isDigit() })
        }
    }

    @Test
    fun theAlbumsRowShowsTheFirstTenInTheirOrder() {
        val albums = (1..14).map { Album("k$it", "A$it", "A$it/", listOf(testItem(it.toLong()))) }
        assertEquals(albums.take(10), PhotosEnd.rowAlbums(albums))
        assertEquals(albums.take(3), PhotosEnd.rowAlbums(albums.take(3)))
    }

    @Test
    fun theAlbumButtonJumpsFromFarAwayAndAnimatesWhenClose() {
        // 40,000 photos and their headers, 30 rows on screen at the top: far away, so one jump.
        assertEquals(JumpStep.JUMP, PhotosEnd.jump(target = 41_500, firstVisible = 0, lastVisible = 29, visibleCount = 30, reduced = false))
        // Within two screens: an animated scroll.
        assertEquals(JumpStep.ANIMATE, PhotosEnd.jump(target = 41_500, firstVisible = 41_420, lastVisible = 41_449, visibleCount = 30, reduced = false))
        assertEquals(JumpStep.ANIMATE, PhotosEnd.jump(target = 41_500, firstVisible = 41_450, lastVisible = 41_500, visibleCount = 51, reduced = false))
        assertEquals(JumpStep.JUMP, PhotosEnd.jump(target = 41_500, firstVisible = 41_430, lastVisible = 41_439, visibleCount = 10, reduced = false))
        // Bottom-up the Albums are row 0, above what is on screen.
        assertEquals(JumpStep.ANIMATE, PhotosEnd.jump(target = 0, firstVisible = 40, lastVisible = 69, visibleCount = 30, reduced = false))
        assertEquals(JumpStep.JUMP, PhotosEnd.jump(target = 0, firstVisible = 41_000, lastVisible = 41_029, visibleCount = 30, reduced = false))
        // Reduced motion (or animations off in the system) never animates.
        assertEquals(JumpStep.JUMP, PhotosEnd.jump(target = 41_500, firstVisible = 41_450, lastVisible = 41_500, visibleCount = 51, reduced = true))
    }

    @Test
    fun theAlbumButtonJumpsWithPhotosOnScreenAndOpensAllAlbumsWithNone() {
        assertEquals(AlbumButton.JUMP, PhotosEnd.albumButton(grid = true, empty = false))
        // No photos on screen (none yet, none chosen, only hidden screenshots): no end content; All albums still leads to Hidden albums.
        assertEquals(AlbumButton.ALL_ALBUMS, PhotosEnd.albumButton(grid = false, empty = true))
        // Loading, or the library could not be read.
        assertNull(PhotosEnd.albumButton(grid = false, empty = false))
    }

    @Test
    fun theEndContentComesOnlyWithTheGridAndTheButtonFollowsTheState() {
        val code = SourceScan.code(File(SourceScan.main, "ui/library/PhotosTab.kt"))
        // One button, its action from the state; the grid is the one place the end content goes.
        val state = """when \(PhotosEnd\.albumButton\(grid = content == Content\.GRID, empty = content == Content\.EMPTY\)\) \{"""
        assertEquals(1, Regex(state).findAll(code).count())
        assertEquals(1, Regex("""AlbumButton\.JUMP -> ToolbarIconButton\(ToolbarAction\(ALBUMS_BUTTON, [^\n]*jumpToAlbums\(""").findAll(code).count())
        assertEquals(1, Regex("""AlbumButton\.ALL_ALBUMS -> ToolbarIconButton\(ToolbarAction\(ALBUMS_BUTTON, [^\n]*onOpenRoute\(Route\.ALL_ALBUMS\)""").findAll(code).count())
        assertEquals(1, Regex("""endContent = endContent""").findAll(code).count())
        assertEquals(1, Regex("""Content\.GRID -> MediaGrid\(""").findAll(code).count())
        assertEquals("Albums", ALBUMS_BUTTON)
    }

    @Test
    fun theWayToHiddenAlbumsSaysNotHowManyThereAre() {
        // Review tabs-a P2-3: the row is on the main timeline's page now, so it keeps the way in and drops the number.
        assertEquals("Hidden albums", HIDDEN_ALBUMS_ROW)
        val row = SourceScan.code(File(SourceScan.main, "ui/albums/AllAlbumsScreen.kt"))
        assertTrue(row.contains("internal fun HiddenAlbumsRow(onOpen: () -> Unit, modifier: Modifier = Modifier) {\n    SegmentedListItem(\n        headline = HIDDEN_ALBUMS_ROW,"))
        for (path in listOf("ui/albums/AllAlbumsScreen.kt", "ui/library/PhotosEndContent.kt")) {
            val code = SourceScan.code(File(SourceScan.main, path))
            assertEquals(path, 1, Regex("""HiddenAlbumsRow\(onOpen = \{ onOpenRoute\(Route\.HIDDEN_ALBUMS\) \}""").findAll(code).count())
            assertTrue(path, !code.contains("Hidden albums ("))
        }
    }

    @Test
    fun theEndContentIsWiredToItsRules() {
        // Review tabs-a P3-7: each promise above fails a test if the screen stops using its rule.
        fun code(path: String) = SourceScan.code(File(SourceScan.main, path))
        val end = code("ui/library/PhotosEndContent.kt")
        assertEquals("only visible albums show", 1, Regex("""PhotosEnd\.rowAlbums\(arranged\.visible\)""").findAll(end).count())
        assertEquals(1, Regex("""PhotosEnd\.albums\(loading = [^\n]*visible = arranged\.visible\.size, hidden = arranged\.hidden\.size\)""").findAll(end).count())
        assertEquals(1, Regex("""for \(part in PhotosEnd\.parts\(shows, cards\.size, bottomUp\)\)""").findAll(end).count())
        assertEquals(1, Regex("""PhotosEnd\.utilities\(vaultSetUp, trashed\.size\)""").findAll(end).count())
        // Bottom-up this line composes as Photos opens: the counts run off the main thread, a kept result at once.
        assertEquals(1, Regex("""produceState\(summariesOf\.peek\(visible, trashed, hour\)\.orEmpty\(\), visible, trashed, hour\)""").findAll(end).count())
        assertEquals(1, Regex("""withContext\(Dispatchers\.Default\) \{ summariesOf\(visible, trashed, hour\) \}""").findAll(end).count())
        // Lazy: the grid composes the end content only as its Row.End line.
        val grid = code("ui/components/MediaGrid.kt")
        assertEquals(1, Regex("""endContent\?\.invoke\(\)""").findAll(grid).count())
        assertEquals(1, Regex("""Row\.End -> Box\([^\n]*\{ endContent\?\.invoke\(\) \}""").findAll(grid).count())
        assertEquals(1, Regex("""keepsFarEnd = hasEnd,""").findAll(grid).count())
        // The button follows reduced motion; the scroller stays when let go at the far end.
        val tab = code("ui/library/PhotosTab.kt")
        assertEquals(1, Regex("""jumpToAlbums\(grid, scrollBehavior, motion\.reduced, albumsOffsetPx\)""").findAll(tab).count())
        assertEquals(1, Regex("""PhotosEnd\.albumsOffset\(bottomUp, clearance\)""").findAll(tab).count())
        assertEquals(1, Regex("""grid\.scrollToItem\(target, offsetPx\)""").findAll(tab).count())
        assertEquals(1, Regex("""grid\.animateScrollToItem\(target, offsetPx\)""").findAll(tab).count())
        assertEquals(1, Regex("""val top = PhotosEnd\.topSpace\(bottomUp, LocalBarClearance\.current\)""").findAll(end).count())
        assertEquals(1, Regex("""val target = PhotosEnd\.albumsRow\(info\.totalItemsCount\)""").findAll(tab).count())
        // The tab tapped again goes to the newest photos the grid worked out, above the Albums (bottom-up).
        assertEquals(1, Regex("""grid\.scrollToStart\(direction, reduced, JUMP_SCREENS, start\.newestEnd\(\)\)""").findAll(tab).count())
        assertEquals(1, Regex("""start = start,""").findAll(tab).count())
        assertEquals(1, Regex("""PhotosEnd\.jump\(target, [^\n]*, reduced\)""").findAll(tab).count())
        assertEquals(1, Regex("""!GridOrder\.staysAtFarEnd\(dragFraction, latestDirection, latestKeepsFarEnd\)""").findAll(code("ui/components/FastScroller.kt")).count())
    }

    /** Back after the album button left the app: it goes back to where the grid was, once, while the Albums are on screen. */
    @Test
    fun backAfterTheAlbumButtonReturnsToWhereTheGridWas() {
        // 40 rows: the Albums are row 39.
        assertTrue(PhotosEnd.backReturns(jumped = true, lastVisible = 39, rowCount = 40))
        // Scrolled away from them by hand: Back is the tab's own again.
        assertFalse(PhotosEnd.backReturns(jumped = true, lastVisible = 30, rowCount = 40))
        // Reached by scrolling, not by the button: nothing to go back to.
        assertFalse(PhotosEnd.backReturns(jumped = false, lastVisible = 39, rowCount = 40))
        assertFalse(PhotosEnd.backReturns(jumped = true, lastVisible = -1, rowCount = 0))
        val tab = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/library/PhotosTab.kt").readText()
        assertTrue(tab.contains("BackHandler(enabled = jumpedFrom != null && albumsShown)"))
        assertTrue(tab.contains("grid.scrollToItem(from.index, from.offset)"))
    }
}
