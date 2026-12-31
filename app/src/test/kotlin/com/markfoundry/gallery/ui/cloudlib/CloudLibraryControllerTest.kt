package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryHealth
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudLibraryControllerTest {
    private val screen = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val list = rowsOf(row(0), row(1, mime = "video/mp4"), row(2, onPhone = true))
    private val ready = LibraryState.Ready(list, LibraryHealth(), 1L, fresh = true)

    @After
    fun end() {
        screen.cancel()
    }

    private fun controller(library: FakeLibrary, queue: FakeQueue = FakeQueue(), host: String? = null) =
        CloudLibraryController(library, queue, screen, host = { host }, readContext = Dispatchers.Unconfined)

    private fun <T> await(block: suspend () -> T): T = runBlocking { withTimeout(5_000) { block() } }

    @Test
    fun theScreenComingOnReadsOnceWithoutMobileData() {
        val library = FakeLibrary()
        controller(library).start()
        assertEquals(listOf(false), library.reads.map { it.second })
    }

    @Test
    fun theScreenGoingOffCancelsTheReadAndAnotherRequestDoesNothing() {
        val library = FakeLibrary()
        val c = controller(library)
        c.start()
        val readScope = library.reads.single().first
        assertTrue(readScope.isActive)
        c.stop()
        assertFalse("leaving the screen cancels what it reads", readScope.isActive)
        c.tryAgain()
        c.useMobileData()
        assertEquals("nothing is read while the screen is off", 1, library.reads.size)
    }

    @Test
    fun comingBackReadsInANewScope() {
        val library = FakeLibrary()
        val c = controller(library)
        c.start()
        c.stop()
        c.start()
        assertEquals(2, library.reads.size)
        assertFalse(library.reads[0].first === library.reads[1].first)
        assertTrue(library.reads[1].first.isActive)
    }

    @Test
    fun theMobileDataTapReadsAgainWithItAndKeepsItForTheVisit() {
        val library = FakeLibrary(LibraryState.NeedsMeteredOk(4_000_000, null))
        val c = controller(library)
        c.start()
        assertFalse(c.allowMetered.value)
        c.act(PageAction.USE_MOBILE_DATA) { error("not Back up") }
        assertTrue(c.allowMetered.value)
        c.tryAgain()
        assertEquals(listOf(false, true, true), library.reads.map { it.second })
    }

    /**
     * The library screen is made again after a trip to the viewer: a tap given before in the visit keeps the thumbnails' rule (two lanes on mobile
     * data), and the read does not ask with it again (the visit holds it, so the list is not read again for it).
     */
    @Test
    fun aTapGivenEarlierInTheVisitKeepsTheThumbnailsRuleWithoutReadingTheListAgain() {
        val library = FakeLibrary(ready)
        val c = CloudLibraryController(library, FakeQueue(), screen, readContext = Dispatchers.Unconfined, allowedBefore = true)
        c.start()
        assertTrue(c.allowMetered.value)
        assertEquals(listOf(false), library.reads.map { it.second })
        val routes = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/CloudRoutes.kt" }.second)
        assertTrue("the route gives the screen the visit's tap", routes.contains("meteredAllowed = visit.library.meteredAllowed,"))
        assertFalse(controller(FakeLibrary(ready)).allowMetered.value)
    }

    @Test
    fun openBackUpIsTheShellsAndTryAgainReads() {
        val library = FakeLibrary()
        val c = controller(library)
        c.start()
        var opened = 0
        c.act(PageAction.OPEN_BACKUP) { opened++ }
        assertEquals(1, opened)
        assertEquals(1, library.reads.size)
        c.act(PageAction.TRY_AGAIN) { opened++ }
        assertEquals(1, opened)
        assertEquals(2, library.reads.size)
    }

    @Test
    fun thePageFollowsTheLibrary() {
        val library = FakeLibrary()
        val c = controller(library, host = "s3.example.invalid")
        assertEquals(PageKind.WORKING, c.page.value.kind)
        library.flow.value = ready
        assertEquals(PageKind.GRID, await { c.page.first { it.kind == PageKind.GRID } }.kind)
        library.flow.value = LibraryState.Refused(CloudWhy.NOT_ALLOWED)
        assertTrue(await { c.page.first { it.kind == PageKind.MESSAGE } }.message!!.title.contains("s3.example.invalid"))
    }

    @Test
    fun theTilesFollowTheChipChosen() {
        val library = FakeLibrary(ready)
        val c = controller(library)
        assertEquals(3, await { c.tiles.first { it.items.size == 3 } }.items.size)
        c.choose(LibraryFilter.NOT_ON_PHONE)
        assertEquals(listOf(testId(0), testId(1)), await { c.tiles.first { it.items.size == 2 } }.ids)
        c.choose(LibraryFilter.VIDEOS)
        assertEquals(listOf(testId(1)), await { c.tiles.first { it.items.size == 1 } }.ids)
        assertSame(list, c.tiles.value.rows)
    }

    /** Review of 28 Dec: the screen made again after the viewer started on no tiles, which read as "Nothing here / Show all" for a moment. */
    @Test
    fun theScreenMadeAgainInTheVisitStartsOnTheTilesAndTheChipItWasLeftOn() {
        val library = FakeLibrary(ready)
        val last = LastTiles()
        fun again() = CloudLibraryController(library, FakeQueue(), screen, readContext = Dispatchers.Unconfined, last = last)
        val first = again()
        first.choose(LibraryFilter.VIDEOS)
        val made = await { first.tiles.first { it.items.size == 1 } }
        val second = again()
        assertSame("its first tiles, before anything is made", made, second.tiles.value)
        assertEquals(LibraryFilter.VIDEOS, second.filter.value)
        Thread.sleep(100)
        assertSame("and they are not made again", made, second.tiles.value)
        // Another list (read again meanwhile): nothing of the old one is shown.
        val other = rowsOf(row(5, mime = "video/mp4"))
        library.flow.value = LibraryState.Ready(other, LibraryHealth(), 2L, fresh = true)
        val third = again()
        assertTrue(third.tiles.value === CloudTiles.EMPTY || third.tiles.value.rows === other)
        assertEquals(listOf(testId(5)), await { third.tiles.first { it.rows === other } }.ids)
    }

    /** Review of 28 Dec: a tile's Restore ignored that Restore is off until the list is complete, and its Info opened the viewer. */
    @Test
    fun aTilesTalkBackActionsFollowRestoreAndOpenInfoInPlace() {
        assertEquals(listOf(TileAction.RESTORE, TileAction.INFO), TileActions.of(lost = false, isPrivate = false, selectEnabled = true, blurInViewer = false))
        assertEquals("Restore is off until the list is complete", listOf(TileAction.INFO), TileActions.of(lost = false, isPrivate = false, selectEnabled = false, blurInViewer = false))
        assertEquals(listOf(TileAction.INFO), TileActions.of(lost = true, isPrivate = false, selectEnabled = true, blurInViewer = false))
        assertEquals("a private item's Info, as the photo opened", listOf(TileAction.RESTORE, TileAction.INFO), TileActions.of(lost = false, isPrivate = true, selectEnabled = true, blurInViewer = false))
        assertEquals("covered in the viewer: no name or folder here", listOf(TileAction.RESTORE), TileActions.of(lost = false, isPrivate = true, selectEnabled = true, blurInViewer = true))
        assertEquals(listOf(TileAction.INFO), TileActions.of(lost = false, isPrivate = false, selectEnabled = false, blurInViewer = true))
        val text = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/CloudLibraryScreen.kt" }.second)
        assertTrue(text.contains("TileActions.of(rows.lost(row), rows.isPrivate(row), selectEnabled, blurInViewer)"))
        assertTrue(text.contains("tiles, loader, paper, ink, wake, page.selectEnabled, settings.blurInViewer,"))
        assertTrue("Info opens the sheet in place", text.contains("onInfo = { id, wasPrivate -> info = id to wasPrivate },") && text.contains("CloudInfoSheet(") && !text.contains("nav.openViewer(tiles.ids, tiles.indexOfObject"))
        assertTrue("the sheet's own Restore follows the bar's", text.contains("onRestore = if (page.selectEnabled) {"))
    }

    /** Review of 28 Dec: the Info sheet of a private item dropped the secure window when the list was read again without it, and the sheet is a window of its own. */
    @Test
    fun aPrivateItemsInfoSheetStaysSecureAndItsOwnWindowIsSecure() {
        val rows = rowsOf(row(1), row(2, private = true))
        assertTrue("private now", TileActions.infoSecure(wasPrivate = false, rows, testId(2)))
        assertFalse(TileActions.infoSecure(wasPrivate = false, rows, testId(1)))
        assertTrue("private when opened, the list read again without it", TileActions.infoSecure(wasPrivate = true, rowsOf(row(1)), testId(2)))
        assertTrue("private when opened, the row no longer marked", TileActions.infoSecure(wasPrivate = true, rows, testId(1)))
        assertFalse("not private, not in the list", TileActions.infoSecure(wasPrivate = false, rowsOf(row(1)), testId(2)))
        val text = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/CloudLibraryScreen.kt" }.second)
        assertTrue("whether it was private is taken when Info opens", text.contains("CustomAccessibilityAction(CloudLibraryText.ACTION_INFO) { onInfo(rows.id(row), rows.isPrivate(row)); true }"))
        val sheet = text.substringAfter("info?.let { (id, wasPrivate) ->").substringBefore("CloudInfoSheet(")
        assertTrue("the secure window follows the rule", sheet.contains("val secure = TileActions.infoSecure(wasPrivate, tiles.rows, id)") && sheet.contains("if (secure) VaultSecureWindow()"))
        assertTrue("the sheet's own window is secure", sheet.contains("properties = ModalBottomSheetProperties(securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit),"))
        val dot = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/components/dot/DotSurfaces.kt" }.second)
        val sheets = dot.substringAfter("fun ModalBottomSheet(").substringBefore("internal fun dotScrim(").split("M3ModalBottomSheet(").drop(1)
        assertEquals(2, sheets.size)
        assertTrue("both sheet styles pass the policy on", sheets.all { it.substringBefore("content = content").substringBefore(") {").contains("properties = properties,") })
    }

    /** Review of 28 Dec: coming back after more than a minute read the list again, and its Reading page cleared the choice. */
    @Test
    fun aListReadAgainKeepsTheChosenTilesItStillHas() {
        val chosen = CloudTiles.of(list, LibraryFilter.ALL).items.map { it.id }.toSet()
        assertEquals(chosen, CloudTiles.stillThere(chosen, list))
        val after = rowsOf(row(0), row(2), row(7))
        assertEquals(setOf(CloudTiles.tileId(testId(0)), CloudTiles.tileId(testId(2))), CloudTiles.stillThere(chosen, after))
        assertEquals(emptySet<Long>(), CloudTiles.stillThere(chosen, com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows.EMPTY))
        val text = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/CloudLibraryScreen.kt" }.second)
        assertFalse("the Reading page does not clear it", text.contains("selection.clear() }"))
        assertTrue(text.contains("LaunchedEffect(page.rows) {") && text.contains("CloudTiles.stillThere(asked, page.rows)") && text.contains("it in kept || it !in asked"))
    }

    @Test
    fun tilesNotMadeYetSayNothingAndAChipWithNoTileSaysNothingHere() {
        assertFalse(CloudTiles.EMPTY.nothingHere)
        assertFalse(CloudTiles.of(list, LibraryFilter.ALL).nothingHere)
        assertTrue(CloudTiles.of(list, LibraryFilter.NOT_RESTORED).nothingHere)
        val screenText = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/CloudLibraryScreen.kt" }.second)
        assertTrue(screenText.contains("PageKind.GRID -> if (tiles.nothingHere) {") && screenText.contains("} else if (tiles.items.isNotEmpty()) {"))
        val routes = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/CloudRoutes.kt" }.second)
        assertTrue("the visit keeps them", routes.contains("lastTiles = visit.lastTiles,"))
    }

    /** A restore's progress comes with every file and a read's count with every part: neither makes the tiles again (a new grid source would start every tile's picture again). */
    @Test
    fun aRestoreProgressTickOrAReadsCountDoesNotMakeTheTilesAgain() {
        val library = FakeLibrary(ready)
        val queue = FakeQueue(RestoreState(RestoreStatus.GOING, total = 10, bytesTotal = 100))
        val c = controller(library, queue)
        val made = await { c.tiles.first { it.items.size == 3 } }
        for (n in 1..20) queue.flow.value = queue.flow.value.copy(bytesDone = n * 5L, restored = n / 2)
        Thread.sleep(200)
        assertSame("the same tiles while the restore goes", made, c.tiles.value)
        library.flow.value = LibraryState.Reading(1, 4, list)
        Thread.sleep(100)
        assertSame("a read that goes on with the same list", made, c.tiles.value)
        // What does make them again: an item that failed (the Not restored chip's list).
        queue.flow.value = queue.flow.value.copy(status = RestoreStatus.DONE, failedIds = listOf(testId(2)))
        assertFalse(await { c.tiles.first { it !== made } } === made)
    }

    @Test
    fun theLoaderIsMadeAgainWhenTheBucketCanBeAskedAgain() {
        val library = FakeLibrary(ready)
        val c = controller(library)
        val start = await { c.epoch.first { it > 0 } }
        library.flow.value = LibraryState.Reading(1, 4, list)
        assertEquals("a read that goes on is not a change", start, c.epoch.value)
        library.flow.value = LibraryState.Offline(list, 1L)
        val offline = await { c.epoch.first { it > start } }
        library.flow.value = LibraryState.Refused(CloudWhy.NO_CONNECTION, list, 1L)
        assertEquals("offline to refused: still not asking", offline, c.epoch.value)
        library.flow.value = ready
        val back = await { c.epoch.first { it > offline } }
        library.flow.value = LibraryState.NeedsMeteredOk(0, null)
        assertTrue(await { c.epoch.first { it > back } } > back)
    }

    @Test
    fun theStatesThatAskTheBucketAreTheOnesThatMayFetchTiles() {
        assertTrue(CloudLibraryPage.asks(LibraryState.Idle))
        assertTrue(CloudLibraryPage.asks(LibraryState.Reading(0, 0, null)))
        assertTrue(CloudLibraryPage.asks(ready))
        assertFalse(CloudLibraryPage.asks(LibraryState.Offline(null, 0)))
        assertFalse(CloudLibraryPage.asks(LibraryState.NeedsMeteredOk(0, null)))
        assertFalse(CloudLibraryPage.asks(LibraryState.Refused(CloudWhy.WRONG_CODE)))
    }

    @Test
    fun theNotRestoredChipShowsOnlyWhileSomethingFailedAndFiltersByThoseIds() {
        val library = FakeLibrary(ready)
        val queue = FakeQueue()
        val c = controller(library, queue)
        assertEquals(listOf(LibraryFilter.ALL, LibraryFilter.NOT_ON_PHONE, LibraryFilter.VIDEOS), c.chips.value)
        queue.flow.value = RestoreState(RestoreStatus.DONE, failedIds = listOf(testId(2)))
        assertEquals(LibraryFilter.entries - LibraryFilter.HIDDEN, await { c.chips.first { LibraryFilter.NOT_RESTORED in it } })
        c.choose(LibraryFilter.NOT_RESTORED)
        assertEquals(listOf(testId(2)), await { c.tiles.first { it.items.size == 1 } }.ids)
        // The chip stays while it is the one on, so the screen never shows a filter that has no chip.
        queue.flow.value = RestoreState()
        assertTrue(LibraryFilter.NOT_RESTORED in await { c.chips.first { true } })
        c.choose(LibraryFilter.ALL)
        assertFalse(LibraryFilter.NOT_RESTORED in await { c.chips.first { LibraryFilter.NOT_RESTORED !in it } })
    }

    @Test
    fun theHiddenChipShowsOnlyWhileSomethingWasRemovedFromPhotosAndListsThoseItems() {
        val hidden = MutableStateFlow<Set<String>>(emptySet())
        val c = CloudLibraryController(FakeLibrary(ready), FakeQueue(), screen, readContext = Dispatchers.Unconfined, hidden = hidden)
        assertFalse(LibraryFilter.HIDDEN in c.chips.value)
        hidden.value = setOf(testId(1), testId(2))
        assertTrue(LibraryFilter.HIDDEN in await { c.chips.first { LibraryFilter.HIDDEN in it } })
        c.choose(LibraryFilter.HIDDEN)
        assertEquals(setOf(testId(1), testId(2)), await { c.tiles.first { it.items.size == 2 } }.ids.toSet())
        // Shown in Photos again: it leaves the list, and the chip stays while it is the one on.
        hidden.value = setOf(testId(2))
        assertEquals(listOf(testId(2)), await { c.tiles.first { it.items.size == 1 } }.ids)
        hidden.value = emptySet()
        assertTrue(await { c.tiles.first { it.items.isEmpty() } }.nothingHere)
        assertTrue(LibraryFilter.HIDDEN in c.chips.value)
        c.choose(LibraryFilter.ALL)
        assertFalse(LibraryFilter.HIDDEN in await { c.chips.first { LibraryFilter.HIDDEN !in it } })
    }
}
