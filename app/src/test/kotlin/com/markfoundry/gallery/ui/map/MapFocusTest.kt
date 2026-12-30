package com.markfoundry.gallery.ui.map

import androidx.compose.ui.unit.Density
import com.markfoundry.gallery.data.LocationTable
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.testItem
import com.markfoundry.gallery.ui.theme.MotionTokens
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** "Show on map" from a photo's details (owner request 29 Dec 2026): the route, and what may be shown there. */
class MapFocusTest {
    private val saved = Locale.getDefault()

    @Before
    fun commaLocale() = Locale.setDefault(Locale.GERMANY)

    @After
    fun restoreLocale() = Locale.setDefault(saved)

    private fun inFolder(item: MediaItem, path: String) = item.copy(relativePath = path, bucket = path.trim('/'))

    private val camera = testItem(1)
    private val delhi = 28.6139 to 77.2090

    @Test
    fun aPlaceIsARouteThatReadsBackAsTheSamePlace() {
        for ((lat, lon) in listOf(delhi, -33.8688 to 151.2093, 0.0 to 0.5, 90.0 to 180.0, -90.0 to -180.0, 0.00001 to -0.00002, 64.1466 to -21.9426)) {
            val at = MapFocus.of(lat, lon)!!
            val path = at.path()
            assertTrue(path, path.matches(Regex("""map/at/-?[0-9.E-]+/-?[0-9.E-]+""")))
            val parts = path.removePrefix("map/at/").split('/')
            assertEquals(path, at, MapFocus.parse(parts[0], parts[1]))
        }
    }

    @Test
    fun theRouteNeverUsesTheDecimalComma() {
        // A German phone writes 1,5 for 1.5: a route made with the phone's own format would not read back.
        assertEquals("map/at/28.6139/77.209", MapFocus.of(delhi.first, delhi.second)!!.path())
    }

    @Test
    fun whatIsNotAPlaceHasNoFocus() {
        // 0,0 is what many apps write for "no fix" (MediaFormat.validLocation), so it is not a place to open the map on either.
        for ((lat, lon) in listOf(0.0 to 0.0, Double.NaN to 0.0, 0.0 to Double.NaN, Double.POSITIVE_INFINITY to 0.0, 0.0 to Double.NEGATIVE_INFINITY, 90.1 to 0.0, -90.1 to 0.0, 0.0 to 180.1, 0.0 to -180.1, 1e9 to 1e9)) {
            assertNull("$lat, $lon", MapFocus.of(lat, lon))
        }
    }

    @Test
    fun aLinkOrRestoredStateIsNotTrusted() {
        assertNull(MapFocus.parse(null, "1"))
        assertNull(MapFocus.parse("1", null))
        assertNull(MapFocus.parse("", ""))
        assertNull(MapFocus.parse("north", "east"))
        assertNull(MapFocus.parse("NaN", "0"))
        assertNull(MapFocus.parse("91", "0"))
        assertNull(MapFocus.parse("0", "181"))
        assertNull(MapFocus.parse("0", "0"))
        assertNull(MapFocus.parse("0.0", "-0.0"))
        assertNull(MapFocus.parse("1,5", "2,5"))
        assertEquals(MapFocus(-12.5f, 77.25f), MapFocus.parse("-12.5", "77.25"))
    }

    @Test
    fun aPhotoOnTheMapOpensTheMapOnItsPlace() {
        val offer = MapFocus.offer(camera, delhi.first, delhi.second, hidden = emptySet(), folders = PrivateFolders())
        assertEquals(MapFocus.Offer.Open(MapFocus.of(delhi.first, delhi.second)!!), offer)
    }

    @Test
    fun aVideoGoesToItsPlaceToo() {
        // The map does not read places of videos, so it has no dot of its own for it, but its place is a place.
        val video = testItem(2, isVideo = true)
        assertTrue(MapFocus.offer(video, delhi.first, delhi.second, emptySet(), PrivateFolders()) is MapFocus.Offer.Open)
    }

    @Test
    fun aHiddenAlbumIsLeftOffTheMapSoTheRowDoesNotGoThere() {
        val hiddenOne = inFolder(testItem(3), "Pictures/Private/")
        val offer = MapFocus.offer(hiddenOne, delhi.first, delhi.second, hidden = setOf("Pictures/Private/"), folders = PrivateFolders())
        assertEquals(MapFocus.Offer.Refused(MapFocus.LEFT_OFF), offer)
        // The same photo in a folder that is not hidden is on the map.
        assertTrue(MapFocus.offer(hiddenOne, delhi.first, delhi.second, hidden = setOf("DCIM/Other/"), folders = PrivateFolders()) is MapFocus.Offer.Open)
    }

    @Test
    fun aBlurredFolderIsLeftOffUntilItIsRevealed() {
        val blurred = inFolder(testItem(4), "Pictures/Diary/")
        val folders = PrivateFolders(keys = setOf("Pictures/Diary/"))
        assertEquals(MapFocus.Offer.Refused(MapFocus.LEFT_OFF), MapFocus.offer(blurred, delhi.first, delhi.second, emptySet(), folders))
        // Show blurred folders on: the map shows them again (MapHub.hiddenFor), and so does the row.
        assertTrue(MapFocus.offer(blurred, delhi.first, delhi.second, emptySet(), folders.reveal(true)) is MapFocus.Offer.Open)
    }

    @Test
    fun theRowGoesWhereverTheMapHasTheDot() {
        // The map is built the way the screen builds it (rememberMapData); the row offers the place exactly when the dot is there.
        MapHub.reset()
        val hidden = setOf("Pictures/Private/")
        val folders = PrivateFolders(keys = setOf("Pictures/Diary/"))
        val paths = listOf("DCIM/Camera/", "Pictures/Private/", "Pictures/Diary/", "Download/")
        val items = paths.mapIndexed { i, path -> inFolder(testItem(i + 10L, modifiedSec = 10), path) }
        val table = LocationTable.of(items.associate { it.id to LocationTable.Entry(10, delhi.first.toFloat(), delhi.second.toFloat()) })
        for (shown in listOf(folders, folders.reveal(true))) {
            val data = MapHub.build(items, MapHub.hiddenFor(hidden, shown), table, canRead = true, previous = null)
            val onTheMap = data.points.ids.toSet()
            assertEquals(if (shown.revealed) 3 else 2, onTheMap.size)
            for (item in items) {
                val offered = MapFocus.offer(item, delhi.first, delhi.second, hidden, shown) is MapFocus.Offer.Open
                assertEquals("${item.relativePath} revealed ${shown.revealed}", item.id in onTheMap, offered)
            }
        }
        MapHub.reset()
    }

    @Test
    fun aPhotoInTrashIsNotOnTheMap() {
        val trashed = camera.copy(expiresSec = 1_900_000_000L)
        assertEquals(MapFocus.Offer.Refused(MapFocus.IN_TRASH), MapFocus.offer(trashed, delhi.first, delhi.second, emptySet(), PrivateFolders()))
    }

    @Test
    fun aNumberThatIsNotAPlaceIsRefusedWithWords() {
        assertEquals(MapFocus.Offer.Refused(MapFocus.NOT_A_PLACE), MapFocus.offer(camera, 123.0, 0.0, emptySet(), PrivateFolders()))
        assertEquals(MapFocus.Offer.Refused(MapFocus.NOT_A_PLACE), MapFocus.offer(camera, Double.NaN, 0.0, emptySet(), PrivateFolders()))
    }

    @Test
    fun theWordsAreShortAndPlain() {
        for (say in listOf(MapFocus.IN_TRASH, MapFocus.LEFT_OFF, MapFocus.NOT_A_PLACE)) {
            assertTrue(say, say.length < 60)
            assertFalse(say, say.contains('\u2014') || say.contains('\u2013'))
        }
    }

    @Test
    fun theFocusViewIsCentredOnThePlaceAtTheFocusScale() {
        val metrics = MapMetrics(Density(2.5f))
        val at = MapFocus.of(delhi.first, delhi.second)!!
        val view = MapController.focused(at, 1080f, 2000f, metrics.focusScale, metrics.maxScale)
        assertEquals(at.lat.toDouble(), view.lat, 1e-6)
        assertEquals(at.lon.toDouble(), view.lon, 1e-6)
        assertEquals(100.0 * 2.5, view.scale, 1e-9)
        assertEquals(1080 / 2.0, view.x(at.lon.toDouble(), 1080f), 1e-3)
        assertEquals(2000 / 2.0, view.y(at.lat.toDouble(), 2000f), 1e-3)
    }

    @Test
    fun theFocusViewKeepsTheWholeCanvasInsideTheWorldNextToAPole() {
        val metrics = MapMetrics(Density(2.5f))
        val view = MapController.focused(MapFocus.of(89.9, 179.9)!!, 1080f, 2000f, metrics.focusScale, metrics.maxScale)
        val shown = view.bounds(1080f, 2000f)
        assertTrue(shown.north <= 90.0 && shown.east <= 180.0)
        // Clamped like any view: the place is off centre rather than the map showing past the world.
        assertTrue(view.lat < 89.9 && view.lon < 179.9)
    }

    @Test
    fun openingOnAPlaceSetsTheFirstViewAndCountsAsMovedByHand() {
        val metrics = MapMetrics(Density(2.5f))
        val state = MapViewState(null).apply { maxScale = metrics.maxScale }
        val controller = MapController(state, CoroutineScope(Dispatchers.Unconfined), MotionTokens(reduced = true), metrics) { null }
        val at = MapFocus.of(delhi.first, delhi.second)!!
        // The canvas has no size yet: nothing to show on, and nothing happens.
        controller.focusNow(at)
        assertNull(state.view)
        state.resize(1080f, 2000f)
        controller.focusNow(at)
        assertEquals(MapController.focused(at, 1080f, 2000f, metrics.focusScale, metrics.maxScale), state.view)
        // Counted as the person's own move: places read later must not pull the map back to fit every photo.
        assertTrue(state.touched)
    }

    @Test
    fun theFocusScaleStillShowsLandAndClustersAtTheSameLevelAsTheCanvasChooses() {
        for (density in listOf(1f, 2.5f, 3.5f)) {
            val metrics = MapMetrics(Density(density))
            // Land dots are 0.25 degree apart at the finest level: at full strength until they are 28 dp apart.
            val pitch = (0.25 * metrics.focusScale).toFloat()
            assertEquals("density $density", 1f, LandDots.strength(pitch, metrics.landFadeFrom, metrics.landFadeTo), 0f)
            // Between the whole-world fit and the deepest zoom, so the map neither opens on the world nor past what it can draw.
            assertTrue(metrics.focusScale > metrics.fitMaxScale && metrics.focusScale < metrics.maxScale)
        }
    }
}
