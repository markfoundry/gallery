package com.markfoundry.gallery.ui.cloudgrid

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Share
import androidx.compose.ui.graphics.vector.ImageVector
import com.markfoundry.gallery.cloudgrid.GridFilter
import com.markfoundry.gallery.cloudgrid.MovedTiles
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.components.ToolbarAction
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The words of the moved photos in Photos (docs/CLOUD_GRID.md, "Words for owner sign-off"). UK spelling. */
object CloudGridText {
    const val CHIP_ALL = "All"
    const val CHIP_ON_PHONE = "On this phone"
    const val CHIP_CLOUD_ONLY = "Cloud only"
    // What the filter holds, not what the bucket holds: the bucket may have photos this phone did not move, or that were removed from Photos.
    const val EMPTY_CLOUD = "No photo you moved to your bucket is shown here."
    const val EMPTY_PHONE = "No photo here is on this phone."
    const val REMOVE = "Remove from Photos"
    const val UNDO = "Undo"
    const val REMOVE_MIXED = "Choose only photos that are in your bucket to remove them from Photos."
    const val RESTORE_FIRST = "Restore these to the phone first."
    const val RESTORE_SOME_FIRST = "Some of these are only in your bucket. Restore them to the phone first."
    const val PUT_BACK = "Put back on this phone"

    /** The grid's line when the bucket cannot be read on this phone now: the photos are not gone, and Back up says what is wrong. */
    fun unshown(count: Int): String =
        if (count == 1) "1 photo in your bucket cannot be shown now. Tap to open Back up." else "${n(count)} photos in your bucket cannot be shown now. Tap to open Back up."

    private fun n(count: Int): String = java.text.NumberFormat.getIntegerInstance(Locale.getDefault()).format(count)
    const val INFO_CLOUD = "The original is in your cloud backup, not on this phone."
    const val INFO_IN_TRASH = "The original is in your cloud backup. This phone still has it in Trash."
    const val INFO_LOST = "The original is no longer in your cloud backup."
    const val REMOVE_TITLE = "Remove from Photos?"
    const val REMOVE_BODY = "It stays in your bucket and in the Cloud library, where you can show it in the Photos tab again. No file is deleted."
    const val REMOVE_BODY_LOST = "Its copy is no longer in your bucket. This only takes it out of the Photos tab."
    const val CANCEL = "Cancel"

    /** What the Remove question says: a photo whose copy the bucket [lost] is not said to stay there. */
    fun removeBody(lost: Boolean): String = if (lost) REMOVE_BODY_LOST else REMOVE_BODY
    const val REMOVE_CONFIRM = "Remove"
    const val ONLY_IN_BUCKET = "only in your bucket"
    const val NOT_IN_BUCKET = "no longer in your bucket"

    fun label(filter: GridFilter, notBackedUp: Int = 0): String = when (filter) {
        GridFilter.ALL -> CHIP_ALL
        GridFilter.ON_PHONE -> CHIP_ON_PHONE
        GridFilter.CLOUD_ONLY -> CHIP_CLOUD_ONLY
        GridFilter.NOT_BACKED_UP -> "$CHIP_NOT_BACKED_UP (${n(notBackedUp)})"
    }

    const val CHIP_NOT_BACKED_UP = "Not backed up"
    const val EMPTY_NOT_BACKED_UP = "Everything here is backed up."

    /** What a filter that shows nothing says under its chips. */
    fun empty(filter: GridFilter): String = when (filter) {
        GridFilter.CLOUD_ONLY -> EMPTY_CLOUD
        GridFilter.NOT_BACKED_UP -> EMPTY_NOT_BACKED_UP
        else -> EMPTY_PHONE
    }

    /** After a tile's usual words, for TalkBack. */
    const val SPOKEN_BACKED_UP = "backed up"
    const val INFO_NOT_BACKED_UP = "Not backed up yet"

    /**
     * The line in the viewer's Info for a file of this phone: when it was backed up as it is now, or that it is not yet. Null when the
     * question has no answer: no cloud destination, a file in Trash, a file a backup never takes.
     */
    fun backupInfo(marks: com.markfoundry.gallery.cloudgrid.BackupMarks, item: MediaItem, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String? {
        if (!marks.applies(item)) return null
        val at = marks.at(item.id) ?: return INFO_NOT_BACKED_UP
        val day = Instant.ofEpochMilli(at).atZone(zone).format(DateTimeFormatter.ofPattern("d MMMM yyyy", locale))
        return "Backed up to your cloud on $day"
    }

    /**
     * "3 removed from Photos. They stay in your bucket." With one among them whose copy was found missing ([anyLost]) it says only what was
     * done: that one is not in the bucket to stay.
     */
    fun removed(count: Int, anyLost: Boolean = false): String = when {
        anyLost -> "$count removed from Photos."
        count == 1 -> "1 removed from Photos. It stays in your bucket."
        else -> "$count removed from Photos. They stay in your bucket."
    }

    /** The sentence for an action that needs the file on the phone: [allCloud] when every chosen item is a moved photo. */
    fun restoreFirst(allCloud: Boolean): String = if (allCloud) RESTORE_FIRST else RESTORE_SOME_FIRST

    /**
     * What TalkBack adds for a cloud tile: "only in your bucket" ("no longer in your bucket" when its copy was found missing: [lost]), and
     * while this phone still has it in Trash, until when, the month in the device's language.
     */
    fun spoken(inTrashUntilSec: Long, lost: Boolean = false, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val where = if (lost) NOT_IN_BUCKET else ONLY_IN_BUCKET
        if (inTrashUntilSec <= 0) return where
        val day = Instant.ofEpochSecond(inTrashUntilSec).atZone(zone).format(DateTimeFormatter.ofPattern("d MMMM", locale))
        return "$where, in Trash on this phone until $day"
    }
}

/** What a tap on a tile of the Photos grid opens. */
sealed interface GridOpen {
    /** The main viewer, over the phone's files of the list only (it cannot show a photo that is not on the phone). */
    data class Phone(val items: List<MediaItem>, val index: Int) : GridOpen

    /** The Cloud viewer, over the moved photos of the list only, by their object ids. */
    data class Cloud(val ids: List<String>, val index: Int) : GridOpen
}

object CloudGridRules {
    /**
     * What opens for the item at [index] of [list] (the viewer's order): a phone file opens the main viewer among the phone files, a moved photo
     * the Cloud viewer among the moved ones. Two viewers, each paging over its own kind. Null when the tile is a moved photo these [tiles] do not
     * know (the list is a moment older than they are): nothing opens.
     */
    fun open(list: List<MediaItem>, index: Int, tiles: MovedTiles): GridOpen? {
        val item = list.getOrNull(index) ?: return null
        if (!item.isCloudOnly) {
            if (list.none { it.isCloudOnly }) return GridOpen.Phone(list, index)
            val phone = list.filter { !it.isCloudOnly }
            return GridOpen.Phone(phone, phone.indexOfFirst { it.id == item.id })
        }
        val id = tiles.objectOf(item.id) ?: return null
        val ids = tiles.idsIn(list)
        return GridOpen.Cloud(ids, ids.indexOf(id))
    }

    /**
     * What the Cloud viewer shows first for a moved photo: "Put back on this phone" while this phone has it in Trash ([inTrash]), also for
     * one the bucket lost; then "Remove from Photos", which hides the tile and deletes nothing. The viewer's own Restore, Info, Share link
     * and Send follow. There is no Edit, Rotate, Delete or Move to Vault: the original is not on this phone.
     */
    fun first(inTrash: MediaItem?, onPutBack: (MediaItem) -> Unit, onRemove: () -> Unit): List<ToolbarAction> = listOfNotNull(
        inTrash?.let { ToolbarAction(CloudGridText.PUT_BACK, Icons.Outlined.RestoreFromTrash, { onPutBack(it) }) },
        ToolbarAction(CloudGridText.REMOVE, Icons.Outlined.VisibilityOff, onRemove),
    )

    /**
     * The chips above the grid: the cloud filters only while a moved photo is in the grid ([hasTiles]), "Not backed up" only while a
     * cloud destination is set up ([marksActive]); a filter that is on keeps its chip so it can be taken off. Empty: no chips.
     */
    fun chips(hasTiles: Boolean, marksActive: Boolean, filter: GridFilter): List<GridFilter> {
        val out = ArrayList<GridFilter>(4)
        if (hasTiles || filter == GridFilter.ON_PHONE || filter == GridFilter.CLOUD_ONLY) out += listOf(GridFilter.ON_PHONE, GridFilter.CLOUD_ONLY)
        if (marksActive || filter == GridFilter.NOT_BACKED_UP) out += GridFilter.NOT_BACKED_UP
        return if (out.isEmpty()) out else listOf(GridFilter.ALL) + out
    }

    /** The chip's tag for tests, as the neighbours name theirs. */
    fun chipTag(chip: GridFilter): String = when (chip) {
        GridFilter.ALL -> "photos-filter-all-chip"
        GridFilter.ON_PHONE -> "photos-filter-on-phone-chip"
        GridFilter.CLOUD_ONLY -> "photos-filter-cloud-only-chip"
        GridFilter.NOT_BACKED_UP -> "photos-filter-not-backed-up-chip"
    }

    /**
     * Whether a tile shows the backup mark: the grid shows marks at all ([marks] is null with the switch off, and in every grid but
     * Photos) and they have its file. A photo that is only in the cloud (a negative id) has its own badge, never this one.
     */
    fun marked(marks: com.markfoundry.gallery.cloudgrid.BackupMarks?, id: Long): Boolean = marks != null && id >= 0 && marks.has(id)

    /** The marks a grid is given: none with the switch "Show backup marks" off. */
    fun <T> marksFor(show: Boolean, marks: T): T? = marks.takeIf { show }

    /**
     * The ids the Cloud viewer is told this phone vouches for: a photo that is a tile now and whose copy is not known to be [lost].
     * For these the viewer never says "not in the bucket" from the list saved on this phone alone.
     */
    fun expected(isTile: Boolean, lost: Boolean): Boolean = isTile && !lost

    /**
     * The viewer closes after Put back or Remove once the photo asked for is no tile any more, and only on a list whose records were
     * [read]: a read that failed (or has not happened yet) shows no tile at all, which says nothing about this photo.
     */
    fun closes(read: Boolean, stillATile: Boolean): Boolean = read && !stillATile

    /**
     * The phone's own file a moved photo's tile is drawn from: while the file is still in this phone's Trash, its own thumbnail (by the
     * library id it had), as the Trash screen draws it, with no request and no kept preview. Null for a photo that is gone from the phone,
     * and once that thumbnail [failed] to load (Trash was emptied before the record heard of it): then the kept preview is the tile.
     * **Only while that id is still this photo**: the tile's key is that id and Trash has a file under it with the record's size and
     * date (`CloudPart.ownFile`). An id the system gave to another file since draws the kept preview, never that other file.
     */
    fun ownThumb(item: MediaItem, failed: Boolean): MediaItem? {
        val cloud = item.cloud ?: return null
        if (failed || cloud.inTrashUntilSec <= 0 || cloud.formerMediaId <= 0) return null
        if (!cloud.ownFile || cloud.gridKey != cloud.formerMediaId) return null
        return item.copy(id = cloud.formerMediaId, cloud = null)
    }

    /**
     * The chosen items when a moved photo is among them, else null. **The one gate between a cloud tile and the usual selection bar**
     * (Share, Trash, Vault, Edit need the file on the phone): with this not null, Photos draws the cloud bar instead. A cloud tile's id
     * is negative, so [chosen] is looked up only when one is among [ids], not at every tick of a drag.
     */
    fun cloudSelection(active: Boolean, ids: Collection<Long>, chosen: () -> List<MediaItem>): List<MediaItem>? =
        if (active && ids.any { it < 0 }) chosen().takeIf(::anyCloud) else null

    /** Info's first line for a moved photo: where the original is. */
    fun infoNote(lost: Boolean, inTrash: Boolean): String = when {
        lost -> CloudGridText.INFO_LOST
        inTrash -> CloudGridText.INFO_IN_TRASH
        else -> CloudGridText.INFO_CLOUD
    }

    /**
     * The usual actions the cloud selection bar still shows, each answering with one sentence: Share and Add to album always, "Move to Trash"
     * only when a phone file is among the chosen ([allCloud] false).
     */
    fun offActions(allCloud: Boolean): List<Pair<String, ImageVector>> = listOfNotNull(
        "Share" to Icons.Outlined.Share,
        "Add to album" to Icons.Outlined.LibraryAdd,
        if (allCloud) null else "Move to Trash" to Icons.Outlined.DeleteOutline,
    )

    /** Whether a selection holds a moved photo: the usual actions need the file on the phone, so the bar changes. */
    fun anyCloud(selected: List<MediaItem>): Boolean = selected.any { it.isCloudOnly }

    /** "Remove from Photos" is for moved photos only: on when every chosen item is one. */
    fun canRemove(selected: List<MediaItem>): Boolean = selected.isNotEmpty() && selected.all { it.isCloudOnly }
}
