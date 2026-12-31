package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.ManageStatus
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.Trash
import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.FreeUpKinds
import com.markfoundry.gallery.freeup.FreeUpLimits
import com.markfoundry.gallery.freeup.FreeUpOptions
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.FreeUpWhy
import com.markfoundry.gallery.freeup.KeptReason
import com.markfoundry.gallery.freeup.MoveEnd
import com.markfoundry.gallery.freeup.MoveResult
import com.markfoundry.gallery.freeup.PutBackResult
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.gallery.perf.ScanCondition
import com.markfoundry.gallery.perf.ScanStatusText
import com.markfoundry.gallery.ui.drives.DriveText
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Every word of the Free up space screens (design 2.3 and 2.4). Pure, so each one is a test. This feature moves the owner's photos to
 * Trash, so the words are plain and calm: they say what will happen, what stays, how to undo it and what "the only copy" means.
 * No jokes, no urgency, nothing about recognising anyone, and the app is named only through [AppInfo.NAME].
 */
object FreeUpText {
    const val TITLE = "Free up space"

    /** The row under the status on the Back up page (a drive destination). */
    const val BACKUP_PAGE_ROW = "Take photos that are backed up off this phone. They go to Trash first."
    const val FREED_TITLE = "Freed up"

    /** What the drive is called when the Back up page has no name for it. */
    private const val DRIVE_FALLBACK = "your backup drive"

    fun drive(name: String): String = name.ifBlank { DRIVE_FALLBACK }

    /** [drive] at the start of a sentence: "Your backup drive", never "your backup drive" with a small first letter. */
    private fun driveFirst(name: String): String = drive(name).replaceFirstChar { it.uppercase() }

    private fun n(count: Int, locale: Locale) = SizeFormat.count(count, locale)

    private fun plural(count: Int, one: String, many: String, locale: Locale) = if (count == 1) one else many.replace("#", n(count, locale))

    fun photosAndVideos(count: Int, locale: Locale = Locale.getDefault()): String = plural(count, "1 photo or video", "# photos and videos", locale)

    fun items(count: Int, locale: Locale = Locale.getDefault()): String = SizeFormat.items(count, locale)

    fun copies(count: Int, locale: Locale = Locale.getDefault()): String = plural(count, "1 copy", "# copies", locale)

    /** "30 days", "year": the age as the choices and the counts say it. */
    fun lastDays(days: Int): String = if (days >= 365) "year" else "$days days"

    // ---- Choose (screen 1) ----

    fun chooseLead(count: Int, drive: String, locale: Locale = Locale.getDefault()): String =
        "${photosAndVideos(count, locale)} to check, backed up on ${drive(drive)}"

    fun explain(drive: String): String =
        "${AppInfo.NAME} reads each copy on ${drive(drive)} and compares it with the photo on this phone. " +
            "Only photos whose copy matches go to Trash. Nothing else changes."

    fun onlyCopy(drive: String): String =
        "Photos stay in Trash for ${Trash.RETENTION_DAYS} days, and you can put them back. " +
            "When Trash is emptied, the copy on ${drive(drive)} is the only copy."

    fun cardNote(drive: String): String = "If ${drive(drive)} is a memory card in this phone, the copy is lost with the phone."

    /** The one line of Choose that is always in view: what can leave, where it goes and for how long. The rest is behind [HOW_IT_WORKS]. */
    const val PROMISE = "Only photos with a matching copy go to Trash, where they stay ${Trash.RETENTION_DAYS} days."

    /** The same for Ready, where the copies are checked already. */
    const val READY_PROMISE = "They go to Trash first, and you can put them back for ${Trash.RETENTION_DAYS} days."

    /** The row that opens the longer words of a step (what a check reads, the only copy, what always stays). */
    const val HOW_IT_WORKS = "How it works"

    /** Under the title while the engine's first answer is read. */
    const val LOADING = "Reading your backup…"

    const val CHECK_NOTE = "Checking moves nothing. It reads every copy in full and can take a while. You can leave this screen: the check goes on."

    const val STAYS_HEADING = "Stays on this phone"
    fun alreadyChecked(count: Int, locale: Locale = Locale.getDefault()): String =
        "${copies(count, locale)} already checked. Checking again uses what you choose here."

    const val CHOICES_HEADING = "What to check"

    fun ageTitle(days: Int): String = "Keep the last ${lastDays(days)}"

    fun ageLabel(days: Int): String = if (days >= 365) "1 year" else "$days days"

    const val KINDS_TITLE = "Photos and videos"

    fun kindsLabel(kinds: FreeUpKinds): String = when (kinds) {
        FreeUpKinds.PHOTOS_AND_VIDEOS -> "Both"
        FreeUpKinds.PHOTOS -> "Photos"
        FreeUpKinds.VIDEOS -> "Videos"
    }

    const val FOLDERS_TITLE = "Folders"

    fun foldersSummary(chosen: Int, all: Int, locale: Locale = Locale.getDefault()): String = when {
        all == 0 -> "No backed-up folders"
        chosen == 0 -> "No folders chosen"
        chosen >= all -> "All ${n(all, locale)} backed-up ${if (all == 1) "folder" else "folders"}"
        else -> "${n(chosen, locale)} of ${n(all, locale)} backed-up folders"
    }

    const val FOLDERS_SHEET_TITLE = "Folders to check"
    const val FOLDERS_SHEET_BODY = "Only photos and videos in the ticked folders are checked. The rest stay on this phone."

    const val KEEP_FAVORITES = "Keep favourites"
    const val KEEP_FAVORITES_BODY = "Favourites stay on this phone. Turn this off to check them too."
    const val KEEP_PRIVATE = "Keep private folders"
    const val KEEP_PRIVATE_BODY = "Photos in private folders stay on this phone. Turn this off to check them too."
    const val ALWAYS_KEPT = "Photos in your own albums, with tags, used as a memory cover or with a date you set always stay on this phone."

    /** One row of "Stays on this phone". Only the reasons that are not zero are shown. */
    fun kept(reason: KeptReason, count: Int, drive: String, ageDays: Int, locale: Locale = Locale.getDefault()): String {
        val c = n(count, locale)
        return when (reason) {
            KeptReason.NOT_CHOSEN -> "$c in folders or kinds you did not choose"
            KeptReason.RECENT -> "$c from the last ${lastDays(ageDays)}"
            KeptReason.CHANGED_TODAY -> "$c changed in the last day"
            KeptReason.NOT_BACKED_UP_AS_NOW -> if (count == 1) "1 not backed up as it is now" else "$c not backed up as they are now"
            KeptReason.CHANGED_SINCE_BACKUP -> if (count == 1) "1 changed since it was backed up" else "$c changed since they were backed up"
            KeptReason.FAVOURITE -> plural(count, "1 favourite", "# favourites", locale)
            KeptReason.PRIVATE_FOLDER -> "$c in private folders"
            KeptReason.ID_DATA -> "$c in your albums, tagged or with a date you set"
            KeptReason.IN_USE -> "$c in use by another change"
            KeptReason.RECOVERY_COPY -> "$c left by an interrupted change. ${if (count == 1) "Look at it" else "Look at them"} first"
            KeptReason.VAULT -> "$c waiting to be added to the Vault"
            KeptReason.SAME_VOLUME -> "$c on the same storage as ${drive(drive)}"
            KeptReason.PARTNER_KEPT -> if (count == 1) "1 kept because the photo it goes with stays" else "$c kept because the photo they go with stays"
            KeptReason.IN_PROGRESS -> "$c already moving, in Trash or freed"
            KeptReason.COPY_JUST_WRITTEN -> "$c backed up too recently to check"
            KeptReason.SHARES_A_COPY ->
                if (count == 1) "1 identical to a photo that has the same copy on ${drive(drive)}. Only one of them is offered"
                else "$c identical to photos that have the same copy on ${drive(drive)}. Only one of each is offered"
        }
    }

    /** Under "Stays on this phone" when some are there because their copy is too new: the rule is a day old and written before the phone last started or the drive was last unplugged. */
    fun recentCopiesHowTo(drive: String): String =
        "To check the ones backed up too recently, restart the phone, or unplug ${drive(drive)} and plug it in again while Free up space is open. A copy must also be a day old."

    fun checkButton(count: Int, locale: Locale = Locale.getDefault()): String = "Check ${copies(count, locale)}"

    // ---- Empty states of Choose ----

    fun nothingBackedUp(drive: String): String = "Nothing is backed up on ${drive(drive)} yet."

    fun nothingMoreToFree(drive: String): String = "Nothing more to free on ${drive(drive)}."

    /** "Everything backed up is from the last 30 days, a favourite, or in your albums." Only the reasons that apply. */
    fun nothingEligible(kept: Map<KeptReason, Int>, ageDays: Int): String {
        val parts = ArrayList<String>()
        if ((kept[KeptReason.RECENT] ?: 0) > 0) parts += "from the last ${lastDays(ageDays)}"
        if ((kept[KeptReason.CHANGED_TODAY] ?: 0) > 0) parts += "changed in the last day"
        if ((kept[KeptReason.FAVOURITE] ?: 0) > 0) parts += "a favourite"
        if ((kept[KeptReason.PRIVATE_FOLDER] ?: 0) > 0) parts += "in a private folder"
        if ((kept[KeptReason.ID_DATA] ?: 0) > 0) parts += "in your albums, tagged or with a date you set"
        if ((kept[KeptReason.NOT_CHOSEN] ?: 0) > 0) parts += "not in what you chose"
        if ((kept[KeptReason.NOT_BACKED_UP_AS_NOW] ?: 0) > 0) parts += "not backed up as it is now"
        if (parts.isEmpty()) return "Nothing backed up can leave this phone right now."
        return "Everything backed up is " + joinOr(parts) + "."
    }

    private fun joinOr(parts: List<String>): String = when (parts.size) {
        1 -> parts[0]
        2 -> "${parts[0]} or ${parts[1]}"
        else -> parts.dropLast(1).joinToString(", ") + ", or " + parts.last()
    }

    const val COULD_NOT_READ = "Could not read the list of backed-up photos. Try again."

    /**
     * Freed up is Free up space's own record, read when the page opens and when the journal's count changes: no button to tap, so the way on
     * is to open it again. Also under a result's ending while the list could not be read: its move-again button looks off, and the way on is
     * the same.
     */
    const val COULD_NOT_READ_LIST = "Could not read the list. Leave this page and open it again."

    /** The list of photos with no match is read once each time its sheet opens: close the sheet and open it again. */
    const val COULD_NOT_READ_SHEET = "Could not read the list. Close this and open it again."

    /** Something the engine threw on while a button was working: said once, the state is read again. */
    const val DID_NOT_WORK = "That did not work. Try again."

    // ---- Why it cannot start (design 2.4) ----

    fun refusal(r: FreeUpRefusal, drive: String): String {
        val d = drive(drive)
        return when (r) {
            FreeUpRefusal.NO_DESTINATION -> "Free up space removes only photos that have a checked copy on a drive or in your cloud."
            FreeUpRefusal.ON_THIS_PHONE -> "${driveFirst(drive)} is on this phone. A copy here does not free space. Back up to a USB drive or a memory card."
            FreeUpRefusal.UNKNOWN_STORAGE -> "${AppInfo.NAME} cannot tell which storage $d is on. Choose a USB drive or a memory card on the Backup page."
            FreeUpRefusal.NO_GRANT -> "${AppInfo.NAME} can no longer open $d. Choose it again on the Backup page."
            FreeUpRefusal.NOT_CONNECTED -> "${driveFirst(drive)} is not connected. Plug it in to check the copies."
            FreeUpRefusal.LOCATION_ACCESS_OFF -> LOCATION_FIRST
            FreeUpRefusal.NO_PHOTO_ACCESS -> "${AppInfo.NAME} cannot read your photos and videos. Allow it to see photos and videos in the phone's settings."
            FreeUpRefusal.VAULT_IMPORT_OPEN -> "Finish adding to the Vault first."
            FreeUpRefusal.BACKUP_RUNNING -> BACKUP_WAIT
            FreeUpRefusal.IN_ANDROID_FOLDER -> "This backup folder is inside Android/ on the drive, which Android empties with the app it belongs to. Choose another folder for the backup."
            FreeUpRefusal.CLOUD_DESTINATION -> BucketText.CANNOT_USE
            FreeUpRefusal.BUCKET_NO_CONSENT, FreeUpRefusal.BUCKET_OFFLINE, FreeUpRefusal.BUCKET_WRONG_KEY, FreeUpRefusal.BUCKET_NEWER_FORMAT,
            FreeUpRefusal.BUCKET_OTHER_BACKUP, FreeUpRefusal.BUCKET_UNREACHABLE, FreeUpRefusal.BUCKET_REPOSITORY_DAMAGED, FreeUpRefusal.BUCKET_LIST_DAMAGED,
            -> BucketText.refusal(r) ?: BucketText.CANNOT_USE
        }
    }

    /** The few words over a refusal's sentence: the state, as a title (never a sentence, never the drive's name). */
    fun refusalTitle(r: FreeUpRefusal?): String = when (r) {
        null -> "Could not read your backup"
        FreeUpRefusal.NO_DESTINATION -> "Back up first"
        FreeUpRefusal.ON_THIS_PHONE -> "Backup is on this phone"
        FreeUpRefusal.UNKNOWN_STORAGE -> "Unknown storage"
        FreeUpRefusal.NO_GRANT -> "Drive access lost"
        FreeUpRefusal.NOT_CONNECTED -> "Drive not connected"
        FreeUpRefusal.LOCATION_ACCESS_OFF -> "Photo locations are off"
        FreeUpRefusal.NO_PHOTO_ACCESS -> "No access to photos"
        FreeUpRefusal.VAULT_IMPORT_OPEN -> "Vault is busy"
        FreeUpRefusal.BACKUP_RUNNING -> "Backup is running"
        FreeUpRefusal.IN_ANDROID_FOLDER -> "Choose another folder"
        FreeUpRefusal.BUCKET_OFFLINE -> "No Wi-Fi"
        FreeUpRefusal.BUCKET_UNREACHABLE -> "Could not reach your cloud"
        FreeUpRefusal.BUCKET_NO_CONSENT -> "Cloud backup is off"
        FreeUpRefusal.BUCKET_LIST_DAMAGED, FreeUpRefusal.BUCKET_REPOSITORY_DAMAGED -> "Free up space is paused"
        FreeUpRefusal.CLOUD_DESTINATION, FreeUpRefusal.BUCKET_WRONG_KEY, FreeUpRefusal.BUCKET_NEWER_FORMAT, FreeUpRefusal.BUCKET_OTHER_BACKUP -> "Cloud backup needs a look"
    }

    const val LOCATION_FIRST = "Allow photo locations first. Without it ${AppInfo.NAME} cannot read the photos exactly as they are."
    /** The page reads again every few seconds while a backup runs ([FreeUpScreen]), so it goes on by itself. */
    const val BACKUP_WAIT = "Waiting for the backup to finish. This page looks again by itself."

    /** The button under a refusal, or null when there is nothing to do but wait. */
    fun refusalAction(r: FreeUpRefusal, locationAsked: Boolean = false): FreeUpAction? = when (r) {
        FreeUpRefusal.NO_DESTINATION, FreeUpRefusal.ON_THIS_PHONE, FreeUpRefusal.UNKNOWN_STORAGE, FreeUpRefusal.NO_GRANT,
        FreeUpRefusal.IN_ANDROID_FOLDER, FreeUpRefusal.CLOUD_DESTINATION,
        FreeUpRefusal.BUCKET_NO_CONSENT, FreeUpRefusal.BUCKET_WRONG_KEY, FreeUpRefusal.BUCKET_NEWER_FORMAT, FreeUpRefusal.BUCKET_OTHER_BACKUP,
        FreeUpRefusal.BUCKET_REPOSITORY_DAMAGED,
        -> FreeUpAction.BACK_UP_PHOTOS
        // The list is read again with the next check: Try again goes back to Choose, and a check that finds it damaged again says so.
        FreeUpRefusal.NOT_CONNECTED, FreeUpRefusal.BUCKET_OFFLINE, FreeUpRefusal.BUCKET_UNREACHABLE, FreeUpRefusal.BUCKET_LIST_DAMAGED -> FreeUpAction.TRY_AGAIN
        // Photo locations are asked for here, once; when Android is not asking any more, the phone's settings page is the way.
        FreeUpRefusal.LOCATION_ACCESS_OFF -> if (locationAsked) FreeUpAction.SETTINGS_PAGE else FreeUpAction.ALLOW_LOCATION
        FreeUpRefusal.NO_PHOTO_ACCESS -> FreeUpAction.SETTINGS_PAGE
        FreeUpRefusal.VAULT_IMPORT_OPEN -> FreeUpAction.OPEN_VAULT
        FreeUpRefusal.BACKUP_RUNNING -> null
    }

    fun actionLabel(a: FreeUpAction, count: Int = 0, locale: Locale = Locale.getDefault()): String = when (a) {
        FreeUpAction.CHECK -> checkButton(count, locale)
        FreeUpAction.STOP_CHECK, FreeUpAction.STOP_MOVE -> "Stop"
        FreeUpAction.GO_ON -> "Continue"
        FreeUpAction.MOVE -> "Move ${items(count, locale)} to Trash"
        FreeUpAction.CONFIRM_MOVE -> "Move to Trash"
        FreeUpAction.CANCEL_MOVE -> "Cancel"
        FreeUpAction.PUT_BACK -> "Put them back"
        FreeUpAction.PUT_BACK_GONE, FreeUpAction.PUT_BACK_UNLOOKED -> if (count == 1) "Put it back" else "Put them back"
        FreeUpAction.LOOK_AGAIN -> "Look again"
        FreeUpAction.OPEN_TRASH -> "Open Trash"
        FreeUpAction.BACK_UP_AGAIN -> "Back up again"
        FreeUpAction.SHOW_THEM -> "Show"
        FreeUpAction.CHOOSE_AGAIN -> "Change choices"
        FreeUpAction.SEE_CHECKED -> "Back to results"
        FreeUpAction.DONE -> "Done"
        FreeUpAction.FREED_UP -> "Show"
        FreeUpAction.BACK_UP_PHOTOS -> "Open Backup"
        FreeUpAction.BACK_UP_NOW -> "Back up now"
        FreeUpAction.OPEN_VAULT -> "Open Vault"
        FreeUpAction.TRY_AGAIN -> "Try again"
        FreeUpAction.SETTINGS_PAGE -> "Open settings"
        FreeUpAction.ALLOW_LOCATION -> "Allow photo locations"
        FreeUpAction.ALLOW_MEDIA_MANAGEMENT -> "Allow media management"
        FreeUpAction.DRIVES -> "Open Drives and folders"
    }

    // ---- Checking (screen 2) ----

    fun checking(done: Int, total: Int, locale: Locale = Locale.getDefault()): String =
        if (total <= 0) "Getting ready" else "Checking ${n(done.coerceIn(0, total), locale)} of ${copies(total, locale)}"

    fun checkBytes(done: Long, total: Long, locale: Locale = Locale.getDefault()): String? =
        if (total <= 0) null else "${SizeFormat.bytes(done.coerceIn(0, total), locale)} of ${SizeFormat.bytes(total, locale)}"

    const val CHECKING_NOTE = "You can leave this screen. The check goes on, and Stop keeps what was checked."
    /** The title of a queued check, and what it waits for under it (a title is a few words, not a sentence). */
    const val CHECK_QUEUED = "Waiting to start"
    const val CHECK_QUEUED_WHY = "If a backup is running, the check starts after it."
    const val CHECK_PAUSED = "Paused. It will go on by itself."

    /** A check Android paused (the time it gives to background work ran out) and will start again: not "if a backup is running". */
    const val CHECK_RESUMING = "Android paused the check. It starts again by itself."

    /** The phone's own reason for a pause ("Paused: phone is warm. It will go on by itself."), or null when nothing is wrong. */
    fun pausedLine(c: ScanCondition): String? {
        val line = ScanStatusText.line(c) ?: return null
        if (c !is ScanCondition.Paused) return line
        return when (c.reason) {
            Reason.BATTERY_SAVER -> "$line. Turn off battery saver to go on now."
            Reason.LOW_BATTERY -> "$line. Charge the phone to go on now."
            else -> "$line. It will go on by itself."
        }
    }

    /** How a check that ended away from a finished result reads on Choose and Ready, or null when there is nothing to say. */
    fun checkEnded(end: CheckEnd?, checked: Int, drive: String, locale: Locale = Locale.getDefault()): String? = when (end) {
        null, CheckEnd.DONE, CheckEnd.STOPPED, CheckEnd.PAUSED, CheckEnd.BACKUP_RUNNING, CheckEnd.REFUSED -> null
        CheckEnd.DESTINATION_GONE ->
            "Stopped: ${drive(drive)} was disconnected. ${copiesWere(checked, locale)} checked. Plug it back in to go on."
        CheckEnd.DESTINATION_CHANGED -> "The backup destination changed. Check again."
        CheckEnd.LOCATION_ACCESS_LOST -> "Photo locations were turned off, so the check stopped. $LOCATION_FIRST"
        CheckEnd.NO_ROOM -> CHECK_NO_ROOM
        CheckEnd.VAULT_IMPORT_OPEN -> "Stopped: finish adding to the Vault first."
    }

    private fun copiesWere(count: Int, locale: Locale): String = if (count == 1) "1 copy was" else "${n(count, locale)} copies were"

    /** Whether [end] leaves a note that the check can go on from ("Go on"). */
    fun checkCanGoOn(end: CheckEnd?): Boolean = end == CheckEnd.DESTINATION_GONE

    /** A check that could not write its list: usually no room, and the words do not say which (an unreadable saved choice ends it the same way). */
    const val CHECK_NO_ROOM = "The check stopped: Free up space could not save its record. If this phone is low on room, free some, then check again."

    /** A move that could not write its record stops before the next batch: what it moved is in Trash, the rest has not been touched. */
    const val MOVE_NO_ROOM = "The move stopped: Free up space could not save its record. The photos not moved stay on this phone. Free some room, then move again."

    // ---- Ready (screen 3) ----

    fun matchHeadline(count: Int, locale: Locale = Locale.getDefault()): String =
        if (count == 1) "1 copy matches." else "${n(count, locale)} copies match."

    fun canLeave(bytes: Long, locale: Locale = Locale.getDefault()): String = "${SizeFormat.bytes(bytes, locale)} can leave this phone."

    fun noMatch(count: Int, locale: Locale = Locale.getDefault()): String =
        if (count == 1) "1 copy does not match. That photo stays on this phone." else "${n(count, locale)} copies do not match. Those photos stay on this phone."

    fun nothingMatched(drive: String): String = "No copy on ${drive(drive)} matched its photo, so nothing can be moved."

    /** What Move does, said with the things it moves named (the photos on this phone, never the copies): where they go, how long, and what then. */
    fun readyOnlyCopy(drive: String, count: Int, locale: Locale = Locale.getDefault()): String {
        val one = count == 1
        // Each one is looked at once more before it goes (changed, in use, copy gone: it stays), so the count is a most.
        val sends = if (one) {
            "Move sends this ${photosAndVideos(1, locale).removePrefix("1 ")} on this phone to Trash, unless something changed since its check. It stays in Trash"
        } else {
            "Move sends up to ${photosAndVideos(count, locale)} on this phone to Trash. They stay there"
        }
        return "$sends ${Trash.RETENTION_DAYS} days and you can put ${if (one) "it" else "them"} back. When Trash is emptied, ${drive(drive)} holds the only copy. Keep it safe."
    }

    /** What the move takes that a person may not expect, from the choices of the check ([checkedWith] null: not known in this process). */
    internal fun includes(checkedWith: FreeUpOptions?): String? = when {
        checkedWith == null -> "Favourites and photos in private folders are moved too if you chose to check them."
        checkedWith.includeFavourites && checkedWith.includePrivate -> "This includes favourites and photos in private folders."
        checkedWith.includeFavourites -> "This includes favourites."
        checkedWith.includePrivate -> "This includes photos in private folders."
        else -> null
    }

    fun checkedUntil(untilMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "Checked until ${day(untilMs / 1000, zone, locale)}, ${time(untilMs, zone, locale)}. After that, check them again before moving."

    fun moveTitle(count: Int, locale: Locale = Locale.getDefault()): String = "Move ${items(count, locale)} to Trash?"

    /**
     * The confirm. [checkedWith] is what the check was started with when this process knows it (null after a restart: the copies were
     * checked for choices this screen no longer has, so it says what they may include instead of guessing).
     */
    fun moveBody(drive: String, checkedWith: FreeUpOptions? = null): String {
        val d = drive(drive)
        val includes = includes(checkedWith)
        // Three short paragraphs: what happens and how to undo it, what it costs, then what was checked.
        return listOf(
            "They go to Trash for ${Trash.RETENTION_DAYS} days. Until Trash is emptied you can put them back.",
            "After that $d holds the only copy. Keep it safe.",
            listOfNotNull("Each one was checked against its copy on $d.", includes).joinToString(" "),
        ).joinToString("\n\n")
    }

    /** What Android will ask, for the Ready screen. Null when it will not ask. */
    fun mediaManagement(status: ManageStatus, count: Int, locale: Locale = Locale.getDefault()): String? {
        val asks = batches(count)
        val ask = if (asks == 1) "Android asks you to allow this once." else "Android asks you to allow this once for every ${FreeUpLimits.BATCH_SIZE} items, about ${n(asks, locale)} times in all."
        return when (status) {
            ManageStatus.ALLOWED -> "Media management is allowed, so Android will not ask each time."
            ManageStatus.NOT_ALLOWED -> "$ask Allow media management to skip that."
            ManageStatus.UNSUPPORTED -> ask
        }
    }

    /** How many requests a move of [count] items is, at the most. */
    fun batches(count: Int): Int = if (count <= 0) 0 else (count + FreeUpLimits.BATCH_SIZE - 1) / FreeUpLimits.BATCH_SIZE

    // ---- Moving (screen 4) ----

    fun moving(moved: Int, total: Int, locale: Locale = Locale.getDefault()): String =
        if (total <= 0) "Moving to Trash" else "Moving ${n(moved, locale)} of ${n(total, locale)} to Trash"

    /**
     * Back, the top bar's arrow, leaving the app, leaving the screen by the tab bar and the screen turning off all stop the move after
     * the batch it is on ([FreeUpScreen]: a move goes on only while a person is here to answer Android's dialogs), so the page says to
     * stay. The screen is kept on while it moves, so only an owner who switches it off stops it.
     */
    const val MOVING_STAY = "Stay on this screen. Leaving it or turning the screen off stops the move."

    /** The longer words of Moving, behind [HOW_IT_WORKS]. */
    const val MOVING_NOTE =
        "Each photo is checked once more before it moves, so the number can drop. Android may ask you to allow it. Leave these photos as they are until this is done."
    const val STOPPING = "Stopping after these photos."

    // ---- Result (screen 5) ----

    fun movedHeadline(moved: Int, locale: Locale = Locale.getDefault()): String = "Moved ${items(moved, locale)} to Trash."

    /**
     * What a move that threw says. No count is worked out from a difference of two reads of the journal (a settle before the move, a
     * late Allow, a Restore or a delete in the Trash screen all change it): it says that the move stopped and where to look. Only
     * while the journal shows photos still waiting for Android NOW is the headline "Waiting for Android"; the headline is read again
     * with each read of the journal.
     */
    const val MOVE_STOPPED = "The move stopped."

    /**
     * The warning under that headline. The move's id is made inside the engine and is not known here, so Put them back cannot be offered
     * for a move that threw, and Trash does not mark which photos Free up space put there: the words say that and where to look, and
     * promise nothing of Restore (it cannot be done for this move's photos alone).
     */
    const val MOVE_STOPPED_NOTE =
        "An error stopped the move. Some photos may be in Trash now, but this page cannot tell which. Open Trash to look."

    /** The headline of a move that got no answer once a read shows that nothing waits any more: the photos may be in Trash, which is all that is known. */
    const val MAY_BE_IN_TRASH = "Some photos may be in Trash now."

    /**
     * Under that headline, and under "Moved N items to Trash." when photos that were waiting for Android have an answer since: what Put
     * them back covers. The engine takes out of Trash only the rows it put there as they were checked ([FreeUpMover.putBack]); a photo of
     * this move that changed is not one of them, and when the move counted [changed] such photos the line says so.
     */
    fun putBackFindsThem(changed: Int = 0): String =
        "Put them back puts back this move's photos that are in Trash as they were moved." + if (changed > 0) " It does not put back the changed ones." else ""

    /** Under "Moved N items to Trash." when photos that were waiting for Android have an answer since: the headline counts only what was seen. */
    fun waitingSettled(changed: Int = 0): String = "The ones that were waiting for Android may be in Trash too. ${putBackFindsThem(changed)}"

    fun moveStoppedHeadline(waitingNow: Boolean): String = if (waitingNow) WAITING_FOR_ANDROID else MOVE_STOPPED

    /** "41.0 GB will be free when Trash is emptied. Android deletes these items by itself from 26 Jan." (the day is the earliest of them, not when all are done). */
    fun willBeFree(bytes: Long, endsSec: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val size = SizeFormat.bytes(bytes, locale)
        return if (endsSec > 0) "$size will be free when Trash is emptied. Android deletes these items by itself from ${day(endsSec, zone, locale)}." else "$size will be free when Trash is emptied."
    }

    /**
     * "40.0 GB is in Trash now. It will be free when Trash is emptied. Android deletes these items by itself from 26 Jan." Under "Moved N items to Trash." when fewer are in
     * Trash than were moved (some were put back, or Trash was emptied of them): the figure under it is what is there now, not the move's.
     */
    fun inTrashNowWillBeFree(bytes: Long, endsSec: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val size = SizeFormat.bytes(bytes, locale)
        return if (endsSec > 0) "$size is in Trash now. It will be free when Trash is emptied. Android deletes these items by itself from ${day(endsSec, zone, locale)}." else "$size is in Trash now. It will be free when Trash is emptied."
    }

    /**
     * The headline after a put back that left some of the move's own items in Trash: what is true now, from the engine's count for this
     * move's items (the note of the put back), not "Moved N" with a note under it. [wereMoved] is the history, under it.
     */
    fun stillInTrashHeadline(count: Int, locale: Locale = Locale.getDefault()): String =
        "${items(count, locale)} ${if (count == 1) "is" else "are"} still in Trash."

    fun wereMoved(moved: Int, locale: Locale = Locale.getDefault()): String = "${n(moved, locale)} were moved to Trash."

    /**
     * How to get the space before Android does: only Free up space's own photos are in this count, so it says Trash can hold more, and
     * that emptying it deletes all of it. The way on is Open Trash; the page has no Empty button.
     */
    fun emptyTrashNow(): String = "To get the space now, delete them in Trash. Emptying Trash also deletes anything else in it."

    /** The whole ending of a move as one line, from what MediaStore held afterwards. */
    fun moveEnded(r: MoveResult, drive: String, untilMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String? {
        val d = drive(drive)
        val until = if (untilMs > 0) ", checked until ${day(untilMs / 1000, zone, locale)}, ${time(untilMs, zone, locale)}" else ""
        val stay = r.notMoved
        return when (r.end) {
            MoveEnd.DONE ->
                if (stay > 0) "${n(r.moved, locale)} moved to Trash. ${items(stay, locale)} ${stays(stay)} on this phone$until, not moved yet." else null
            MoveEnd.DECLINED ->
                if (r.moved == 0) "${items(stay, locale)} ${stays(stay)} on this phone$until." else "The next request was not allowed. ${items(stay, locale)} ${stays(stay)} on this phone$until."
            MoveEnd.STOPPED ->
                "Stopped: ${n(r.moved, locale)} moved to Trash." +
                    if (stay > 0) " ${items(stay, locale)} ${stays(stay)} on this phone$until, not moved yet." else ""
            MoveEnd.COULD_NOT_ASK -> "Android's confirmation could not be shown. Try again."
            MoveEnd.NO_ANSWER -> NO_ANSWER
            MoveEnd.DESTINATION_GONE -> "Plug in $d. Each copy is looked at once more before its photo moves."
            MoveEnd.DESTINATION_CHANGED -> "The backup destination changed. Check again."
            MoveEnd.LOCATION_ACCESS_LOST -> LOCATION_FIRST
            MoveEnd.NO_ROOM -> MOVE_NO_ROOM
            MoveEnd.BUSY -> "Another move or check of Free up space is running, maybe in another window, or the backup or the Vault is busy. Try again in a moment."
            MoveEnd.NOTHING_TO_MOVE -> "Nothing checked is waiting. Check the copies first."
        }
    }

    const val NO_ANSWER = "Android has not answered yet. Open Free up space again in a few minutes."

    // No line here says "N of M": a photo whose Restore was declined after a late Allow is in no count of the result, so a total made
    // of the counts could be one short. Each line says its own count.

    /**
     * The warning for photos that changed after their copy was checked ([MoveResult.changed] counts two kinds the page cannot tell apart):
     * one the last look before the request caught is still on this phone, and one that was moved before its change was seen and that the
     * move's Restore request did not bring back is in Trash with no checked copy. That request fails to bring it back when the dialog was
     * declined, when it could not open, and when nobody answered it in time (the screen went off, or the app was left, during a batch), so
     * the words say "could not be put back", never "declined". Put them back does not cover the second kind (it takes out only what the
     * move left as checked); the shell's start-up step asks to put it back the next time the app opens, which is the next time its
     * activity is created in a process that has not asked yet ([FreeUpTrashText.changedAtStart]: it says why, then Android's own dialog
     * unless media management is allowed, which the owner can decline; a return from Home asks nothing, and a new process asks again),
     * and Restore in Trash does it now (the Trash screen does not mark which photos they are, so the owner looks for them).
     */
    fun changedAfterCheck(count: Int, locale: Locale = Locale.getDefault()): String =
        if (count == 1) {
            "1 photo changed after its copy was checked, so it has no checked copy. It is on this phone, or in Trash if it could not be put back. " +
                "Free up space asks to put it back the next time ${AppInfo.NAME} opens, if it is in Trash. To do it now, Restore it in Trash."
        } else {
            "${n(count, locale)} photos changed after their copies were checked, so they have no checked copy. They are on this phone, or in Trash if they could not be put back. " +
                "Free up space asks to put the ones in Trash back the next time ${AppInfo.NAME} opens. To do it now, Restore them in Trash."
        }

    /** Ready to move only after the confirm came up ([MoveResult.notCounted]): not what it said, so not moved. */
    fun notCounted(count: Int, locale: Locale = Locale.getDefault()): String =
        if (count == 1) {
            "1 more became ready to move while you decided, so it was not moved and stays on this phone. Move to Trash again to move it."
        } else {
            "${n(count, locale)} more became ready to move while you decided, so they were not moved and stay on this phone. Move to Trash again to move them."
        }

    /** The counts of what was left alone, each one only when it is not zero. */
    fun leftLines(r: MoveResult, drive: String, locale: Locale = Locale.getDefault()): List<String> {
        val d = drive(drive)
        return buildList {
            if (r.notOffered > 0) {
                val one = r.notOffered == 1
                add(
                    "${n(r.notOffered, locale)} ${if (one) "is" else "are"} not offered any more, so ${if (one) "it was" else "they were"} not moved: since the check " +
                        "${if (one) "it was" else "they were"} put in an album, tagged, given a date, changed, deleted or put in Trash, or the choices are not the same.",
                )
            }
            if (r.notCounted > 0) add(notCounted(r.notCounted, locale))
            if (r.inUse > 0) add("${n(r.inUse, locale)} ${if (r.inUse == 1) "is" else "are"} in use by another change and ${stays(r.inUse)} on this phone.")
            if (r.copyMissing > 0) add("${n(r.copyMissing, locale)} did not match ${if (r.copyMissing == 1) "its" else "their"} copy on $d at the last look and ${stays(r.copyMissing)} on this phone.")
            if (r.alreadyInTrash > 0) add("Left alone: ${n(r.alreadyInTrash, locale)} ${if (r.alreadyInTrash == 1) "was" else "were"} already in Trash or ${if (r.alreadyInTrash == 1) "is" else "are"} no longer on this phone.")
            if (r.putBack > 0) add("${n(r.putBack, locale)} changed while ${if (r.putBack == 1) "it was" else "they were"} moved and ${if (r.putBack == 1) "was" else "were"} put back.")
            if (r.landedEarlier > 0) add("${n(r.landedEarlier, locale)} more ${if (r.landedEarlier == 1) "is" else "are"} in Trash too, from an earlier request that Android answered late.")
            if (r.expired > 0) {
                val one = r.expired == 1
                add("${n(r.expired, locale)} ${if (one) "was" else "were"} checked more than a day before Android was asked, so ${if (one) "it was" else "they were"} not moved. Check ${if (one) "it" else "them"} again.")
            }
            if (r.waiting > 0) add("${n(r.waiting, locale)} ${if (r.waiting == 1) "is" else "are"} waiting for Android. If its dialog is open, answer it. ${if (r.waiting == 1) "It is" else "They are"} on this phone or in Trash.")
        }
    }

    private fun stays(count: Int): String = if (count == 1) "stays" else "stay"

    fun nothingMoved(): String = "Nothing was moved."

    /** The headline of a result whose move got no answer from Android and has nothing in Trash to show yet. */
    const val WAITING_FOR_ANDROID = "Waiting for Android"

    /** The headline when everything this move did was already done by an earlier request of ours. */
    const val NOTHING_NEW_MOVED = "Nothing new was moved."

    fun backingUpAgain(count: Int, locale: Locale = Locale.getDefault()): String =
        if (count <= 0) "Nothing to back up again." else "Backing up again: ${copies(count, locale)} will be made beside the old ${if (count == 1) "one" else "ones"}."

    /**
     * What "Put them back" did: [PutBackResult.back] of [PutBackResult.total] came out of Trash, [PutBackResult.gone] are no longer in
     * Trash as Free up space left them (deleted, or moved there again: the engine's words, never "gone" alone),
     * [PutBackResult.stillInTrash] are still there (a request was declined, and Android takes 200 at a time). Each is said with its own
     * count, never as "the rest", and only the ones still in Trash get the way to put them back. [unsettled]: the journal still holds
     * photos as MOVING (the engine settles those of this move first, and the journal can hold others': never "of this move"): they are
     * said without a count; what the next tap can do for them is said only when this tap did put some back and was not [stalled]: they
     * are put back once they are in Trash as they were moved, which a tap before that cannot do (one that lands changed is filed as changed
     * and Put them back leaves it, so the words promise only the ones that land as they were moved). A put back with photos being settled always keeps the
     * result, so these words are always on a page that has it. [stalled]: the same answer twice running with no request sent (nothing
     * came back, the same ones are left, or the same rows already out of Trash with the journal unable to say so), so the way to put
     * them back is gone and the words point to Trash instead, and a tap that put nothing back does not say that it did. [waits]: the
     * button is dead until the journal moves, which the words say how to wait for. [drive]: the backup drive's name, for the only copy of
     * a deleted one. [changed]: the result's count of photos that changed after their check, said again when this put back ends the result
     * (the warning under its headline goes with it, and what it says is still true). [bucket]: they were moved against a bucket, so a
     * deleted one's copy is the bucket's, as last verified.
     */
    fun putBackDone(
        r: PutBackResult,
        locale: Locale = Locale.getDefault(),
        unsettled: Boolean = false,
        stalled: Boolean = false,
        waits: Boolean = false,
        drive: String = "",
        changed: Int = 0,
        bucket: Boolean = false,
    ): String {
        if (r.busy) return "Free up space is busy. Try again in a moment."
        val head = when {
            // The rows were already out of Trash and nothing could be written: this tap put nothing back, and says only what is true.
            r.back > 0 && stalled -> "${items(r.back, locale)} ${if (r.back == 1) "is" else "are"} out of Trash."
            r.back > 0 && r.back < r.total -> "Put back ${n(r.back, locale)} of ${items(r.total, locale)}."
            r.back > 0 -> "Put back ${items(r.back, locale)}."
            r.stillInTrash > 0 && stalled -> "Nothing was put back."
            r.stillInTrash > 0 -> "Nothing was put back yet."
            else -> "Nothing was put back."
        }
        // Not "gone" (an item can be in Trash still, changed, or put there again with a new date): what is true, and what deleting means. The
        // copy is a past check, never "is there now" (the drive is not looked at here).
        val gone = if (r.gone > 0) {
            val one = r.gone == 1
            "${n(r.gone, locale)} could not be put back: ${if (one) "it was" else "they were"} deleted from Trash, or put there again later. " +
                "${if (one) "If it was deleted, its only copy is" else "A deleted one has its only copy"} ${if (bucket) "in your bucket, as last verified" else "on ${drive(drive)}, as last checked"}."
        } else {
            ""
        }
        val still = when {
            r.stillInTrash <= 0 -> ""
            stalled -> " ${items(r.stillInTrash, locale)} ${if (r.stillInTrash == 1) "is" else "are"} still in Trash. Restore in Trash puts ${if (r.stillInTrash == 1) "it" else "them"} back."
            r.back > 0 -> " ${n(r.stillInTrash, locale)} ${if (r.stillInTrash == 1) "is" else "are"} still in Trash. Tap Put them back again for ${if (r.stillInTrash == 1) "it" else "them"}."
            else -> " ${items(r.stillInTrash, locale)} ${if (r.stillInTrash == 1) "is" else "are"} still in Trash. Tap Put them back to try again."
        }
        val settling = when {
            !unsettled -> ""
            r.back > 0 && r.stillInTrash <= 0 && !stalled -> " Some photos are still being settled. Put them back again once they are in Trash as they were moved."
            waits -> " Some photos are still being settled. Open Free up space again in a few minutes."
            else -> " Some photos are still being settled."
        }
        // The three counts (put back, could not be put back, still in Trash) are a line each; what is being settled goes after the last.
        // The result is let go with a put back that leaves nothing, and its warning for photos that changed goes with it: it is said here.
        val changedLine = if (changed > 0) changedAfterCheck(changed, locale) else ""
        return listOf(head, gone, still.trim()).filter { it.isNotEmpty() }.joinToString("\n") + settling + if (changedLine.isEmpty()) "" else "\n$changedLine"
    }

    // ---- What is in Trash, what was freed (Choose, card, Freed up) ----

    /**
     * The standing note. [howToDelete] false right after a put back, whose own note says "Restore in Trash puts them back": the two
     * would give opposite advice for the same photos.
     */
    fun inTrash(bytes: Long, endsSec: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault(), howToDelete: Boolean = true): String {
        // The earliest date of the photos Free up space put there: the first of them, not all.
        val by = if (endsSec > 0) " Android deletes those photos by itself from ${day(endsSec, zone, locale)}." else ""
        val how = if (howToDelete) " To get that space now, delete those photos in Trash. Emptying Trash also deletes anything else in it." else ""
        return "${SizeFormat.bytes(bytes, locale)} of photos in Trash.$how$by"
    }

    fun freedLine(count: Int, bytes: Long, locale: Locale = Locale.getDefault()): String =
        "${items(count, locale)} freed, ${SizeFormat.bytes(bytes, locale)}. See what left this phone."

    /**
     * Photos whose Trash request Android has not answered (a move that was left, or one whose dialog is still up): how many, where they may
     * be, and what to do. The page reads again by itself only for a few minutes ([FreeUpController.followMoving]), so what is said to do
     * is the one thing that stays true: open the screen again later.
     */
    fun stillMoving(count: Int, locale: Locale = Locale.getDefault()): String {
        val one = count == 1
        return "${n(count, locale)} ${if (one) "photo is" else "photos are"} waiting for Android's answer. If its dialog is open, answer it. " +
            "${if (one) "It is" else "They are"} on this phone or in Trash. Open Free up space again in a few minutes."
    }

    // ---- The Cleanup card ----

    fun cardStatus(
        checking: Pair<Int, Int>?,
        checkedBytes: Long,
        inTrashBytes: Long,
        offerBytes: Long,
        locale: Locale = Locale.getDefault(),
    ): String? = when {
        checking != null -> "Checking copies: ${n(checking.first, locale)} of ${n(checking.second, locale)}"
        checkedBytes > 0 -> "${SizeFormat.bytes(checkedBytes, locale)} checked. Open to finish"
        inTrashBytes > 0 -> "${SizeFormat.bytes(inTrashBytes, locale)} in Trash. Open to free it"
        offerBytes > 0 -> "About ${SizeFormat.bytes(offerBytes, locale)} can be checked and freed"
        else -> null
    }

    // ---- "Show them" ----

    const val NO_MATCH_TITLE = "Copies that do not match"
    const val NO_MATCH_BODY = "These photos stay on this phone. Back up again makes a new copy beside the old one."

    fun why(w: FreeUpWhy, drive: String): String = when (w) {
        FreeUpWhy.NOT_BACKED_UP_AS_NOW -> "Changed since it was backed up"
        FreeUpWhy.COPY_MISSING -> "Not found on ${drive(drive)}"
        FreeUpWhy.COPY_DIFFERENT -> "The copy is different"
        FreeUpWhy.COPY_NOT_CHECKED -> "The copy could not be read"
        FreeUpWhy.PHOTO_CHANGED -> "Changed while it was checked"
        FreeUpWhy.PHOTO_NOT_READ -> "Could not be read on this phone"
        FreeUpWhy.SAME_VOLUME -> "On the same storage as ${drive(drive)}"
        FreeUpWhy.ALREADY_IN_TRASH -> "Already in Trash"
        FreeUpWhy.GONE -> "No longer on this phone"
        FreeUpWhy.CHANGED_WHILE_MOVED -> "Changed while it was moved"
        FreeUpWhy.TAKEN_BACK -> "Put back"
        FreeUpWhy.NO_CHECKSUM -> BucketText.NO_CHECKSUM
        FreeUpWhy.CHANGED_THEN_TRASHED -> CHANGED_THEN_TRASHED
    }

    /** The label of [FreeUpWhy.CHANGED_THEN_TRASHED], a drive's and a bucket's. */
    const val CHANGED_THEN_TRASHED = "Changed, then moved to Trash"

    // ---- Freed up (screen 6) ----

    fun freedHeadline(count: Int, bytes: Long, locale: Locale = Locale.getDefault()): String =
        "${items(count, locale)}, ${SizeFormat.bytes(bytes, locale)}, left this phone."

    /** What a section of Freed up calls a drive that is not the backup drive now: the record has no name for it. */
    const val OTHER_DRIVE = "the drive they were backed up to"

    /** The drive as Freed up says it: its name when it is the current backup drive ([drive] given), else [OTHER_DRIVE]. */
    private fun driveOr(drive: String?): String = if (drive == null) OTHER_DRIVE else drive(drive)

    /** The heading of one drive's part of Freed up. */
    fun freedSectionTitle(drive: String?): String = "On ${driveOr(drive)}"

    /**
     * The only copy, as it was last seen: a past check (never "is there now": nobody has looked since). [checked] is the first and the
     * last day their copies were checked, in epoch milliseconds; null when no record says. [drive] is null for photos freed against a
     * drive that is not the backup drive now: its name is not known, so it is not guessed.
     */
    fun freedOnlyCopy(drive: String?, checked: LongRange? = null, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val first = checked?.let { dayYear(it.first / 1000, zone, locale) }
        val last = checked?.let { dayYear(it.last / 1000, zone, locale) }
        val on = when {
            first == null -> ""
            first == last -> ", checked on $first"
            else -> ", checked between $first and $last"
        }
        return "Their only copy is the one on ${driveOr(drive)}$on. Keep it safe."
    }

    fun phoneFree(bytes: Long, locale: Locale = Locale.getDefault()): String = "This phone now has ${SizeFormat.bytes(bytes, locale)} free."

    /** How a photo comes back, for the drive's section: still in Trash, or already emptied. */
    fun freedHowToGetBack(drive: String?): String =
        "A photo still in Trash comes back with Restore in Trash. " +
            "A photo already emptied from Trash can be copied back from ${driveOr(drive)}: open it from its row, pick it and use ${DriveText.COPY}."

    /** What a copy from the drive is not (design 2.5's put-back is not built): said as it is, never as "the photo is back". */
    const val FREED_WHAT_IS_LOST =
        "A copy comes back as a new item in Pictures, in a folder named after the folder it was copied from. " +
            "The picture, and the date and place saved inside the file, are the same. It is not in its old folder or albums, has no tags " +
            "and is not a favourite, and a date you set in ${AppInfo.NAME} is not restored."

    /** The copy's place on the drive: folder and name, for the row of a freed photo. */
    fun freedCopyAt(destPath: String): String = "Copy: $destPath"

    /** The row's way to the drive: its name when it is the backup drive now. */
    fun openDrive(drive: String?): String = if (drive == null) "Open the drive" else "Open ${drive(drive)}"

    const val FREED_EMPTY = "Nothing freed yet"
    const val FREED_EMPTY_BODY = "Photos that Free up space takes off this phone are listed here once they leave Trash."

    /** The row of Freed up that opens how a photo comes back and what a copy is not. */
    const val FREED_HOW_TITLE = "How to get a photo back"

    /** While Freed up reads its record. */
    const val FREED_LOADING = "Reading what was freed…"

    /** A sheet's list with nothing in it (what it listed was put right since it opened). */
    const val SHEET_EMPTY = "Nothing here now."

    fun freedInTrash(count: Int, locale: Locale = Locale.getDefault()): String =
        if (count == 1) "1 item is in Trash. It is listed here once Trash is emptied." else "${n(count, locale)} items are in Trash. They are listed here once Trash is emptied."

    fun month(freedAtMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofPattern("LLLL yyyy", locale).format(Instant.ofEpochMilli(freedAtMs).atZone(zone))

    fun monthLine(count: Int, bytes: Long, locale: Locale = Locale.getDefault()): String = "${items(count, locale)}, ${SizeFormat.bytes(bytes, locale)}"

    fun freedRow(sizeBytes: Long, freedAtMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.bytes(sizeBytes, locale)}, left Trash by ${day(freedAtMs / 1000, zone, locale)}"

    // ---- Dates ----

    /** "26 Jan". */
    fun day(epochSec: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofPattern("d MMM", locale).format(Instant.ofEpochSecond(epochSec).atZone(zone))

    /** "3 Jan 2027": a past check says its year, so a stretch over New Year reads right. */
    fun dayYear(epochSec: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofPattern("d MMM yyyy", locale).format(Instant.ofEpochSecond(epochSec).atZone(zone))

    /** "9:58 PM": the thin no-break space some Java versions put before AM or PM is an ordinary space here, so the words read and compare the same everywhere. */
    private fun time(epochMs: Long, zone: ZoneId, locale: Locale): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(Instant.ofEpochMilli(epochMs).atZone(zone)).replace('\u202f', ' ')
}
