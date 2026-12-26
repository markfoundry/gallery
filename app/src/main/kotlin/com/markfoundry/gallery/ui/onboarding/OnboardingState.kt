package com.markfoundry.gallery.ui.onboarding

import android.Manifest
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.ManageStatus
import org.json.JSONObject

/** What the welcome's one button does (design 5.1). */
enum class WelcomeAction {
    /** Show Android's photo-access dialog. */
    REQUEST,

    /** Android has stopped showing the dialog (said no twice): open the app's page in system settings. */
    OPEN_SETTINGS,
}

/** Snackbars the first-run flow raises (design 5.2 and 5.3). */
enum class Notice { SHOWING_ALL, MEDIA_MANAGEMENT_ON }

/**
 * The one thing about photo access that Android does not say again on its own, kept in `onboarding.json`: whether it has
 * refused since access was last granted. Android's "would explain" flag (rationale) is true after one "Don't allow" and
 * false again after the second, when it stops asking, which looks the same as "never asked" or "dialog dismissed with
 * back". Remembering that it was true once tells those apart.
 */
data class OnboardingMemory(val refusedBefore: Boolean = false) {
    fun toJson(): String = JSONObject().put(KEY_REFUSED, refusedBefore).toString()

    companion object {
        private const val KEY_REFUSED = "refusedBefore"

        /** A missing or broken file starts from the defaults. */
        fun fromJson(text: String?): OnboardingMemory = try {
            OnboardingMemory(refusedBefore = JSONObject(text ?: return OnboardingMemory()).optBoolean(KEY_REFUSED, false))
        } catch (_: Exception) {
            OnboardingMemory()
        }
    }
}

/**
 * The first-run flow (design 5.1 to 5.3) as a pure function of what Android and the settings say right now. Nothing here
 * reads the platform: the caller passes it in, so every combination is a unit test.
 *
 * @property access what the user lets the app see (re-read on every resume).
 * @property rationale Android would explain the request (`shouldShowRequestPermissionRationale` for photos): it said no
 *   once and will show the dialog again.
 * @property manage media-management special access: UNSUPPORTED below Android 12.
 * @property managePrompted `AppSettings.manageMediaPrompted`: the one-time offer was answered, or the choice was made elsewhere.
 * @property onboardingDone `AppSettings.onboardingDone`: the welcome has led to a library once.
 * @property bannerDismissed the partial-access banner was swiped away in this session.
 * @property smartFeaturesAsked `AppSettings.smartFeaturesAsked`: the "one download for the smart features" step was answered.
 * @property tourOfferDismissed `AppSettings.tourOfferDismissed`: the "Take the tour" card was closed.
 * @property tourSeen `AppSettings.tourSeen`: the tour was finished or skipped once.
 * @property smartModelsLeft some model is neither on the phone nor allowed yet ([com.markfoundry.gallery.ml.SmartSetup.toAsk]
 *   is not empty); null while that is still being read, so nothing is offered on a guess.
 * @property tourRunning the tour is on screen now.
 */
data class OnboardingState(
    val access: Access,
    val rationale: Boolean = false,
    val memory: OnboardingMemory = OnboardingMemory(),
    val manage: ManageStatus = ManageStatus.NOT_ALLOWED,
    val managePrompted: Boolean = false,
    val onboardingDone: Boolean = false,
    val bannerDismissed: Boolean = false,
    val smartFeaturesAsked: Boolean = false,
    val tourOfferDismissed: Boolean = false,
    val tourSeen: Boolean = false,
    val smartModelsLeft: Boolean? = null,
    val tourRunning: Boolean = false,
) {
    /** The welcome and what its button does, or null when the library can show. Shown whenever access is NONE. */
    val welcome: WelcomeAction?
        get() = when {
            access != Access.NONE -> null
            memory.refusedBefore && !rationale -> WelcomeAction.OPEN_SETTINGS
            else -> WelcomeAction.REQUEST
        }

    /** "Showing n selected photos" at the top of the grid, until swiped away for the session. */
    val showPartialBanner: Boolean get() = access == Access.PARTIAL && !bannerDismissed

    /**
     * The "One download for the smart features" step, shown once: after the photo permission result (the library is read
     * behind it), and, for a person who already had the app (`onboardingDone` before this step existed), at the next launch
     * when some model is still missing. No record is kept of a "Not now" on a single model's sheet, so a model that was only
     * ever declined there counts as missing; answering this step (either way) ends the question for good.
     */
    val offerSmartFeatures: Boolean get() = access != Access.NONE && !smartFeaturesAsked && smartModelsLeft == true

    /** Write `smartFeaturesAsked` without asking: there is nothing left to ask (every model is on the phone or allowed). */
    val markSmartFeaturesAsked: Boolean get() = access != Access.NONE && !smartFeaturesAsked && smartModelsLeft == false

    /** The step is not in the way: answered, or nothing to ask. False while it is still being worked out. */
    private val smartStepSettled: Boolean get() = smartFeaturesAsked || smartModelsLeft == false

    /**
     * The one-time media-management sheet, asked only once a grid is on screen ([gridShown]), after the smart features step
     * and never on top of the tour (it comes 600 ms after the tour ends or is skipped).
     */
    fun offerManageMedia(gridShown: Boolean): Boolean =
        gridShown && access != Access.NONE && manage == ManageStatus.NOT_ALLOWED && !managePrompted && smartStepSettled && !tourRunning

    /**
     * The small "Take the tour" card at the top of the Photos grid: until it is closed or the tour has been taken, never while
     * the smart features step or the tour is up. It is an offer: nothing starts by itself.
     */
    fun offerTourCard(gridShown: Boolean): Boolean =
        gridShown && access != Access.NONE && smartStepSettled && !tourRunning && !tourSeen && !tourOfferDismissed

    /** Write `onboardingDone`: the library is reachable (also when access was granted before the first launch). */
    val markOnboardingDone: Boolean get() = access != Access.NONE && !onboardingDone

    /**
     * Write `manageMediaPrompted`: media management is on, however it got there. Turning it off later is then a choice the
     * user made, so the offer never comes back.
     */
    val markManagePrompted: Boolean get() = manage == ManageStatus.ALLOWED && !managePrompted

    /** The memory to keep after reading Android again (on resume, when access changes). */
    fun observed(): OnboardingMemory = when {
        access != Access.NONE -> OnboardingMemory(refusedBefore = false)
        rationale -> OnboardingMemory(refusedBefore = true)
        else -> memory
    }

    /**
     * The memory after the system dialog came back, with this state's [access] and [rationale] read after it. [quick]: it
     * came back faster than a person can answer, so Android refused without showing anything (a refusal from before this
     * memory existed).
     */
    fun afterRequest(quick: Boolean): OnboardingMemory =
        if (access == Access.NONE && !rationale && quick) OnboardingMemory(refusedBefore = true) else observed()

    companion object {
        /** A permission result sooner than this after the request had no dialog behind it (156 ms measured on API 35). */
        const val QUICK_RESULT_MS = 500L

        /**
         * Android refused without showing anything: an answer for [answered] permissions came back within [QUICK_RESULT_MS].
         * An empty answer is a request Android dropped (another was already showing), never a refusal.
         */
        fun noDialogShown(elapsedMs: Long, answered: Int): Boolean = answered > 0 && elapsedMs < QUICK_RESULT_MS

        /** The permissions whose rationale says whether Android will ask again (never media location: it has no dialog). */
        @Suppress("InlinedApi") // READ_MEDIA_* are string constants the compiler copies in, used only when sdk >= 33
        fun accessPermissions(sdk: Int): List<String> =
            if (sdk >= 33) listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO) else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)

        /** "Showing all photos" when selected photos become all photos. */
        fun accessNotice(before: Access, after: Access): Notice? =
            if (before == Access.PARTIAL && after == Access.FULL) Notice.SHOWING_ALL else null

        /** "Media management is on" when the user comes back from the system page with it on; nothing otherwise. */
        fun manageNotice(awaiting: Boolean, nowAllowed: Boolean): Notice? =
            if (awaiting && nowAllowed) Notice.MEDIA_MANAGEMENT_ON else null
    }
}
