package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ml.smart.ModelPhase
import com.markfoundry.gallery.ml.smart.SmartIndexState
import com.markfoundry.gallery.ml.smart.SmartModelFiles
import com.markfoundry.gallery.ml.smart.SmartModelState
import com.markfoundry.gallery.ml.smart.SmartNotices
import com.markfoundry.gallery.ml.smart.SmartProgress
import com.markfoundry.gallery.ml.smart.SmartTuning
import com.markfoundry.gallery.ml.smart.SmartWorkState
import java.util.Locale

/** The one button the Index row offers. */
enum class SmartAction { SCAN_NOW, PAUSE, RESUME, NONE }

/** Everything the Smart search page needs to say, from the state. Pure, so the copy and the rules are unit tested. */
object SmartSearchText {
    const val ENGLISH = "Search in English. Smart search does not read text in photos, and it does not know people's names, places or artworks."
    const val PRIVACY = "Smart search never sends a photo or a search. ${AppInfo.NAME} goes online for it only to download the model files, and only after you say yes."
    const val DOWNLOAD = "Download (about 150 MB)"

    /** The two sentences on the card at the top of the page; [about], [PRIVACY] and [ENGLISH] are behind [HOW_IT_WORKS]. */
    const val LEAD = "Type what you are looking for, like bike or Christmas tree. It runs on this phone and never sends a photo or a search."
    const val HOW_IT_WORKS = "How it works"

    /** The link under the Model files line while nothing is on the phone, and the title of the sheet that names the files. */
    const val FOLDER_LINK = "Files a folder needs"
    val FOLDER_INTRO: String = "To add the model files yourself, pick a folder that has all ${SmartModelFiles.ALL.size} of these files."

    /** The files a folder must hold, by name, for "pick a folder": all of them, as the model state checks. */
    val FOLDER_FILES: String = "all ${SmartModelFiles.ALL.size} of these: " + SmartModelFiles.ALL.joinToString(", ") { it.name }

    /** The honest paragraph at the top of the page, with how long a first scan of [photos] takes. */
    fun about(photos: Int): String {
        val time = SmartNotices.estimate(photos, slow = SmartTuning.SCAN_RATE_SLOW, fast = SmartTuning.SCAN_RATE_FAST)
        val scan = if (photos > 0) {
            "A first scan of your ${SizeFormat.count(photos)} photos and videos takes $time with Scan now. When Photos scans by " +
                "itself it keeps to a small share of the processor so the phone stays cool, so the time on the clock can be longer. " +
                "After that new ones are added in moments."
        } else {
            "A first scan takes a few minutes for every thousand photos, then new ones are added in moments."
        }
        return "Type what you are looking for, like bike, juice or Christmas tree, and ${AppInfo.NAME} finds the pictures that " +
            "show it. A model on this phone looks at a small copy of each photo once and remembers what is in it. " +
            "${AppInfo.NAME} downloads the model files (about 150 MB) after you say yes, or you can add them from a folder. $scan"
    }

    fun modelState(m: SmartModelState): String = when (m.phase) {
        // Not "Downloaded": the files may have come from a folder.
        ModelPhase.READY -> "On this phone"
        ModelPhase.INSTALLING -> if (m.total > 0) "${(m.copied * 100 / m.total).coerceIn(0, 100)}%" else "Copying"
        ModelPhase.WRONG_FILE -> "Wrong file"
        ModelPhase.NOT_INSTALLED -> if (m.missing.isNotEmpty()) "${SmartModelFiles.ALL.size - m.missing.size} of ${SmartModelFiles.ALL.size}" else "Not on this phone"
    }

    /** The line under "Model files". */
    fun modelsLine(m: SmartModelState, installedBytes: Long, locale: Locale = Locale.getDefault()): String = when (m.phase) {
        ModelPhase.READY -> "${SizeFormat.bytes(installedBytes, locale)} in the app's own storage, checked against their fingerprints"
        ModelPhase.INSTALLING -> "Copying ${SizeFormat.bytes(m.copied, locale)} of ${SizeFormat.bytes(m.total, locale)} and checking each file"
        ModelPhase.WRONG_FILE -> "${m.problem ?: "A file was not the expected one"}. It was not kept. Pick the files again."
        ModelPhase.NOT_INSTALLED -> buildString {
            m.problem?.let { append(it).append(". ") }
            if (m.missing.isNotEmpty()) {
                append("Still needed: ").append(m.missing.joinToString(", "))
            } else {
                // The file names are behind [FOLDER_LINK]: five raw names in a row's line break mid-word.
                append("About 150 MB. Download them, or add them from a folder")
            }
        }
    }

    /** What the Index row's button does now. */
    fun action(enabled: Boolean, ready: Boolean, index: SmartIndexState, p: SmartProgress, work: SmartWorkState, paused: Boolean): SmartAction = when {
        !enabled || !ready || index.newer -> SmartAction.NONE
        work.running || work.waiting -> SmartAction.PAUSE
        paused && !p.complete -> SmartAction.RESUME
        p.total > 0 && !p.complete -> SmartAction.SCAN_NOW
        else -> SmartAction.NONE
    }

    /** The line under "Index". */
    fun indexLine(
        enabled: Boolean,
        ready: Boolean,
        index: SmartIndexState,
        p: SmartProgress,
        work: SmartWorkState,
        paused: Boolean,
        onlyWhileCharging: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String {
        val counted = if (p.total > 0) SmartNotices.counted(p, locale) else null
        val size = if (index.bytes > 0) SizeFormat.bytes(index.bytes, locale) else null
        return when {
            index.newer -> "Made by a newer version of ${AppInfo.NAME}, so it is left as it is. Delete the index to start again."
            !enabled -> if (index.vectors > 0) "Smart search is off. The index is kept (${size ?: "empty"})." else "Turn on Smart search to start."
            !ready -> "Waiting for the model files."
            work.running -> listOfNotNull(counted ?: "Getting ready", SmartNotices.timeLeft(p)).joinToString(". ")
            work.waiting && onlyWhileCharging -> listOfNotNull("Waits for the charger. Turn off Only while charging to start now", counted).joinToString(". ")
            work.waiting -> listOfNotNull("Waits until the battery is not low", counted).joinToString(". ")
            paused && !p.complete -> "Paused" + (counted?.let { ". $it" } ?: "")
            p.total == 0 -> "No photos to index yet."
            p.complete -> "Up to date: ${SizeFormat.count(p.total, locale)} photos and videos" + (size?.let { ", $it" } ?: "")
            else -> counted ?: "Not started"
        }
    }

    /** A spoken progress line that changes only every 10 percent, so TalkBack is not flooded. */
    fun spokenProgress(p: SmartProgress): String = "Indexed ${(p.fraction * 10).toInt() * 10} percent"
}
