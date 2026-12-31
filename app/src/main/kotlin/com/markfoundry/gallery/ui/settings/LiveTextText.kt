package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.TextCounts
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ml.ocr.TextIndexTuning
import com.markfoundry.gallery.ml.ocr.TextNotices
import com.markfoundry.gallery.ml.ocr.TextProgress
import com.markfoundry.gallery.ml.ocr.TextWorkState
import com.markfoundry.gallery.ml.smart.SmartNotices
import java.util.Locale

/** The one button the text index row offers. */
enum class TextAction { SCAN_NOW, PAUSE, RESUME, NONE }

/** Everything the Live Text page needs to say, from the state. Pure, so the copy and the rules are unit tested. */
object LiveTextText {
    const val LIMITS = "It reads printed Chinese and English only. It does not read handwriting or Hindi yet, and text that is upside down is missed. " +
        "In small English print it sometimes leaves out the spaces between words."
    /** The two sentences on the card at the top of the page; the paragraphs below are behind "How it works". */
    const val LEAD = "Copy text from a photo and find photos by the words in them. It runs on this phone and never sends a photo or a word."
    const val PRIVACY = "Live Text never sends a photo or a word. Its two model files (about 16 MB) are downloaded once, after you say yes, and then run on this phone."
    const val STORED = "The words it finds are kept in the app's own storage, as plain text that only ${AppInfo.NAME} can open. " +
        "Photos in the Trash, in hidden albums and in the Vault are never read."

    /** The honest paragraph at the top of the page, with how long a first pass over [photos] takes. */
    fun about(photos: Int): String {
        val time = SmartNotices.estimate(photos, slow = TextIndexTuning.SCAN_RATE_SLOW, fast = TextIndexTuning.SCAN_RATE_FAST)
        val scan = if (photos > 0) {
            "Reading all ${SizeFormat.count(photos)} photos takes $time, then new ones are added in moments."
        } else {
            "Reading takes a few minutes for every hundred photos, then new ones are added in moments."
        }
        return "Open a photo and tap Text to copy the words in it or share them. Search finds a photo by the words in it, " +
            "like a Wi-Fi password in a screenshot or a name on a sign. The model files read each photo on this phone. $scan"
    }

    /** What the Index row's button does now. Nothing without the model files: there is nothing to read with. */
    fun action(index: Boolean, p: TextProgress, work: TextWorkState, paused: Boolean, modelReady: Boolean = true): TextAction = when {
        !index || !modelReady -> TextAction.NONE
        work.running || work.waiting -> TextAction.PAUSE
        paused && !p.complete -> TextAction.RESUME
        p.total > 0 && !p.complete -> TextAction.SCAN_NOW
        else -> TextAction.NONE
    }

    /** The line under "Text index". [retrying]: the scan status line says the pass waited for another scan (or a Vault import stopped it), and it is queued for its retry. */
    fun indexLine(
        on: Boolean,
        index: Boolean,
        bytes: Long,
        counts: TextCounts,
        p: TextProgress,
        work: TextWorkState,
        paused: Boolean,
        onlyWhileCharging: Boolean,
        locale: Locale = Locale.getDefault(),
        modelReady: Boolean = true,
        retrying: Boolean = false,
    ): String {
        val counted = if (p.total > 0) TextNotices.counted(p, locale) else null
        val size = if (bytes > 0) SizeFormat.bytes(bytes, locale) else null
        return when {
            !on -> if (size != null) "Live Text is off. The index is kept ($size)." else "Live Text is off."
            !index -> if (size != null) "Search is off. The text index is kept ($size)." else "Search is off."
            !modelReady -> "Waiting for the model files. Download them under Model files above" + (size?.let { ". The text index is kept ($it)" } ?: "")
            work.running -> listOfNotNull(counted ?: "Getting ready", TextNotices.timeLeft(p)).joinToString(". ")
            // A pass that waited for another scan (or that a Vault import stopped) is queued for its retry: the line under it says why,
            // and the charger is not the reason.
            work.waiting && retrying -> listOfNotNull("Will try again in a few minutes", counted).joinToString(". ")
            work.waiting && onlyWhileCharging -> listOfNotNull("Waits for the charger. Turn off Only while charging to start now", counted).joinToString(". ")
            work.waiting -> listOfNotNull("Waits until the battery is not low", counted).joinToString(". ")
            paused && !p.complete -> "Paused" + (counted?.let { ". $it" } ?: "")
            p.total == 0 -> "No photos to read yet."
            p.complete -> "Up to date: ${SizeFormat.count(p.total, locale)} photos, ${SizeFormat.count(counts.withText, locale)} with text" + (size?.let { ", $it" } ?: "")
            else -> counted ?: "Not started"
        }
    }

    /** The line the viewer's chip speaks and shows when the model files are not on the phone. */
    const val OFFER_CHIP = "Get Live Text"
    const val OFFER_DESCRIPTION = "Get Live Text. Double tap to see the model files it needs, then choose to download them."

    /** A spoken progress line that changes only every 10 percent, so TalkBack is not flooded. */
    fun spokenProgress(p: TextProgress): String = "Indexed ${(p.fraction * 10).toInt() * 10} percent"

    /** The confirm text of "Delete the text index". */
    fun deleteBody(bytes: Long, indexOn: Boolean, locale: Locale = Locale.getDefault()): String =
        "The text index (${SizeFormat.bytes(bytes, locale)}) is removed. Your photos are not touched. " +
            if (indexOn) "With Search text in photos on, Photos starts reading again from the beginning." else "Scan now builds it again."
}
