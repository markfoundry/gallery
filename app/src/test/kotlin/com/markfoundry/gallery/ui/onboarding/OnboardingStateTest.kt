package com.markfoundry.gallery.ui.onboarding

import android.Manifest
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.ManageStatus
import com.markfoundry.gallery.data.MediaManage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingStateTest {
    private val fresh = OnboardingState(Access.NONE)
    private val refused = OnboardingMemory(refusedBefore = true)

    /** What Android says after a dialog, applied the way the app does: the new state, then its memory. */
    private fun OnboardingState.answered(access: Access, rationale: Boolean, quick: Boolean = false): OnboardingState {
        val after = copy(access = access, rationale = rationale)
        return after.copy(memory = after.afterRequest(quick))
    }

    // Photo access

    @Test
    fun aFreshInstallShowsTheWelcomeAndNothingElse() {
        assertEquals(WelcomeAction.REQUEST, fresh.welcome)
        assertFalse(fresh.showPartialBanner)
        assertFalse(fresh.offerManageMedia(gridShown = true))
        assertFalse(fresh.markOnboardingDone)
    }

    @Test
    fun allPhotosGoesStraightToTheLibrary() {
        val s = fresh.answered(Access.FULL, rationale = false)
        assertNull(s.welcome)
        assertFalse(s.showPartialBanner)
        assertTrue(s.markOnboardingDone)
        assertEquals(OnboardingMemory(), s.memory)
    }

    @Test
    fun selectedPhotosShowTheBannerNotTheWelcome() {
        val s = fresh.answered(Access.PARTIAL, rationale = false)
        assertNull(s.welcome)
        assertTrue(s.showPartialBanner)
        assertTrue(s.markOnboardingDone)
        assertFalse("swiped away for the session", s.copy(bannerDismissed = true).showPartialBanner)
    }

    @Test
    fun oneNoStillAsksAgain() {
        val s = fresh.answered(Access.NONE, rationale = true)
        assertTrue(s.memory.refusedBefore)
        assertEquals(WelcomeAction.REQUEST, s.welcome)
    }

    @Test
    fun aSecondNoOpensSettings() {
        val s = fresh.answered(Access.NONE, rationale = true).answered(Access.NONE, rationale = false)
        assertEquals(WelcomeAction.OPEN_SETTINGS, s.welcome)
        assertTrue("stays after a restart", s.copy(rationale = false).observed().refusedBefore)
    }

    @Test
    fun dismissingTheDialogWithBackIsNotANo() {
        // Android 11+: back or a tap outside leaves rationale false, like "never asked".
        val once = fresh.answered(Access.NONE, rationale = false)
        assertEquals(WelcomeAction.REQUEST, once.welcome)
        val twice = once.answered(Access.NONE, rationale = false)
        assertEquals(WelcomeAction.REQUEST, twice.welcome)
    }

    @Test
    fun dismissingAfterOneNoStillAsks() {
        val s = fresh.answered(Access.NONE, rationale = true).answered(Access.NONE, rationale = true)
        assertEquals(WelcomeAction.REQUEST, s.welcome)
    }

    @Test
    fun aRefusalWithNoDialogOpensSettings() {
        // Refused twice before this memory existed (an older build): Android answers at once and shows nothing.
        val s = fresh.answered(Access.NONE, rationale = false, quick = true)
        assertEquals(WelcomeAction.OPEN_SETTINGS, s.welcome)
    }

    @Test
    fun onlyAFastNonEmptyAnswerMeansNoDialog() {
        assertTrue("156 ms measured on API 35", OnboardingState.noDialogShown(elapsedMs = 156, answered = 5))
        assertFalse("a person answered", OnboardingState.noDialogShown(elapsedMs = 4_000, answered = 5))
        // A second tap while the dialog opens: Android drops it and answers at once with nothing.
        assertFalse(OnboardingState.noDialogShown(elapsedMs = 20, answered = 0))
        assertFalse(OnboardingState.noDialogShown(elapsedMs = OnboardingState.QUICK_RESULT_MS, answered = 5))
    }

    @Test
    fun aQuickGrantIsJustAGrant() {
        assertNull(fresh.answered(Access.FULL, rationale = false, quick = true).welcome)
    }

    @Test
    fun grantingInSettingsAfterTwoNosClearsTheRefusal() {
        val blocked = OnboardingState(Access.NONE, rationale = false, memory = refused)
        val granted = blocked.copy(access = Access.FULL)
        assertEquals(OnboardingMemory(), granted.observed())
        assertNull(granted.copy(memory = granted.observed()).welcome)
    }

    @Test
    fun androidOfferingTheDialogAgainBeatsTheMemory() {
        val s = OnboardingState(Access.NONE, rationale = true, memory = refused)
        assertEquals(WelcomeAction.REQUEST, s.welcome)
    }

    @Test
    fun revokedLaterInSettingsShowsTheWelcomeAgain() {
        val library = OnboardingState(Access.FULL, onboardingDone = true)
        // Turned off in system settings: Android counts it as one no and will ask again.
        val revoked = library.copy(access = Access.NONE, rationale = true)
        assertEquals(WelcomeAction.REQUEST, revoked.welcome)
        assertFalse(revoked.markOnboardingDone)
        val remembered = revoked.copy(memory = revoked.observed())
        assertTrue(remembered.memory.refusedBefore)
        assertEquals(WelcomeAction.OPEN_SETTINGS, remembered.answered(Access.NONE, rationale = false).welcome)
    }

    @Test
    fun resetByAndroidAfterAGrantAsksAgain() {
        // Unused-app permission reset clears Android's flags: no rationale, and the grant cleared the memory.
        val reset = OnboardingState(Access.FULL).let { it.copy(memory = it.observed()) }.copy(access = Access.NONE, rationale = false)
        assertEquals(WelcomeAction.REQUEST, reset.welcome)
    }

    @Test
    fun selectedThenAllShowsAllPhotos() {
        val partial = fresh.answered(Access.PARTIAL, rationale = false)
        val all = partial.answered(Access.FULL, rationale = false)
        assertFalse(all.showPartialBanner)
        assertEquals(Notice.SHOWING_ALL, OnboardingState.accessNotice(partial.access, all.access))
    }

    @Test
    fun onboardingIsMarkedDoneOnce() {
        val preGranted = OnboardingState(Access.FULL, onboardingDone = false)
        assertNull(preGranted.welcome)
        assertTrue(preGranted.markOnboardingDone)
        assertFalse(preGranted.copy(onboardingDone = true).markOnboardingDone)
        assertFalse("never while access is NONE", fresh.markOnboardingDone)
    }

    // Media management

    @Test
    fun theOfferWaitsForAGridAndAccess() {
        val library = OnboardingState(Access.FULL)
        assertFalse(library.offerManageMedia(gridShown = false))
        assertTrue(library.offerManageMedia(gridShown = true))
        assertTrue(OnboardingState(Access.PARTIAL).offerManageMedia(gridShown = true))
        assertFalse(OnboardingState(Access.NONE).offerManageMedia(gridShown = true))
    }

    @Test
    fun theOfferIsAskedOnce() {
        val answered = OnboardingState(Access.FULL, managePrompted = true)
        assertFalse(answered.offerManageMedia(gridShown = true))
    }

    @Test
    fun notOfferedBelowAndroid12() {
        val api30 = OnboardingState(Access.FULL, manage = MediaManage.status(granted = false, sdk = 30))
        assertEquals(ManageStatus.UNSUPPORTED, api30.manage)
        assertFalse(api30.offerManageMedia(gridShown = true))
        assertFalse(api30.markManagePrompted)
    }

    @Test
    fun alreadyAllowedIsNeverOfferedAndCountsAsAnswered() {
        val allowed = OnboardingState(Access.FULL, manage = ManageStatus.ALLOWED)
        assertFalse(allowed.offerManageMedia(gridShown = true))
        assertTrue(allowed.markManagePrompted)
        // Turned off later: the user chose that, so no nagging.
        val turnedOff = allowed.copy(managePrompted = true, manage = ManageStatus.NOT_ALLOWED)
        assertFalse(turnedOff.offerManageMedia(gridShown = true))
        assertFalse(turnedOff.markManagePrompted)
    }

    @Test
    fun comingBackWithMediaManagementOnSaysSo() {
        assertEquals(Notice.MEDIA_MANAGEMENT_ON, OnboardingState.manageNotice(awaiting = true, nowAllowed = true))
        assertNull("declined on the system page: nothing", OnboardingState.manageNotice(awaiting = true, nowAllowed = false))
        assertNull("not from the offer", OnboardingState.manageNotice(awaiting = false, nowAllowed = true))
    }

    @Test
    fun onlySelectedToAllSaysShowingAll() {
        for (before in Access.entries) for (after in Access.entries) {
            val expected = if (before == Access.PARTIAL && after == Access.FULL) Notice.SHOWING_ALL else null
            assertEquals("$before -> $after", expected, OnboardingState.accessNotice(before, after))
        }
    }

    // Every combination at once

    @Test
    fun everyCombinationKeepsTheRules() {
        for (access in Access.entries) for (rationale in listOf(false, true)) for (refusedBefore in listOf(false, true))
            for (manage in ManageStatus.entries) for (prompted in listOf(false, true)) for (done in listOf(false, true))
                for (dismissed in listOf(false, true)) for (grid in listOf(false, true)) {
                    val s = OnboardingState(access, rationale, OnboardingMemory(refusedBefore), manage, prompted, done, dismissed)
                    val name = s.toString()
                    assertEquals(name, access == Access.NONE, s.welcome != null)
                    assertEquals(name, access == Access.NONE && refusedBefore && !rationale, s.welcome == WelcomeAction.OPEN_SETTINGS)
                    assertEquals(name, access == Access.PARTIAL && !dismissed, s.showPartialBanner)
                    assertEquals(name, grid && access != Access.NONE && manage == ManageStatus.NOT_ALLOWED && !prompted, s.offerManageMedia(grid))
                    assertEquals(name, access != Access.NONE && !done, s.markOnboardingDone)
                    assertEquals(name, manage == ManageStatus.ALLOWED && !prompted, s.markManagePrompted)
                    // Access wipes the memory; NONE keeps it unless Android says it will ask (then it has refused once).
                    val kept = s.observed().refusedBefore
                    assertEquals(name, if (access != Access.NONE) false else rationale || refusedBefore, kept)
                    // A quick answer only ever adds a refusal while access is NONE and Android would not explain.
                    assertEquals(name, kept || (access == Access.NONE && !rationale), s.afterRequest(quick = true).refusedBefore)
                    assertEquals(name, kept, s.afterRequest(quick = false).refusedBefore)
                }
    }

    // Plumbing

    @Test
    fun rationaleIsReadFromThePhotoPermissions() {
        assertEquals(listOf(Manifest.permission.READ_EXTERNAL_STORAGE), OnboardingState.accessPermissions(30))
        assertEquals(listOf(Manifest.permission.READ_EXTERNAL_STORAGE), OnboardingState.accessPermissions(32))
        assertEquals(listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO), OnboardingState.accessPermissions(33))
        assertEquals(listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO), OnboardingState.accessPermissions(36))
        for (sdk in 30..36) assertFalse(Manifest.permission.ACCESS_MEDIA_LOCATION in OnboardingState.accessPermissions(sdk))
    }

    @Test
    fun theMemoryFileRoundTripsAndForgivesDamage() {
        assertEquals(refused, OnboardingMemory.fromJson(refused.toJson()))
        assertEquals(OnboardingMemory(), OnboardingMemory.fromJson(OnboardingMemory().toJson()))
        assertEquals(OnboardingMemory(), OnboardingMemory.fromJson(null))
        assertEquals(OnboardingMemory(), OnboardingMemory.fromJson("{broken"))
        assertEquals(OnboardingMemory(), OnboardingMemory.fromJson("""{"somethingElse":1}"""))
        assertEquals(refused, OnboardingMemory.fromJson("""{"refusedBefore":true,"later":"field"}"""))
    }
}
