package com.markfoundry.gallery.ui.viewer.cutout

import com.markfoundry.gallery.ml.cutout.CutoutFailure
import kotlin.math.roundToInt

/** What the person is told, in one place. */
internal object CutoutText {
    const val MENU = "Cut out subject"
    const val TITLE = "Cut out subject"
    const val FINDING = "Finding the subject"
    const val FINDING_BODY = "This happens on your phone."
    const val NO_SUBJECT = "No subject found"
    const val NO_SUBJECT_BODY = "Nothing in this photo stands out from its background. A clear person, pet or object works best."
    const val BACKGROUND = "Background"

    /** Under the background choices: they change what is drawn here, not what Share, Save and Copy make. */
    const val BACKGROUND_NOTE = "The background is for the preview only. Files stay see-through."
    const val SOFTEN = "Soften edge"
    const val STICKER = "Sticker"
    const val SHARE = "Share"
    const val SAVE = "Save"
    const val COPY = "Copy"

    /** What each button does, for a screen reader (the labels are short so they fit at large text sizes). */
    const val SHARE_HINT = "Share as a PNG with a see-through background"
    const val SAVE_HINT = "Save a new PNG copy. The original is not changed"
    const val COPY_HINT = "Copy to the clipboard"
    const val CLOSE = "Close"
    const val TRY_AGAIN = "Try again"
    const val PREVIEW = "Cut-out subject on a background"

    const val SAVED = "Saved a new PNG copy"
    const val COPIED = "Copied to the clipboard"
    const val COULD_NOT_SHARE = "Could not make the PNG to share"
    const val COULD_NOT_SAVE = "Could not save the PNG copy"
    const val COULD_NOT_COPY = "Could not copy the cut-out"

    fun failureTitle(f: CutoutFailure): String = when (f) {
        CutoutFailure.MODEL -> "Cut out is not available"
        CutoutFailure.UNREADABLE -> "This photo could not be opened"
        CutoutFailure.ANIMATED -> "Animated pictures can't be cut out"
        CutoutFailure.MEMORY -> "This photo is too large to cut out"
    }

    fun failureBody(f: CutoutFailure): String = when (f) {
        CutoutFailure.MODEL -> "The cut-out model could not start on this phone."
        CutoutFailure.UNREADABLE -> "It may have been moved or deleted."
        CutoutFailure.ANIMATED -> "Only still photos can be cut out."
        CutoutFailure.MEMORY -> "There is not enough free memory. Close other apps and try again."
    }

    /** Only a problem that may pass offers another try. */
    fun canRetry(f: CutoutFailure): Boolean = f == CutoutFailure.UNREADABLE || f == CutoutFailure.MEMORY

    fun softness(amount: Float): String = "${(amount.coerceIn(0f, 1f) * 100).roundToInt()}%"
}
