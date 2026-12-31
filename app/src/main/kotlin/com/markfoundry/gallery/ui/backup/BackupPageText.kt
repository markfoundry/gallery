package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.backup.BackupWorkState
import com.markfoundry.gallery.domain.BackupText
import com.markfoundry.gallery.domain.CleanupFormat
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.gallery.perf.ScanCondition
import com.markfoundry.gallery.perf.ScanStatusText
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.domain.BackupArrangement
import java.util.Locale

/** Whether the chosen destination can be written to right now. */
enum class DestState { NONE, CHECKING, CONNECTED, NOT_CONNECTED, NO_ACCESS }

/** The words of the Backup page. Pure, so the wording is tested. */
object BackupPageText {
    /** The page's name, as the Settings row and the Utilities card say it. */
    const val TITLE = "Backup"

    /** The row that opens the long explanations, and the title of its sheet. */
    const val HOW_TITLE = "How backup works"
    const val HOW_SUMMARY = "When it runs, what leaves this phone, and what never does"

    const val CHOOSE_TITLE = "Choose where backups go"
    const val CHOOSE_LINE = "A drive, a folder, or cloud storage of your own. A backup never deletes anything from this phone."

    /** Said in full in the sheet, for someone who has not chosen yet. */
    const val CHOOSE_HOW = "Pick a USB drive, memory card or a folder. ${AppInfo.NAME} copies each new photo and video there once, reads every copy back to check it, " +
        "and the backup never deletes anything from this phone. Or back up to cloud storage of your own: everything is encrypted on this phone first."

    const val BACK_UP_NOW = "Back up now"
    const val TRY_NOW = "Try now"
    const val STOP = "Stop"

    /** A backup folder that is on the phone's own storage: said under the destination, where it is chosen. */
    const val ON_THIS_PHONE = "This folder is on the phone itself. A copy here does not protect photos if the phone is lost."

    const val STOP_USING_DRIVE = "Stop using this drive"
    const val STOP_USING_DRIVE_LINE = "Files already copied stay where they are."
    const val STOP_USING_CONFIRM = "Stop using"

    /**
     * The sheet's sections above its last one (what leaves this phone, which the page words itself): a heading and a paragraph each. The long
     * sentences the rows no longer carry are here, whole. [makerSteps]: a phone maker's own steps ([KeepGoing.makerSteps]), or null.
     */
    fun how(chosen: Boolean, isCloud: Boolean, autoOn: Boolean, mobileOn: Boolean, mobileAllowed: Boolean, mobileLimitBytes: Long, makerSteps: String?, locale: Locale = Locale.getDefault()): List<Pair<String, String>> = buildList {
        if (!chosen) add("Where backups go" to CHOOSE_HOW)
        if (isCloud) {
            add(WHEN_GROUP to CloudText.autoSummary(autoOn) + "\n" + MobileText.chargingSummary(mobileOn))
            add(MOBILE_GROUP to MobileText.summary(autoOn, mobileAllowed, mobileLimitBytes, locale))
            if (makerSteps != null) add(KeepGoing.TITLE to makerSteps)
            add(CloudText.FORGET_TITLE to CloudText.FORGET_SUMMARY)
        }
    }

    const val WHEN_GROUP = "When it runs"
    const val MOBILE_GROUP = "Mobile data"
    const val FOLDERS_GROUP = "Folders"
    const val CLOUD_GROUP = "Your cloud"
    const val DRIVE_GROUP = "Your drive"
    const val MORE_GROUP = "More"
    const val LEAVES_GROUP = "What leaves this phone"

    /** The switch that starts a backup when the app opens: it needs a drive to start one for, so it waits for one. */
    const val AUTO_TITLE = "Back up when the drive is there"
    private const val AUTO_HELP = "Starts a backup of new photos when you open the app."
    private const val AUTO_NEEDS_DRIVE = "Choose a folder or drive first."

    private const val AUTO_ON_NO_DRIVE = "On, and it starts with the next drive you choose. Tap to turn it off."

    /**
     * While a restore from the bucket runs (queued or going) a backup cannot: the two never run together, and a backup started then would find the
     * restore holding the flag and do nothing. "Back up now" is off with these words on the page, and says them when it is tapped elsewhere.
     */
    const val RESTORING = "Restoring from the cloud. Back up when it ends."

    fun restoring(state: RestoreState): Boolean = state.status == RestoreStatus.GOING

    /** The main "Back up now": a destination that can be written to, nothing the Vault holds back, and no restore going. */
    fun backUpNowEnabled(connected: Boolean, heldByVault: Boolean, restoring: Boolean): Boolean = connected && !heldByVault && !restoring

    /** The switch is on a drive's say, but a user can always turn it off: "Stop using" keeps the choice for the next drive. */
    fun autoEnabled(hasDrive: Boolean, on: Boolean): Boolean = hasDrive || on

    fun autoSummary(hasDrive: Boolean, on: Boolean = false): String = when {
        hasDrive -> AUTO_HELP
        on -> AUTO_ON_NO_DRIVE
        else -> AUTO_NEEDS_DRIVE
    }

    /** A row of the folders sheet as a screen reader says it: the name and the count with its unit ("Camera, 10 items"). */
    fun folderSpoken(name: String, count: Int, locale: Locale = Locale.getDefault()): String = "$name, ${CleanupFormat.count(count, "item", "items", locale)}"

    /** "Camera", "Camera and Screenshots", "Camera and 2 more": the Camera folder first, the rest A to Z. */
    fun folders(names: List<String>): String {
        val ordered = names.distinct().sortedWith(compareBy({ it != CAMERA }, { it.lowercase(Locale.ROOT) }))
        return when (ordered.size) {
            0 -> "No folders chosen"
            1 -> ordered[0]
            2 -> "${ordered[0]} and ${ordered[1]}"
            else -> "${ordered[0]} and ${ordered.size - 1} more"
        }
    }

    fun destination(state: DestState, freeBytes: Long?, locale: Locale = Locale.getDefault()): String = when (state) {
        DestState.NONE -> ""
        DestState.CHECKING -> "Checking"
        DestState.CONNECTED -> if (freeBytes != null) "Connected, ${SizeFormat.bytes(freeBytes, locale)} free" else "Connected"
        DestState.NOT_CONNECTED -> "Not connected. Plug it in to back up."
        DestState.NO_ACCESS -> "${AppInfo.NAME} can no longer write here. Choose it again."
    }

    /** What a cloud run that is queued (not running) waits for: Wi-Fi (any network the phone counts as unmetered, as the sheet says), and the charger when that is asked. */
    fun cloudQueued(chargingOnly: Boolean): String = if (chargingOnly) "Waiting for Wi-Fi and the charger" else "Waiting for Wi-Fi"

    /**
     * What a cloud run waits for after it could not reach the bucket: its own short delay, then the same network and charger it always needs.
     * Null once [retryAtMs] has come (the retry only waits for those now: [cloudQueued]) or when no retry waits ([retryAtMs] is 0).
     */
    fun cloudRetry(retryAtMs: Long, nowMs: Long): String? {
        if (retryAtMs <= nowMs) return null
        val minutes = ((retryAtMs - nowMs + 59_999) / 60_000).coerceAtLeast(1)
        return "Could not reach the cloud. Trying again in about " + if (minutes == 1L) "a minute." else "$minutes minutes."
    }

    /**
     * How long until [cloudRetry] says something else (the next minute count, or nothing once [retryAtMs] has come), or null when it will not change
     * ([retryAtMs] is 0 or has come). The line is drawn from the clock: this is when it must be drawn again.
     */
    fun cloudRetryRedrawMs(retryAtMs: Long, nowMs: Long): Long? {
        val left = retryAtMs - nowMs
        if (retryAtMs <= 0 || left <= 0) return null
        return (left - 1) % 60_000 + 1
    }

    /**
     * What queued work says when it waits for a **time** of its own that is not the bucket's retry (a slice the system ended, a pause for heat or memory, a back-off):
     * not "waiting for the network and the charger", which would be false while it waits out a delay. Null once [startsAtMs] has come or when no time waits ([startsAtMs] is 0).
     */
    fun cloudStartsAgain(startsAtMs: Long, nowMs: Long): String? {
        if (startsAtMs <= 0 || startsAtMs <= nowMs) return null
        val minutes = ((startsAtMs - nowMs + 59_999) / 60_000).coerceAtLeast(1)
        return "Starting again in about " + if (minutes == 1L) "a minute." else "$minutes minutes."
    }

    /** The line of a cloud run that is queued: the bucket's retry first, else a time it waits for, else the network and the charger it waits for. */
    fun cloudQueuedLine(retryAtMs: Long, startsAtMs: Long, nowMs: Long, chargingOnly: Boolean): String =
        cloudRetry(retryAtMs, nowMs) ?: cloudStartsAgain(startsAtMs, nowMs) ?: cloudQueued(chargingOnly)

    /** When [cloudQueuedLine] must be drawn again (the soonest change of either time's line), or null when it will not change on its own. */
    fun cloudQueuedRedrawMs(retryAtMs: Long, startsAtMs: Long, nowMs: Long): Long? =
        listOfNotNull(cloudRetryRedrawMs(retryAtMs, nowMs), cloudRetryRedrawMs(startsAtMs, nowMs)).minOrNull()

    /** The line under a cloud destination's name: whether it is allowed to send, and the rules of when it does. */
    fun cloudDestination(hasKey: Boolean, allowed: Boolean, chargingOnly: Boolean): String = when {
        !hasKey -> "The key is missing on this phone. Set it up again."
        !allowed -> "Not allowed. ${AppInfo.NAME} sends nothing until you allow this cloud."
        else -> "Encrypted on this phone, then sent on Wi-Fi" + if (chargingOnly) " while charging" else ""
    }

    /**
     * The scan status line under the progress, with what the user can do about a pause. Heat and low memory pass by themselves
     * ("Paused: phone is warm. It will continue on its own."); battery saver and a low battery do not (the run is tried again
     * after longer and longer waits, up to hours, and only starts once they are gone), so they say what to change. Null: nothing to say.
     */
    fun pausedLine(c: ScanCondition): String? {
        val line = ScanStatusText.line(c) ?: return null
        if (c !is ScanCondition.Paused) return line
        return when (c.reason) {
            Reason.BATTERY_SAVER -> "$line. Turn off battery saver to back up now."
            Reason.LOW_BATTERY -> "$line. Charge the phone to back up now."
            else -> "$line. It will continue on its own."
        }
    }

    /** How far the bar goes: by bytes when they are known (one big video should not read as one file of many), else by files. */
    fun fraction(w: BackupWorkState): Float = when {
        w.bytesTotal > 0 -> (w.bytesDone.toFloat() / w.bytesTotal).coerceIn(0f, 1f)
        w.total > 0 -> (w.done.toFloat() / w.total).coerceIn(0f, 1f)
        else -> 0f
    }

    /**
     * [partial]: Android shows the app only some photos, so "Everything is backed up" would speak for photos it cannot see. [removed]: files
     * left out of [n] because they were deleted from the cloud: they are not backed up, so "everything" is never said with any ([removedLine]
     * says how many).
     */
    fun pending(n: Int, locale: Locale = Locale.getDefault(), partial: Boolean = false, removed: Int = 0): String = when {
        n > 0 -> BackupText.notBackedUp(n, locale)
        partial -> "The ${if (removed > 0) "other " else ""}photos ${AppInfo.NAME} can see are backed up"
        removed > 0 -> "Everything else is backed up"
        else -> BackupText.notBackedUp(n, locale)
    }

    /** The line for the files that are left out because they were deleted from the cloud, or "" when there are none. */
    fun removedLine(removed: Int, locale: Locale = Locale.getDefault()): String = when {
        removed <= 0 -> ""
        removed == 1 -> "1 file was deleted from your cloud and is left out."
        else -> "${BackupText.files(removed, locale)} were deleted from your cloud and are left out."
    }

    const val PARTIAL_ACCESS = "${AppInfo.NAME} can see only some of your photos and videos, so only those are backed up. Allow all of them in the app's settings."
    const val PARTIAL_BUTTON = "App settings"

    /** The line under the count when the destination refused some files for their size ([cloud]: a bucket, not a drive), or "" when none. */
    fun tooBig(n: Int, locale: Locale = Locale.getDefault(), cloud: Boolean = false): String {
        val where = if (cloud) "the cloud" else "this drive"
        return when {
            n <= 0 -> ""
            n == 1 -> "1 file is too big for $where"
            else -> "${SizeFormat.count(n, locale)} files are too big for $where"
        }
    }

    fun layout(a: BackupArrangement): String = "Files go in folders like ${a.example}"

    /** Shown when the Photo locations permission is off: without it Android blanks the place inside every photo it hands over. */
    const val PLACES_HIDDEN = "Without the Photo locations permission, copies do not keep where a photo was taken."

    /** The same for a bucket, where a copy is made once: one made without the place stays without it. */
    const val PLACES_HIDDEN_CLOUD = "$PLACES_HIDDEN Copies made without it have no place, and they are not sent again when you allow it later."
    const val PLACES_BUTTON = "Allow"

    fun placesHidden(cloud: Boolean): String = if (cloud) PLACES_HIDDEN_CLOUD else PLACES_HIDDEN

    private const val CAMERA = "Camera"
}
