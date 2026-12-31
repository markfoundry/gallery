package com.markfoundry.gallery.ui.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a viewer page that is still covered offers (docs/PRIVATE-BLUR.md): nothing that shows or hands out the photo. */
class CoveredPageTest {
    private val shows = setOf(
        PageAction.EDIT, PageAction.CUT_OUT, PageAction.DETAILS, PageAction.PRINT, PageAction.SET_AS, PageAction.SHARE,
        PageAction.OPEN_WITH, PageAction.MOTION_CHIP, PageAction.MOTION_COPY,
        // They would put the photo sharp in another folder (or hand a sharp copy to one), past the Vault's lock.
        PageAction.COPY_OR_MOVE, PageAction.ROTATE,
        // Convert and Compress decode the photo and write a sharp copy beside it (heicsingle).
        PageAction.CONVERT, PageAction.COMPRESS,
        // Back up hands a copy to the destination (a sharp one, to a drive): the page is shown first (docs/BACKUP_SELECTED.md).
        PageAction.BACK_UP,
    )

    @Test
    fun anUncoveredPageOffersEverything() {
        for (a in PageAction.entries) assertTrue("$a", CoveredPage.offers(a, covered = false))
    }

    @Test
    fun aCoveredPageHidesEverythingThatShowsOrHandsOutThePhoto() {
        for (a in shows) assertFalse("$a", CoveredPage.offers(a, covered = true))
    }

    @Test
    fun aCoveredPageStillOffersWhatNeverShowsIt() {
        for (a in PageAction.entries - shows) assertTrue("$a", CoveredPage.offers(a, covered = true))
    }

    @Test
    fun aCoveredPageOffersOnlyWhatChangesNothingAboutWhereOrHowSharpThePhotoIs() {
        assertEquals(setOf(PageAction.FAVORITE, PageAction.TRASH, PageAction.MOVE_TO_VAULT, PageAction.ADD_TO_ALBUM), CoveredPage.KEPT)
    }

    @Test
    fun everyActionIsListedHere() {
        // A new action must be put on one side or the other on purpose.
        assertEquals(PageAction.entries.toSet(), shows + CoveredPage.KEPT)
    }

    @Test
    fun aBlurredVideosPlayButtonDoesNotReadItsFileNameAloud() {
        assertEquals("Play video", PrivateText.playLabel("IMG_0042.mp4", blurred = true))
        assertEquals("Play IMG_0042.mp4", PrivateText.playLabel("IMG_0042.mp4", blurred = false))
    }
}
