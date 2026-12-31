package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkSourceException
import com.markfoundry.sealedbucket.backup.cloud.library.CloudLibrary
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.ObjectsCheck
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.PhonePlace
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The one button a viewer notice offers. */
enum class NoticeAction(val label: String) {
    OPEN_ON_MOBILE_DATA("Open on mobile data"),
    TRY_AGAIN("Try again"),
    OPEN_BACKUP("Open Back up"),
}

/** Words over a page of the viewer, and what its button does. [error]: the page could not be opened (the notice is drawn as a problem). */
data class ViewerNotice(val text: String, val action: NoticeAction? = null, val error: Boolean = true)

/** What a photo page is doing: opening (with its progress), asking for mobile data, shown, or failed. */
sealed interface PhotoPage {
    data class Opening(val done: Long, val total: Long) : PhotoPage {
        /** 0 to 100, or -1 while the size is not known. */
        val percent: Int get() = if (total <= 0) -1 else ((done.coerceIn(0, total) * 100) / total).toInt()
    }

    data object Shown : PhotoPage

    data class Notice(val notice: ViewerNotice) : PhotoPage
}

/** A page whose item no list names: see [CloudViewerModel.unlisted]. */
enum class Unlisted { LOADING, UNCHECKED, REFUSED, GONE }

/** What the viewer knows of an item before it opens: from the list's rows, so no name or folder is needed. */
data class ViewerFacts(
    val isVideo: Boolean,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val takenMs: Long,
    val isPrivate: Boolean,
    val hasThumb: Boolean,
    val lost: Boolean,
    /** The list says the file is on this phone, or does not know yet (null): the poster is asked of the phone first ([CloudThumbs.answer]). */
    val onPhone: Boolean? = false,
    /** Not known to be gone: the bucket's list could not be read now, and the list saved on this phone does not name the item. */
    val unchecked: Boolean = false,
    /** With [unchecked]: the bucket cannot be read on this phone at all (the key, the consent), so Wi-Fi does not help. */
    val refused: Boolean = false,
) {
    /** These facts, and lost when the opener knows the copy is gone ([lost]) though the list does not say so. */
    fun lostIf(lost: Boolean): ViewerFacts = if (lost && !this.lost) copy(lost = true) else this

    companion object {
        /** An item neither the list nor the entries name: shown as missing, and nothing is asked of the bucket for it. */
        val GONE = ViewerFacts(isVideo = false, sizeBytes = 0, width = 0, height = 0, takenMs = 0, isPrivate = false, hasThumb = false, lost = true)

        /** An item the opener knows to be in the bucket, which could not be looked up now: nothing is opened, and it is not called missing. */
        val UNCHECKED = GONE.copy(unchecked = true)

        /** As [UNCHECKED], when the bucket refuses this phone. */
        val REFUSED = UNCHECKED.copy(refused = true)

        /**
         * From the entry itself, when the list does not name the item (a viewer that came back after the process ended, before any list was read):
         * the last check's verdict is not known, so it is not called lost, nor whether it is on this phone. Private as the list's rows are: the backup's own flag, or its folder is
         * marked private on this phone now ([folders]).
         */
        fun of(e: CloudEntry?, folders: PrivateFolders): ViewerFacts? = e?.let {
            ViewerFacts(it.mime.startsWith("video/"), it.size, it.width, it.height, it.takenMs, it.privateFolder || folders.isMarked(it.folder), it.thumbnail, lost = false, onPhone = null)
        }

        fun of(rows: LibraryRows?, id: String): ViewerFacts? {
            val i = rows?.indexOf(id) ?: return null
            if (i < 0) return null
            return ViewerFacts(rows.isVideo(i), rows.sizeBytes(i), rows.width(i), rows.height(i), rows.takenMs(i), rows.isPrivate(i), rows.hasThumb(i), rows.lost(i), CloudThumbs.phoneOf(rows, i))
        }
    }
}

object CloudViewerModel {
    /** The list the viewer reads its facts from: whatever list the library has now (saved, partial or complete; the package's [LibraryState.rows]). */
    fun rowsOf(state: LibraryState): LibraryRows? = state.rows

    /**
     * The notice for a failure to open (a photo, or a video that stopped), or null when nothing is to be said ([OpenWhy.CLOSED]: the viewer was left).
     * [sizeBytes] is the file's size, for the mobile data question; [needBytes] how much more room it needs. [part]: a video that played and stopped
     * at a part not saved on this phone (what is saved plays with no request; the rest needs the network). [phoneCopy]: the file is on this phone but its
     * copy there could not be shown, so offline is not "not saved on this phone".
     */
    fun noticeFor(
        why: OpenWhy,
        refused: CloudWhy?,
        needBytes: Long,
        isVideo: Boolean,
        sizeBytes: Long,
        locale: Locale = Locale.getDefault(),
        part: Boolean = false,
        phoneCopy: Boolean = false,
    ): ViewerNotice? = when (why) {
        OpenWhy.CLOSED -> null
        OpenWhy.DAMAGED -> ViewerNotice(CloudViewerText.DAMAGED)
        OpenWhy.MISSING -> ViewerNotice(CloudViewerText.MISSING)
        OpenWhy.NO_ROOM -> ViewerNotice(CloudViewerText.noRoom(isVideo, needBytes, locale))
        OpenWhy.OFFLINE -> ViewerNotice(
            when {
                isVideo && part -> CloudViewerText.PART_OFFLINE
                phoneCopy && isVideo -> CloudViewerText.PHONE_VIDEO_OFFLINE
                phoneCopy -> CloudViewerText.PHONE_PHOTO_OFFLINE
                isVideo -> CloudViewerText.VIDEO_OFFLINE
                else -> CloudViewerText.PHOTO_OFFLINE
            },
            NoticeAction.TRY_AGAIN,
            error = false,
        )
        OpenWhy.NEEDS_METERED -> ViewerNotice(
            if (isVideo && part) CloudViewerText.PART_METERED else CloudViewerText.metered(isVideo, sizeBytes, locale),
            NoticeAction.OPEN_ON_MOBILE_DATA,
            error = false,
        )
        OpenWhy.UNREACHABLE -> ViewerNotice(CloudViewerText.UNREACHABLE, NoticeAction.TRY_AGAIN)
        OpenWhy.BAD_ANSWERS -> ViewerNotice(CloudViewerText.BAD_ANSWERS)
        OpenWhy.REFUSED -> ViewerNotice(
            // The two a file of the bucket can now say by itself have words of their own here: neither is damage.
            when (refused) {
                null -> CloudViewerText.REFUSED
                CloudWhy.WRONG_CODE -> CloudViewerText.WRONG_CODE
                CloudWhy.NEWER_FORMAT -> CloudViewerText.NEWER_FORMAT
                else -> CloudLibraryText.refusedTitle(refused)
            },
            // Back up cannot help with "Update the app", and the app has no update path of its own: nothing is offered.
            when (refused) {
                CloudWhy.NO_CONNECTION -> NoticeAction.TRY_AGAIN
                CloudWhy.NEWER_FORMAT -> null
                else -> NoticeAction.OPEN_BACKUP
            },
        )
    }

    /**
     * The bucket's list is asked for, for a viewer opened from Photos: at each start of the viewer and at "Try again", never on mobile data
     * without the user's word (the read's own rule). **Whatever the state says**: a state is no proof that a read is running (one the
     * screen's stop ended leaves "reading" behind; an offline answer stays until asked again), and the read itself skips a list checked
     * against the bucket in the last minute and takes the place of one still running.
     */
    fun readList(library: CloudLibrary, scope: kotlinx.coroutines.CoroutineScope) {
        library.read(scope, false)
    }

    /**
     * The notice over a page whose item is not shown: the last backup check found it missing (nothing is asked of the bucket, nothing to
     * try); or, [unchecked], the bucket could not be asked now: "Try again" reads the list again, and when the bucket [refused] this
     * phone (the key, the consent, another backup) the way on is the Back up page, not Wi-Fi.
     */
    fun lostNotice(unchecked: Boolean = false, refused: Boolean = false): ViewerNotice = when {
        !unchecked -> ViewerNotice(CloudViewerText.MISSING)
        refused -> ViewerNotice(CloudViewerText.UNCHECKED_REFUSED, NoticeAction.OPEN_BACKUP)
        else -> ViewerNotice(CloudViewerText.UNCHECKED, NoticeAction.TRY_AGAIN, error = false)
    }

    /** The notice over a page whose item is not shown, from its facts as they are now. */
    fun lostNotice(facts: ViewerFacts): ViewerNotice = lostNotice(facts.unchecked, facts.refused)

    /**
     * The notice a page draws: for an item that is not shown, what its facts say **now** (could not be checked, refused, gone), not what
     * they said when the page last ran its open; else the notice the page [shown] last.
     */
    fun pageNotice(facts: ViewerFacts, shown: ViewerNotice): ViewerNotice = if (facts.lost) lostNotice(facts) else shown

    /**
     * The picture under the ring of a page that is still loading: the item's kept preview, **blurred** (whether the item is private is
     * not known before its facts are), never asked for over mobile data.
     */
    fun loadingPoster(id: String, sizePx: Int, paper: Int, ink: Int, returns: Int): CloudThumb =
        CloudThumb(id, sizePx, isPrivate = true, video = false, hasThumb = true, paper = paper, ink = ink, meteredOk = false, wake = returns, phone = false)

    /** Whether [action] on the notice of a page with these [facts] is the opener's recheck: "Try again" for an item that could not be checked. */
    fun rechecks(action: NoticeAction, facts: ViewerFacts): Boolean = action == NoticeAction.TRY_AGAIN && facts.unchecked

    /** "Try again" on a page: for an item that could not be checked, the list is read again ([recheck]); else the page's own [retry]. */
    fun tryAgain(unchecked: Boolean, recheck: () -> Unit, retry: () -> Unit) {
        if (unchecked) recheck() else retry()
    }

    /** The facts of a page from what the saved list's entry gave ([fromEntry], null: it does not name the item) and [unlisted]; null: still loading. */
    fun factsOf(fromEntry: ViewerFacts?, state: LibraryState, expected: Boolean, sinceMs: Long = 0): ViewerFacts? = fromEntry ?: when (unlisted(state, expected, sinceMs)) {
        Unlisted.LOADING -> null
        Unlisted.UNCHECKED -> ViewerFacts.UNCHECKED
        Unlisted.REFUSED -> ViewerFacts.REFUSED
        Unlisted.GONE -> ViewerFacts.GONE
    }

    /**
     * The facts of a page from what the lists gave ([saved]: null while they are read, [ViewerFacts.GONE] when neither the list shown nor
     * the list saved on this phone names the item): "named by no list" is a verdict for an item the opener knows only by [unlisted].
     */
    fun listed(saved: ViewerFacts?, state: LibraryState, expected: Boolean, sinceMs: Long = 0): ViewerFacts? =
        if (saved === ViewerFacts.GONE) factsOf(null, state, expected, sinceMs) else saved

    /**
     * What a page is when neither the list shown nor the list saved on this phone names its item. [expected]: the opener knows the item is in
     * the bucket (Photos: this phone moved it there and its copy was checked). The saved list is only as new as the last visit of the Cloud
     * library, so for such an item "not named" is no verdict until the bucket was asked in this visit: [Unlisted.LOADING] while its list is
     * being read **and while its objects are still compared with the list** (a file of a backup cut short is named by its own record only
     * then); [Unlisted.UNCHECKED] when that could not be done or finished (offline, mobile data not allowed, a look cut short, files left
     * out); [Unlisted.REFUSED] when the bucket cannot be read on this phone at all; and [Unlisted.GONE] **only when a list read now, with
     * every object compared, does not name it**. Without [expected] it is gone, as ever.
     *
     * [sinceMs]: when the opener's knowledge dates from (Photos: when the photo was moved off the phone). A list read **before** that says
     * nothing of the item, however complete: a photo backed up and freed since the last read is not gone, it could not be checked yet
     * (the read skips a list checked in the last minute, so asking again at once would not help).
     */
    fun unlisted(state: LibraryState, expected: Boolean, sinceMs: Long = 0): Unlisted = when {
        !expected -> Unlisted.GONE
        state is LibraryState.Idle || state is LibraryState.Reading -> Unlisted.LOADING
        state is LibraryState.Ready -> when {
            !state.fresh -> Unlisted.UNCHECKED
            state.health.complete -> if (sinceMs > 0 && sinceMs >= state.savedAtMs) Unlisted.UNCHECKED else Unlisted.GONE
            state.health.objects == ObjectsCheck.CHECKING -> Unlisted.LOADING
            else -> Unlisted.UNCHECKED
        }
        state is LibraryState.Refused && state.why != CloudWhy.NO_CONNECTION -> Unlisted.REFUSED
        else -> Unlisted.UNCHECKED
    }

    /**
     * The key the settled page's video is bound under: it changes when the facts of a page the opener vouches for ([expected]) become
     * [known], so a video whose facts came with the bucket's list is bound then and not only after a swipe away and back. Always true
     * for a page nobody vouches for: nothing is bound again for it.
     */
    fun bindKey(expected: Boolean, known: Boolean): Boolean = !expected || known

    /**
     * The notice of a video that stopped: [unplayable] (the player cannot decode it) has its own words and nothing to try; else the source's reason
     * ([failure]), said for the [part] that stopped and for a [phoneCopy] that could not be played. The bucket's source gives a reason for every
     * failure of its own, damage included, so none is a failure inside the player (a decoder or audio track the phone could not give it now): it
     * may play when prepared again, and is never said to be damage.
     */
    fun videoNotice(failure: ChunkSourceException?, unplayable: Boolean, phoneCopy: Boolean, sizeBytes: Long, part: Boolean): ViewerNotice? {
        if (unplayable) return ViewerNotice(CloudViewerText.CANNOT_PLAY)
        if (failure == null) return ViewerNotice(CloudViewerText.NOT_PLAYED_NOW, NoticeAction.TRY_AGAIN)
        return noticeFor(failure.why, failure.refused, failure.needBytes, true, sizeBytes, part = part, phoneCopy = phoneCopy)
    }

    /** The failure a player's error carries: a [ChunkSourceException] anywhere in its causes, or null. */
    fun chunkFailure(error: Throwable?): ChunkSourceException? {
        var e = error
        var guard = 0
        while (e != null && guard++ < MAX_CAUSES) {
            if (e is ChunkSourceException) return e
            e = e.cause
        }
        return null
    }

    private const val MAX_CAUSES = 12
}

object CloudViewerText {
    const val DAMAGED = "This copy does not pass its check. It may be damaged, or not from this backup. Nothing was shown."
    const val MISSING = "This file is not in the bucket any more."
    const val UNCHECKED = "Your bucket could not be checked for this file now. Try again on Wi-Fi."
    const val UNCHECKED_REFUSED = "Your bucket cannot be read on this phone now. Open Back up to see why."
    // Saved copies (docs/CLOUD_BACKUP.md 13.9): what was opened opens again offline; these are for what is not saved on this phone.
    const val PHOTO_OFFLINE = "This photo is not saved on this phone, and the phone is offline. Connect to the internet to open it."
    const val VIDEO_OFFLINE = "This video is not saved on this phone, and the phone is offline. Connect to the internet to play it."
    const val PART_OFFLINE = "Needs a connection to play this part."
    // The file is on this phone, but its copy there could not be shown, and the bucket's cannot be read now: it is not "not saved".
    const val PHONE_PHOTO_OFFLINE = "The copy of this photo on this phone cannot be shown, and the phone is offline. Connect to the internet to open the backup's copy."
    const val PHONE_VIDEO_OFFLINE = "The copy of this video on this phone cannot be played, and the phone is offline. Connect to the internet to play the backup's copy."
    /** A video whose bytes came in whole (from the phone or checked from the bucket) that this phone's player cannot decode: not damage. */
    const val CANNOT_PLAY = "This phone cannot play this video's format."
    /** A video that stopped inside the player with no reason from its source and not for its format: Try again prepares it again. */
    const val NOT_PLAYED_NOW = "This video could not be played just now."
    const val PART_METERED = "Needs your OK for mobile data to play this part."
    const val UNREACHABLE = "Could not reach the bucket."
    const val BAD_ANSWERS = "This bucket's answers cannot be used to open files."
    const val REFUSED = "The bucket cannot be used now."
    const val WRONG_CODE = "This file does not open with the recovery code on this phone: the bucket holds another backup. Nothing was shown."
    const val NEWER_FORMAT = "This backup was made by a newer version of ${AppInfo.NAME}. Update the app to open it. Nothing was shown."
    const val LOADING_PART = "Loading this part"
    const val RESTORE = "Restore"
    const val INFO = "Info"
    const val DETAILS = "Details"
    const val PLAY = "Play"
    const val PAUSE = "Pause"
    const val SEEK = "Seek"

    fun noRoom(isVideo: Boolean, needBytes: Long, locale: Locale = Locale.getDefault()): String =
        "Not enough free space to ${if (isVideo) "play" else "open"} this here" + if (needBytes > 0) " (needs about ${SizeFormat.bytes(needBytes, locale)})." else "."

    fun metered(isVideo: Boolean, sizeBytes: Long, locale: Locale = Locale.getDefault()): String =
        if (isVideo) {
            "This video is ${SizeFormat.bytes(sizeBytes, locale)}; only the parts you watch, and a few seconds ahead, are loaded."
        } else {
            "This photo is ${SizeFormat.bytes(sizeBytes, locale)}."
        }

    /** The pill over the thumbnail while a photo opens: "Opening 4.2 MB, 40%". */
    fun opening(totalBytes: Long, percent: Int, locale: Locale = Locale.getDefault()): String = when {
        totalBytes > 0 && percent >= 0 -> "Opening ${SizeFormat.bytes(totalBytes, locale)}, $percent%"
        totalBytes > 0 -> "Opening ${SizeFormat.bytes(totalBytes, locale)}"
        else -> "Opening"
    }

    /** What TalkBack says for the pill. */
    fun openingSpoken(percent: Int): String = if (percent >= 0) "Opening, $percent percent" else "Opening"

    /** The viewer's title: the day and the time. */
    fun title(takenMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        if (takenMs <= 0) "" else DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", locale).format(Instant.ofEpochMilli(takenMs).atZone(zone))

    /** What TalkBack says for a page. */
    fun pageLabel(isVideo: Boolean, takenMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        (if (isVideo) "Video" else "Photo") + if (takenMs > 0) ", ${CloudLibraryText.date(takenMs, zone, locale)}" else ""
}

/** The rows of Info (design 1 B): name, the folder it came from, date taken, size, pixels, when it was backed up, and whether it is on this phone. */
object CloudInfo {
    data class Row(val label: String, val value: String)

    fun rows(entry: CloudEntry, place: PhonePlace, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): List<Row> = buildList {
        add(Row("Name", entry.name))
        if (entry.folder.isNotBlank()) add(Row("Came from", entry.folder))
        if (entry.takenMs > 0) add(Row("Taken", CloudViewerText.title(entry.takenMs, zone, locale)))
        val size = SizeFormat.bytes(entry.size, locale)
        add(Row("Size", if (entry.width > 0 && entry.height > 0) "$size, ${entry.width} x ${entry.height}" else size))
        if (entry.atMs > 0) add(Row("Backed up", CloudLibraryText.date(entry.atMs, zone, locale)))
        add(Row("On this phone", onPhone(place)))
    }

    fun onPhone(place: PhonePlace): String = when (place) {
        is PhonePlace.Here -> "Yes, in ${place.folder.trimEnd('/')}"
        PhonePlace.InTrash -> "Only in Trash on this phone"
        PhonePlace.NotFound -> "Not found"
        PhonePlace.NotChecked -> "Not checked"
    }

    fun olderTitle(count: Int): String = "Older copies in the bucket ($count)"

    /** One older copy: "26 Dec 2026, 3.1 MB". */
    fun olderRow(entry: CloudEntry, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "${CloudLibraryText.date(entry.atMs.takeIf { it > 0 } ?: entry.modifiedMs, zone, locale)}, ${SizeFormat.bytes(entry.size, locale)}"
}
