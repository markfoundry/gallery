package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Every word of the Cloud library screen (design 1 A) and of the tile labels TalkBack reads. Pure, so the wording is tested: it makes promises
 * about what is loaded, what is sent and what is on this phone. A refused bucket is said in the v1 words ([BackupMessages.cloud]); counts are
 * written with the locale's grouping and sizes in decimal units ([SizeFormat]), as the rest of the app does. No file name, folder or object id is
 * ever put into a sentence here: the screens ask for names only where the user asks (Info).
 */
object CloudLibraryText {
    const val TITLE = "Cloud library"

    /** The row on the Back up page, under the bucket's Destination (shown only with the bucket's key on this phone). */
    const val BACKUP_PAGE_ROW = "See what is in your cloud and put photos back on this phone"
    const val SELECT = "Select"
    const val SELECT_HINT = "Tap items to select them"

    const val CHIP_ALL = "All"
    const val CHIP_NOT_ON_PHONE = "Not on this phone"
    const val CHIP_VIDEOS = "Videos"
    const val CHIP_NOT_RESTORED = "Not restored"
    const val CHIP_HIDDEN = "Hidden from Photos"
    // "the Photos tab": the tab, whatever the app is called.
    const val SHOW_IN_PHOTOS = "Show in the Photos tab"

    const val CHECKING_NEW = "Checking for new items"

    /** The list is shown and the bucket's own files are being compared with it (sealed-bucket/spec/LIBRARY_CHECK.md): more items may still be added. */
    const val CHECKING_LIBRARY = "Checking your library"

    /** The comparison could not be finished (the network, mobile data): the list may lack items, and is never called complete. */
    const val COULD_NOT_CHECK = "Could not check everything in your cloud. Some items may be missing here; they are not gone."

    /** Items the bucket holds that no part of its list names: shown from their own records, and written into the list by the next backup. */
    fun repairing(count: Int, locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.items(count, locale)} ${if (count == 1) "is" else "are"} shown here, and the next backup adds ${if (count == 1) "it" else "them"} to the list."

    /** Items the bucket holds that could not be shown in this visit (their details could not be read, or there are more than one visit reads). */
    fun notShown(count: Int, locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.count(count, locale)} ${if (count == 1) "item in your cloud is" else "items in your cloud are"} not shown here yet. " +
            "${if (count == 1) "It is" else "They are"} not gone."

    /** The same, when another visit would read the same ones again (more than one look keeps, or no room to keep what was read): the backup's own check adds them. */
    fun notShownForNow(count: Int, locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.count(count, locale)} ${if (count == 1) "item in your cloud is" else "items in your cloud are"} not shown here yet. " +
            "${if (count == 1) "It is" else "They are"} not gone, and the next backups add ${if (count == 1) "it" else "them"}."

    /** The first read, with no saved list to show: the bar under it says how far it is. */
    const val WORKING_TITLE = "Loading your cloud photos"
    const val USE_MOBILE_DATA = "Use mobile data this time"
    const val OPEN_BACKUP = "Open Back up"
    const val TRY_AGAIN = "Try again"
    const val SHOW_ALL = "Show all"
    const val CANCEL = "Cancel"
    const val CANCEL_SELECT = "Stop selecting"
    const val ACTION_RESTORE = "Restore"
    const val ACTION_INFO = "Info"

    const val CLEAR_SAVED = "Clear saved copies"
    const val CLEAR_TITLE = "Clear the saved copies?"
    const val CLEAR_BODY = "The saved copies on this phone are removed: the list, the thumbnails and the copies of the photos and videos you opened. They are read again from the cloud the next time. Nothing in the cloud and no photo on this phone is changed."
    const val CLEAR_CONFIRM = "Clear"
    const val CLEAR_SAVED_WHILE_RESTORE = "Off while there is a restore: it reads the saved list. On its card, stop the restore if it is going, then clear it."

    /**
     * Why "Clear saved copies" is off now, or null when it is on: a restore that is on its card reads the saved list (a run, and the Continue or
     * Try again that goes on with it), and the list it reads must not go from under it.
     */
    fun clearSavedOff(status: RestoreStatus): String? = if (status == RestoreStatus.IDLE) null else CLEAR_SAVED_WHILE_RESTORE

    /** No item could be shown and the bucket is not known to be empty (items not shown, a comparison that did not finish, a part of the list unread): the reason is the body. */
    const val NOT_READ_TITLE = "No items to show yet"

    const val EMPTY_TITLE = "Nothing in the cloud yet"
    const val EMPTY_BODY = "Photos show here after a backup."

    const val OFFLINE_TITLE = "You are offline"
    const val OFFLINE_NO_LIST = "Connect to the internet to see what is in the cloud."

    const val METERED_TITLE = "On mobile data"
    const val FILTER_EMPTY_TITLE = "Nothing here"
    const val FILTER_EMPTY_BODY = "No item in the list matches this choice."
    const val PHONE_NOT_KNOWN_TITLE = "Not checked yet"
    const val PHONE_NOT_KNOWN_BODY = "Which items are on this phone is not known yet."

    const val KEY_OBJECT_MISSING = "A key file is missing in your cloud. The next backup writes it again."

    /** The estimate of the first read when the engine has none: the list is a few megabytes for a library of thousands. */
    private const val LIST_ESTIMATE_UNKNOWN = "The list is some megabytes"
    private const val THUMB_ESTIMATE = "pictures about 30 KB each"

    /** The sentences under the title "On mobile data" (a page with no list to show). */
    fun meteredBody(estimateBytes: Long, locale: Locale = Locale.getDefault()): String {
        val list = if (estimateBytes > 0) "The list is about ${SizeFormat.bytes(estimateBytes, locale)}" else LIST_ESTIMATE_UNKNOWN
        return "Nothing is loaded until you say so. $list, $THUMB_ESTIMATE."
    }

    /** The state line over a saved list. */
    fun metered(estimateBytes: Long, locale: Locale = Locale.getDefault()): String = "$METERED_TITLE. ${meteredBody(estimateBytes, locale)}"

    /**
     * The one line over the tiles while offline (docs/CLOUD_BACKUP.md 13.9): what is saved on this phone opens (the list, the thumbnails and the copies
     * of what was opened); a tile not saved is the calm "not saved" one, so nothing more is said per tile.
     */
    fun offline(savedAtMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "Offline: showing what is saved on this phone" + savedOn(savedAtMs, zone, locale)

    /** "Connections to <host> are off": [host] is the bucket's endpoint when the shell knows it; without it the words say "this bucket". */
    fun connectionsOffTitle(host: String?): String = "Connections to ${host?.takeIf { it.isNotBlank() } ?: "this cloud"} are off"

    const val CONNECTIONS_OFF_BODY = "Turn them on in Back up."

    fun connectionsOff(host: String?): String = "${connectionsOffTitle(host)}. $CONNECTIONS_OFF_BODY"

    /** The v1 title and body for a bucket that cannot be used (a different backup, a newer format, the key, the endpoint, the clock, no such bucket, no connection). */
    fun refusedTitle(why: CloudWhy): String = say(why).title

    fun refusedBody(why: CloudWhy): String = say(why).body

    private fun say(why: CloudWhy) = BackupMessages.cloud(why, BackupResult(BackupEnd.Complete, 0, 0, 0, 0, 0))

    /** The refused bucket with a saved list under it (it could not be reached): one banner line, the v1 title. */
    fun refusedBanner(why: CloudWhy, savedAtMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        refusedTitle(why) + ". Showing what is saved on this phone" + savedOn(savedAtMs, zone, locale)

    /** The end of a banner over what is saved: when the list was saved, when that is known. */
    private fun savedOn(savedAtMs: Long, zone: ZoneId, locale: Locale): String =
        if (savedAtMs > 0) " (as of ${dateTime(savedAtMs, zone, locale)})." else "."

    /** The check of the bucket could not be made, and the saved list is shown. */
    fun notFresh(savedAtMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        if (savedAtMs <= 0) "Could not check the cloud for new items. Showing the list saved on this phone." else "Could not check the cloud for new items. Showing the list saved on this phone on ${dateTime(savedAtMs, zone, locale)}."

    /** Part of the list cannot be read: said only while a file may be missing with it. How many parts is not said (it tells the user nothing). */
    const val INCOMPLETE_LIST = "Part of the list cannot be read. Files it named may be missing here; they are not necessarily gone."

    /** Deletions in the list that could not be read: they delete nothing, so what they named may be shown again (sealed-bucket/spec/CLOUD_DELETE.md 13.1). */
    fun damagedDeletes(count: Int, locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.count(count, locale)} ${if (count == 1) "deletion" else "deletions"} in the list could not be read, so some items deleted from the cloud may still show here."

    fun lost(count: Int, locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.count(count, locale)} ${if (count == 1) "item is" else "items are"} missing in the cloud. ${if (count == 1) "It is" else "They are"} marked and cannot be restored."

    fun partialAndLost(lostCount: Int, locale: Locale = Locale.getDefault()): String =
        "$INCOMPLETE_LIST Also, ${lost(lostCount, locale).replaceFirstChar { it.lowercase() }}"

    /** The state line of a whole list: "18,204 items in your cloud, 96.1 GB". */
    fun inCloud(entryCount: Int, entryBytes: Long, locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.items(entryCount, locale)} in your cloud, ${SizeFormat.bytes(entryBytes, locale)}"

    /** The state line while the list is not known to hold everything (the cloud is still being compared, or could not be): no total is claimed. */
    fun soFar(entryCount: Int, entryBytes: Long, locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.items(entryCount, locale)} so far, ${SizeFormat.bytes(entryBytes, locale)}"

    /** The state line while the cloud's own files are compared with the list: what is being done, and what is there so far. */
    fun checkingSoFar(entryCount: Int, entryBytes: Long, locale: Locale = Locale.getDefault()): String =
        "$CHECKING_LIBRARY. ${soFar(entryCount, entryBytes, locale)}."

    /** The bottom bar's button: "Restore 12 (340 MB)". */
    fun restoreButton(count: Int, bytes: Long, locale: Locale = Locale.getDefault()): String =
        if (count <= 0) "Restore" else "Restore ${SizeFormat.count(count, locale)} (${SizeFormat.bytes(bytes, locale)})"

    /** What TalkBack says for a tile: no file name, as the Vault's tiles; the date, then what the tile's marks say. */
    fun tileLabel(
        isVideo: Boolean,
        takenMs: Long,
        onPhone: Boolean,
        isPrivate: Boolean,
        lost: Boolean,
        olderCount: Int,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String = buildString {
        append(if (isVideo) "Video" else "Photo")
        if (takenMs > 0) append(", ").append(date(takenMs, zone, locale))
        if (lost) append(", missing in the cloud")
        if (isPrivate) append(", in a private folder")
        if (onPhone) append(", on this phone")
        if (olderCount > 0) append(", ").append(olderCount).append(if (olderCount == 1) " older copy" else " older copies")
    }

    fun date(ms: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofPattern("d MMMM yyyy", locale).format(Instant.ofEpochMilli(ms).atZone(zone))

    fun dateTime(ms: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofPattern("d MMM, HH:mm", locale).format(Instant.ofEpochMilli(ms).atZone(zone))
}
