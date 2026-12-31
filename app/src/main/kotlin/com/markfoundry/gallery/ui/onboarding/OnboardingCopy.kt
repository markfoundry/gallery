package com.markfoundry.gallery.ui.onboarding

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.PartialKind
import java.text.NumberFormat
import java.util.Locale

/** One line of the welcome's three facts. */
data class WelcomeFact(val title: String, val body: String)

/** First-run wording from design 5.1 to 5.3, as plain values (unit-tested). The app's name comes from `R.string.app_name`. */
object OnboardingCopy {
    const val HEADLINE = "Your photos stay\nwith you"

    val FACTS = listOf(
        WelcomeFact("Nothing of yours is sent unless you ask", "${AppInfo.NAME} goes online to download model files you agree to, and to back up to a bucket you set up yourself, encrypted first. Nothing else."),
        WelcomeFact("Trash first", "Deleted items wait 30 days before they go."),
        WelcomeFact("Yours to shape", "Four Looks and a setting for every detail."),
    )

    fun button(action: WelcomeAction): String = when (action) {
        WelcomeAction.REQUEST -> "Allow access to photos"
        WelcomeAction.OPEN_SETTINGS -> "Open settings"
    }

    /** Under the button. Android 11 and 12 call the permission "Files and media". */
    fun helper(action: WelcomeAction, sdk: Int): String = when (action) {
        WelcomeAction.REQUEST -> "Android asks next. Choose all photos or only some."
        WelcomeAction.OPEN_SETTINGS -> "Photo access is off. Turn it on under Permissions > ${if (sdk >= 33) "Photos and videos" else "Files and media"}."
    }

    /**
     * The banner over the grid under partial access. Photos the user chose are "selected"; with only one of the two kinds
     * allowed everything of that kind is shown and nothing was selected, so it says which kind is missing instead.
     */
    fun partialBanner(count: Int, locale: Locale = Locale.getDefault(), kind: PartialKind = PartialKind.CHOSEN): String = when (kind) {
        PartialKind.PHOTOS_ONLY -> "Showing photos only. Videos are not allowed."
        PartialKind.VIDEOS_ONLY -> "Showing videos only. Photos are not allowed."
        PartialKind.CHOSEN -> if (count == 1) "Showing 1 selected photo" else "Showing ${NumberFormat.getIntegerInstance(locale).format(count)} selected photos"
    }

    /** "Select more" opens the system's photo chooser, which exists only for chosen photos; "Allow all" is offered always. */
    fun offersSelectMore(kind: PartialKind): Boolean = kind == PartialKind.CHOSEN

    const val SELECT_MORE = "Select more"
    const val ALLOW_ALL = "Allow all"

    /** The banner's accessibility action, the non-gesture path for swiping it away (design 8). */
    const val HIDE_BANNER = "Hide for now"

    const val SHEET_TITLE = "Skip the extra confirmations"

    fun sheetBody(appName: String) =
        "Android asks you to confirm every time an app moves or deletes a photo. Allow media management and $appName can do it in one tap."

    const val SHEET_TRASH = "Deleted items still go to Trash for 30 days."
    const val SHEET_ALLOW = "Allow"
    const val SHEET_NOT_NOW = "Not now"

    /** Cold start while the library is read (design 5.4), shown only when it takes a while. */
    const val LOADING = "Reading your library..."

    fun notice(notice: Notice): String = when (notice) {
        Notice.SHOWING_ALL -> "Showing all photos"
        Notice.MEDIA_MANAGEMENT_ON -> "Media management is on"
    }
}
