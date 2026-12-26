package com.markfoundry.gallery.ui.viewer.lift

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.cutout.CutoutSupport
import com.markfoundry.gallery.ui.viewer.LiveTextPick
import com.markfoundry.gallery.ui.viewer.ZOOM_START

/** What a press-and-hold on the photo comes to. */
internal enum class LiftVerdict {
    /** Nothing: not a photo the lift is for, a covered page, the model is on its way or declined, or a press is already at work. No buzz. */
    IGNORE,

    /** The model is not on the phone: the first press raises the consent sheet (or starts the download when the person allowed that). */
    ASK_MODEL,

    /** Find the subject. */
    RUN,
}

/** Everything the decision needs, so it is one pure function. */
internal data class LiftSituation(
    /** The photo is one the lift is for ([LiftGate.supported]) and is not a Motion Photo (those keep hold-to-play). */
    val supported: Boolean,
    /** The page is covered (a blurred folder, `ViewerVeil.covers`): never read, never run. */
    val covered: Boolean,
    /** Where the model file stands; null until the first answer. */
    val model: ModelUi?,
    /** The person said "Not now" to the sheet a press raised ([LiftAskPolicy]). */
    val askDeclined: Boolean,
)

internal object LiftGate {
    /**
     * The photo is one the lift can work on: the Cut out menu's rule ([CutoutSupport.canCutOut]: no video, GIF, vector, RAW or Trash, and
     * formats the phone decodes), and a photo of the library ([LiveTextPick.readable]: a file another app handed over, or one MediaStore
     * left untyped, has no row to decode).
     */
    fun supported(item: MediaItem, sdk: Int): Boolean =
        LiveTextPick.readable(item) && CutoutSupport.canCutOut(item.mime, item.name, item.isVideo, item.expiresSec > 0, sdk)

    fun decide(s: LiftSituation): LiftVerdict = when {
        !s.supported || s.covered -> LiftVerdict.IGNORE
        s.model is ModelUi.Ready -> LiftVerdict.RUN
        // The sheet is the one the menu entry raises (CutoutModelGate asks for a missing or damaged file, not while one is on its way).
        s.model is ModelUi.Missing || s.model is ModelUi.Corrupt -> if (s.askDeclined) LiftVerdict.IGNORE else LiftVerdict.ASK_MODEL
        else -> LiftVerdict.IGNORE
    }
}

/** One remembered bit. The app's private hints file keeps it (docs/CUTOUT.md); tests keep it in memory. */
internal interface LiftAskStore {
    var declined: Boolean
}

/**
 * "Not now" on the consent sheet that a press raised is remembered, and a press never raises the sheet again (the Cut out menu entry
 * still asks, and a model the person downloaded some other way is used). Back and a tap outside the sheet count as "Not now": the
 * sheet has no other answer ([com.markfoundry.gallery.ui.models.ModelDownloads.notNow]).
 */
internal class LiftAskPolicy(private val store: LiftAskStore) {
    val declined: Boolean get() = store.declined

    fun noteDeclined() {
        store.declined = true
    }
}

/** The buzz at each moment of a lift. */
internal enum class LiftBuzz { PRESS, LIFTED, NOTHING_THERE }

internal enum class LiftEvent { PRESSED, LIFTED, NO_SUBJECT, COULD_NOT }

internal object LiftFeel {
    /** Which buzz goes with [event]: the press at once, a lift confirms, anything that ends without a subject rejects. */
    fun buzz(event: LiftEvent): LiftBuzz = when (event) {
        LiftEvent.PRESSED -> LiftBuzz.PRESS
        LiftEvent.LIFTED -> LiftBuzz.LIFTED
        LiftEvent.NO_SUBJECT, LiftEvent.COULD_NOT -> LiftBuzz.NOTHING_THERE
    }
}

/**
 * How a lift looks. With the app's reduce-motion setting there is no shimmer and no rise, only a plain outline and the dim. Once the
 * photo is zoomed past where the detail layer starts and shown wider than the lift's preview ([pictureFits]) the photo itself is
 * drawn sharp from its original under the lift (`DetailLayer`), while the lifted picture is only the preview (at most 1600 px):
 * drawing it would make the subject softer than the photo around it, so then there is no picture, no rise and no shadow: the rest
 * of the photo is dimmed outside the outline ([picture] false) and the subject stays as the photo shows it.
 */
internal data class LiftLook(
    /** How much the rest of the photo is darkened: the owner's 35%. */
    val dim: Float,
    /** How much bigger the subject gets (0.03 is 3%): a few percent, taste. */
    val rise: Float,
    /** The outline's bright part runs round the edge. */
    val shimmer: Boolean,
    /** The ring at the finger pulses while the model works. */
    val pulse: Boolean,
    /** The lifted picture and its shadow are drawn (false: only the dim outside the outline, and the outline). */
    val picture: Boolean,
) {
    companion object {
        const val DIM = 0.35f
        const val RISE = 0.03f

        /** One lap of the shimmer: slow. Taste. */
        const val SHIMMER_MS = 2800

        /** One breath of the ring while the model works. Taste. */
        const val PULSE_MS = 900

        fun of(reducedMotion: Boolean): LiftLook =
            LiftLook(DIM, if (reducedMotion) 0f else RISE, shimmer = !reducedMotion, pulse = !reducedMotion, picture = true)

        /**
         * The lift's picture is drawn while the sharper layer is not on the photo yet ([zoom] up to where the detail layer starts) or
         * while the preview of [previewW] px is still 1:1 with the photo as shown, [shownWidthPx] wide. The line is the preview's width,
         * not a zoom number: on a 1080 px wide screen a 4:3 landscape photo (preview 1600 px wide) is 1:1 up to about 1.5x, a 3:4 portrait
         * one (preview 1200 px wide) only up to about 1.1x. A tall photo whose preview is narrower than the screen (9:16: 900 px) is
         * softer than the screen at rest as well, and is drawn all the same, as the app always did, until the detail layer comes in.
         */
        fun pictureFits(zoom: Float, shownWidthPx: Float, previewW: Int): Boolean = zoom <= ZOOM_START || shownWidthPx <= previewW
    }

    /** This look for a photo zoomed to [zoom] and shown [shownWidthPx] wide, the lift's preview being [previewW] px wide. */
    fun shown(zoom: Float, shownWidthPx: Float, previewW: Int): LiftLook =
        if (pictureFits(zoom, shownWidthPx, previewW)) this else copy(rise = 0f, picture = false)
}
