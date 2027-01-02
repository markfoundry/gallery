package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The page-cover rule of docs/PRIVATE-BLUR.md in the Cloud viewer: the item opened by a tap is the one exception, a page reached by swiping is
 * covered and asks the lock, a tap shows a page until the app is left, and after the process ended nothing was opened by a tap.
 */
class CloudVeilTest {
    private val opened = testId(1)
    private val swiped = testId(2)
    private val blur = PrivateBlur()

    private fun veil(on: Boolean, openedId: String? = opened) = CloudVeil(on, openedId, blur)

    @Test
    fun withTheSettingOffTheItemOpenedByTapIsShownAndAPageReachedBySwipingIsCovered() {
        val v = veil(on = false)
        assertFalse("opening it was the deliberate act", v.covers(opened, isPrivate = true))
        assertTrue("a friend swiping on from a normal photo sees the next private one covered", v.covers(swiped, isPrivate = true))
    }

    @Test
    fun withTheSettingOnEvenTheItemOpenedByTapIsCovered() {
        val v = veil(on = true)
        assertTrue(v.covers(opened, isPrivate = true))
        assertTrue(v.covers(swiped, isPrivate = true))
    }

    @Test
    fun anItemThatIsNotPrivateIsNeverCovered() {
        for (on in listOf(false, true)) {
            assertFalse(veil(on).covers(opened, isPrivate = false))
            assertFalse(veil(on).covers(swiped, isPrivate = false))
        }
    }

    @Test
    fun onlyAPageReachedBySwipingAsksTheVaultsLock() {
        for (on in listOf(false, true)) {
            assertFalse("the opened item, covered by the setting, takes a plain tap", veil(on).needsGate(opened))
            assertTrue("a page reached by swiping asks the same lock as Show blurred folders", veil(on).needsGate(swiped))
        }
    }

    @Test
    fun aTapShowsThatPageAloneUntilTheAppIsLeft() {
        val v = veil(on = false)
        v.reveal(swiped)
        assertFalse(v.covers(swiped, isPrivate = true))
        assertTrue("another page stays covered", v.covers(testId(3), isPrivate = true))
        blur.onBackground()
        assertTrue("leaving the app covers it again", v.covers(swiped, isPrivate = true))
        assertFalse("the opened item with the setting off stays as it was", v.covers(opened, isPrivate = true))
    }

    @Test
    fun theOpenedItemShownByATapUnderTheSettingIsCoveredAgainWhenTheAppIsLeft() {
        val v = veil(on = true)
        v.reveal(opened)
        assertFalse(v.covers(opened, isPrivate = true))
        blur.onBackground()
        assertTrue(v.covers(opened, isPrivate = true))
    }

    @Test
    fun aViewerThatCameBackAfterTheProcessEndedHasNoOpenedItem() {
        assertNull(CloudVeil.opened(restored = true, pinnedId = opened))
        assertEquals(opened, CloudVeil.opened(restored = false, pinnedId = opened))
        val v = veil(on = false, openedId = CloudVeil.opened(restored = true, pinnedId = opened))
        assertTrue("the page it comes back on was swiped to: covered", v.covers(opened, isPrivate = true))
        assertTrue("and it asks the lock", v.needsGate(opened))
    }

    /** The Cloud library's tiles stay blurred while blurred folders are shown for the session, and so does a page of its viewer reached by swiping. */
    @Test
    fun showBlurredFoldersDoesNotLiftTheCover() {
        blur.setBlurred("Pictures/Diary/", true)
        blur.reveal(true)
        assertTrue(blur.current.revealed)
        assertTrue(veil(on = false).covers(swiped, isPrivate = true))
    }

    // ------------------------------------------------------------------------------------------------------------- the screen

    private fun source(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)

    /**
     * The viewer pins the item opened by a tap once (the route's saved id follows the page swiped to), clears it after the process ended, and makes
     * its one veil from the setting and that pin. A covered page is drawn before any photo or video page could be: nothing is opened for it.
     */
    @Test
    fun theViewerPinsTheOpenedItemOnceAndCoversAPageBeforeAnythingIsOpenedForIt() {
        val text = source("ui/cloudlib/CloudViewer.kt")
        assertTrue("pin it", Regex("""val pin\s*=\s*rememberSaveable\s*\{\s*mutableStateOf\(if \(restored\) null else opened\.getOrNull\(startIndex\)\)""").containsMatchIn(text))
        assertTrue("clear the saved pin when restored", text.contains("if (restored && pin.value != null) pin.value = null"))
        assertTrue("derive it from the pin", Regex("""val openedId\s*=\s*CloudVeil\.opened\(restored,\s*pin\.value\)""").containsMatchIn(text))
        val veils = SourceScan.calls(text, "rememberCloudVeil")
        assertEquals("exactly one veil, made from the setting and the pinned id: $veils", listOf(listOf("blurInViewer", "openedId")), veils.map { it.second })
        val page = text.indexOf("if (veil.covers(id, facts.isPrivate))")
        assertTrue("the pager asks the veil", page > 0)
        val covered = text.substring(page, text.indexOf("return@HorizontalPager", page))
        assertTrue("a covered page draws only the covered page", covered.contains("CoveredPage(") && !covered.contains("CloudPhotoPage(") && !covered.contains("CloudVideoPage("))
        assertTrue("and goes no further", text.indexOf("CloudPhotoPage(library", page) > page && text.indexOf("CloudVideoPage(library", page) > page)
        assertTrue("a swiped page asks the lock", text.contains("if (veil.needsGate(id)) revealGate.request(RevealWords.one(facts.isVideo)) { veil.reveal(id) } else veil.reveal(id)"))
    }

    /** The one player plays the settled page only when the veil does not cover it, and follows it: a tap binds it, leaving the app lets it go. */
    @Test
    fun theSettledPagesVideoIsBoundOnlyWhileTheVeilDoesNotCoverIt() {
        val text = source("ui/cloudlib/CloudViewer.kt")
        assertTrue(Regex("""snapshotFlow \{ if \(!started\.value\) HELD else video\?\.takeUnless \{ veil\.covers\(it, isPrivate\) \} \}""").containsMatchIn(text))
        // The one bind is the settled page's (the target above); the other ways in are buttons on a page drawn only when it is not covered (Open on
        // mobile data, Try again).
        assertEquals(listOf("playing"), SourceScan.calls(text, "player.bind").map { it.second.first() })
        assertTrue(text.contains("val playing = target as String?"))
        assertEquals(listOf("id"), SourceScan.calls(text, "player.allowMetered").map { it.second.first() })
        assertEquals(1, SourceScan.calls(text, "player.retry").size)
    }

    /** Info names the file and its folder: off on a covered page, and closed when the page is covered again. */
    @Test
    fun infoIsOffAndClosedOnACoveredPage() {
        val text = source("ui/cloudlib/CloudViewer.kt")
        assertTrue(Regex("""ToolbarAction\(CloudViewerText\.INFO, Icons\.Outlined\.Info, \{ info = id \}, enabled = !currentCovered\)""").containsMatchIn(text))
        assertTrue(text.contains("LaunchedEffect(currentCovered) { if (currentCovered) info = null }"))
        // Review of 28 Dec: the sheet drew for a frame over a page just covered, before the effect cleared it.
        assertTrue(text.contains("info?.takeUnless { currentCovered }?.let { id ->") && !text.contains("\n    info?.let { id ->"))
    }

    /** Review of 28 Dec: Restore on a covered page wrote the entry sharp where its folder is not marked, with no lock (as Copy to folder would). */
    @Test
    fun restoreIsOffOnACoveredPage() {
        val text = source("ui/cloudlib/CloudViewer.kt")
        assertTrue(text.contains("ToolbarAction(CloudViewerText.RESTORE, Icons.Outlined.Download, { asking = listOf(id) }, enabled = !currentLost && !currentCovered)"))
    }

    /** The route gives the viewer the setting and whether it came back after the process ended (no list in this process). */
    @Test
    fun theRouteGivesTheViewerTheSettingAndWhetherItWasRestored() {
        val text = source("ui/cloudlib/CloudRoutes.kt")
        assertTrue(text.contains("val restored = remember(visit) { visit.viewerIds == null }"))
        val viewer = SourceScan.calls(text, "CloudViewerScreen").single().second
        assertTrue(viewer.toString(), "blurInViewer = settings.blurInViewer" in viewer && "restored = restored" in viewer)
    }
}
