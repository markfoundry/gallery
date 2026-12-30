package com.markfoundry.gallery.ui.map

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.ui.Route
import com.markfoundry.gallery.ui.viewer.SHOW_IN_FOLDER
import com.markfoundry.gallery.ui.viewer.SHOW_ON_MAP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Show on map" crosses four files (the details row, the viewer, the shell, the Map), and no type says they agree: the
 * viewer must ask [MapFocus.offer] (hidden albums, blurred folders and Trash stay off the map), the shell must hand the
 * place on to the Map, and the row must say what it does. Read from the sources, as the other guards are.
 */
class MapWiringTest {
    private fun source(path: String) = SourceScan.code(SourceScan.files().first { it.first == path }.second)

    /** The text of the lambda that follows the call whose name starts at [from]: from `{` to its closing `}`. */
    private fun trailingLambda(text: String, from: Int): String {
        val call = text.indexOf('(', from)
        val open = text.indexOf('{', SourceScan.close(text, call))
        return text.substring(open, SourceScan.close(text, open) + 1)
    }

    @Test
    fun theViewerAsksWhatMayBeShownBeforeItOpensTheMap() {
        val text = source("ui/viewer/ViewerScreen.kt")
        // Exactly the sheet's onShowOnMap argument, up to its own top-level comma: no neighbouring argument bounds it.
        val row = SourceScan.calls(text, "InfoSheet").flatMap { it.second }.filter { it.startsWith("onShowOnMap = onShowOnMap?") }
            .singleOrNull() ?: error("the row is wired")
        val asked = SourceScan.calls(row, "MapFocus.offer")
        assertEquals("one question, with the blurred folders in it: $asked", listOf("current", "lat", "lon", "hidden", "PrivateBlur.current"), asked.singleOrNull()?.second)
        assertTrue("the hidden albums are the user's, read at the tap", row.contains("val hidden = OrganizeStores.albumPrefs(context).flow.value.hidden"))
        assertTrue("open only what was offered", Regex("""is MapFocus\.Offer\.Open ->[^}]*open\(offer\.at\)""").containsMatchIn(row))
        assertTrue("say why not", Regex("""is MapFocus\.Offer\.Refused ->\s*say\(offer\.say\)""").containsMatchIn(row))
        assertTrue("not for an item in the trash, like Remove", row.contains("takeIf { current.expiresSec <= 0 }"))
        // A place made by hand would skip the checks above.
        assertFalse("no place of its own", text.contains("MapFocus.of(") || text.contains("MapFocus(") || text.contains(".path()"))
    }

    @Test
    fun theShellOpensTheMapOnTheParsedPlace() {
        val text = source("ui/AppRoot.kt")
        val at = text.indexOf("screen(Route.MAP_AT")
        assertTrue("the route is there", at >= 0)
        val route = trailingLambda(text, at)
        assertTrue("read the place from the route", Regex("""val focus = MapFocus\.parse\(\s*entry\.arguments\?\.getString\("lat"\),\s*entry\.arguments\?\.getString\("lon"\)\)""").containsMatchIn(route))
        assertEquals("the Map gets it", listOf("focus = focus"), SourceScan.calls(route, "MapEntry").single().second.filter { it.startsWith("focus") })
        assertTrue("the viewer's row goes to the offered place", Regex("""onShowOnMap\s*=\s*\{\s*at\s*->\s*nav\.navigate\(at\.path\(\)\)""").containsMatchIn(text))
    }

    @Test
    fun theMapRingsTheDotOfThePlaceItOpenedOn() {
        // MAP.md: the dot of the cell that holds the photo's place is ringed at every zoom, with a dashed ring.
        val canvas = SourceScan.calls(source("ui/map/MapEntry.kt"), "MapCanvas").single().second
        assertTrue("the place it opened on: $canvas", canvas.contains("mark = focus"))
        val draw = source("ui/map/MapCanvas.kt")
        assertTrue("the same cell rule as the grouping", draw.contains("level?.indexAt(mark.lat, mark.lon)"))
        assertTrue("dashed", Regex("""if \(i == marked\) \{[^}]*pathEffect = markDash""").containsMatchIn(draw))
    }

    @Test
    fun theRouteMatchesThePlacePathAndTheMapChoosesItsFirstViewThroughTheController() {
        val at = MapFocus.of(28.6139, 77.2090)!!
        assertEquals(at.path(), Route.MAP_AT.replace("{lat}", at.lat.toString()).replace("{lon}", at.lon.toString()))
        val entry = source("ui/map/MapEntry.kt")
        assertTrue("the first view is chosen by the controller", Regex("""controller\.arrive\(focus,\s*hasData\s*=\s*data != null\)""").containsMatchIn(entry))
        assertFalse("not chosen again here", entry.contains("fitNow(") || entry.contains("focusNow("))
    }

    @Test
    fun theLocationRowSaysItShowsOnTheMapAndTheFolderRowStillSaysFolder() {
        assertEquals("Show on map", SHOW_ON_MAP)
        assertEquals("Show in folder", SHOW_IN_FOLDER)
        assertNotEquals(SHOW_ON_MAP, SHOW_IN_FOLDER)
        val place = SourceScan.calls(source("ui/viewer/InfoSheet.kt"), "InfoRowData").filter { it.second.firstOrNull() == "Icons.Outlined.Place" }
        val args = place.single().second
        assertTrue("a tap shows the place: $args", args.contains("onClick = onShowOnMap?.let { show -> { show(lat, lon) } }"))
        assertTrue("and says so: $args", args.contains("onClickLabel = SHOW_ON_MAP"))
        assertTrue("a long press still copies: $args", args.any { it.startsWith("onCopy = ") })
    }
}
