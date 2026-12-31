package com.markfoundry.gallery.ui.cloudlib

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Cloud library's tiles keep their loader (and its pictures) for the visit: the screen is made again after every trip to the viewer, and
 * with a loader of its own each return opened, or fetched, every tile on screen again.
 */
class KeptLoaderTest {
    private val shut = ArrayList<String>()
    private var made = 0
    private val kept = KeptLoader<Pair<Boolean, Int>, String> { shut += it }
    private fun make(): String = "loader ${++made}"

    @Test
    fun theSameKeyGivesTheSameLoaderAndMakesNoOther() {
        val first = kept.of(false to 1, ::make)
        assertSame("the screen made again after the viewer", first, kept.of(false to 1, ::make))
        assertEquals(1, made)
        assertEquals(emptyList<String>(), shut)
    }

    @Test
    fun anotherKeyShutsTheOldLoaderAndMakesANewOne() {
        val first = kept.of(false to 1, ::make)
        val metered = kept.of(true to 1, ::make)
        assertNotSame(first, metered)
        assertEquals(listOf(first), shut)
        val turned = kept.of(true to 2, ::make)
        assertEquals(listOf(first, metered), shut)
        assertSame(turned, kept.of(true to 2, ::make))
        assertEquals(3, made)
    }

    @Test
    fun theEndOfTheVisitShutsTheLoaderOnceAndItIsNotOnAnyMore() {
        kept.awake = { true }
        val first = kept.of(false to 1, ::make)
        kept.end()
        kept.end()
        assertEquals(listOf(first), shut)
        assertFalse("nothing is fetched for a visit that ended", kept.awake())
        // A visit that drew no tile (the viewer over Photos) ends with nothing to shut.
        KeptLoader<Int, String> { shut += it }.end()
        assertEquals(listOf(first), shut)
    }

    /** The turn is the loader's key: a screen made again must come back on the turn it left, or the kept loader would be shut at once. */
    @Test
    fun theTurnChangesOnlyWhenAskingTheBucketChangesAndAScreenMadeAgainGoesOnFromIt() {
        val last = LastTiles()
        assertEquals(0, last.epoch)
        val asking = last.turn(true)
        assertTrue(asking > 0)
        assertEquals("the screen made again: the same answer, the same turn", asking, last.turn(true))
        assertEquals(asking, last.epoch)
        val offline = last.turn(false)
        assertTrue(offline > asking)
        assertEquals(offline, last.turn(false))
        assertTrue("the network came back: a new loader, so no placeholder stays", last.turn(true) > offline)
    }

    /** Text only (a Coil loader needs a phone): the wiring from the visit to the tiles. */
    @Test
    fun theVisitKeepsTheLoaderAndTheScreenOnlyBorrowsIt() {
        fun source(path: String) = File("src/main/kotlin/com/markfoundry/gallery/$path").readText()
        val routes = source("ui/cloudlib/CloudRoutes.kt")
        assertTrue("val tileLoader = KeptLoader<Any, ImageLoader> { it.shutdown() }" in routes)
        assertTrue(Regex("""override fun onCleared\(\) \{\s+tileLoader\.end\(\)\s+library\.end\(\)""").containsMatchIn(routes))
        assertTrue("                tileLoader = visit.tileLoader,\n" in routes)
        val screen = source("ui/cloudlib/CloudLibraryScreen.kt")
        assertTrue("rememberCloudImageLoader(library.thumbs, allowMetered, epoch, tileLoader) { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }" in screen)
        val fetcher = source("ui/cloudlib/CloudThumbFetcher.kt")
        val borrowed = fetcher.substringAfter("fun rememberCloudImageLoader(thumbs: ThumbSource, allowMetered: Boolean, epoch: Int, kept: KeptLoader<Any, ImageLoader>?").substringBefore("\n}\n")
        assertTrue("the kept loader is not shut when the screen goes", "if (kept == null) loader.shutdown()" in borrowed)
        assertTrue("and asks the screen that is there now whether it is on", "kept.awake = { awakeNow() }" in borrowed && "kept.awake = { false }" in borrowed)
        assertTrue("kept.of(Triple(thumbs, allowMetered, epoch), make)" in borrowed)
        // The turn comes from what the visit keeps, so the screen made again starts on it.
        val controller = source("ui/cloudlib/CloudLibraryController.kt")
        assertTrue("library.state.map { CloudLibraryPage.asks(it) }.distinctUntilChanged().map(last::turn)" in controller)
        assertTrue(".stateIn(scope, SharingStarted.Eagerly, last.epoch)" in controller)
    }
}
