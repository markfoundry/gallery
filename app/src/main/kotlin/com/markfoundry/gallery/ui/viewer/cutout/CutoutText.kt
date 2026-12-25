package com.markfoundry.gallery.ui.viewer.cutout

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.cutout.CutoutFailure
import com.markfoundry.gallery.ui.models.ModelsText
import java.util.Locale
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

    /** Under the title of the model panel while the file is being fetched or waited for. */
    const val MODEL_NOTE = "The cut-out starts by itself when the file is here."
    const val WAITING_FOR_WIFI = "Waiting for Wi-Fi. Downloads use Wi-Fi unless you allow mobile data, and wait while the battery is low."

    /** The model panel's title: the file is not on the phone, so there is nothing to find the subject with yet. */
    fun modelTitle(ui: ModelUi): String = when (ui) {
        ModelUi.Ready, is ModelUi.Missing, is ModelUi.Corrupt -> "Cut out needs a model"
        is ModelUi.Waiting -> "Waiting to download"
        is ModelUi.Downloading, is ModelUi.Retrying -> "Downloading the model"
        is ModelUi.Failed -> "The model was not downloaded"
    }

    /** The model panel's sentence: what is needed, or where the download stands, or plainly why it failed (the words of the download screens). */
    fun modelBody(ui: ModelUi, model: CatalogModel, locale: Locale): String = when (ui) {
        ModelUi.Ready, is ModelUi.Missing ->
            "${AppInfo.NAME} needs a small model file (${SizeFormat.bytes(model.totalBytes, locale)}) to find the subject. " +
                "It is downloaded once, after you say yes, and then runs on this phone."
        is ModelUi.Corrupt -> "The model file on this phone is damaged. Download it again."
        is ModelUi.Waiting -> (if (ui.onMobile) "Waiting for a connection." else WAITING_FOR_WIFI) + " $MODEL_NOTE"
        is ModelUi.Downloading, is ModelUi.Retrying -> ModelsText.stateLine(ui, model, 0, locale) + ". $MODEL_NOTE"
        is ModelUi.Failed -> ModelsText.failureLine(ui.failure, model, locale)
    }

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
