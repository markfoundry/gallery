package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.backup.cloud.removal.CloudDeleteRules
import com.markfoundry.gallery.backup.cloud.removal.HeldItem
import com.markfoundry.gallery.backup.cloud.removal.HeldKind
import com.markfoundry.gallery.data.MediaItem

/** The rules of the "Deleted from cloud" grid, by tile id: what is chosen, what each action takes, and what a tile may draw. */
internal object DeletedGrid {
    fun tile(item: HeldItem): MediaItem = CloudTiles.coverItem(item.id, item.isVideo == true)

    private fun tileId(item: HeldItem) = CloudTiles.tileId(item.id)

    /** The items of the selection as the list shows them now; handed to an action once, at its tap. */
    fun chosen(items: List<HeldItem>, selected: Set<Long>): List<HeldItem> = items.filter { tileId(it) in selected }

    fun toPutBack(chosen: List<HeldItem>): List<HeldItem> = chosen.filter { it.canPutBack }

    fun toErase(chosen: List<HeldItem>): List<HeldItem> = chosen.filter { it.canEraseNow }

    /** The selection without what left the list. */
    fun kept(selected: Set<Long>, items: List<HeldItem>): Set<Long> = selected.intersect(items.mapTo(HashSet(), ::tileId))

    /**
     * Blurred unless this phone noted that it was not private (a deleted item's list no longer says), and blurred when the folder noted with it is
     * one marked private now ([marked]: the [folderPrint] of each). With any folder marked, an item noted with no folder may be from one: blurred.
     */
    fun private(item: HeldItem, marked: Set<String> = emptySet()): Boolean =
        item.isPrivate != false || item.folderPrint in marked || (item.folderPrint == null && marked.isNotEmpty())

    /** "Show all" holds until the app leaves the screen: [shownAt] is the count of leaves it was granted at ([PrivateBlur.backgrounds]). */
    fun revealed(shownAt: Int?, backgrounds: Int): Boolean = shownAt == backgrounds

    /** What Back does in the grid, also when the list cannot be read and no grid is there to clear a selection. */
    fun back(selected: Boolean, selectMode: Boolean): Back = when {
        selected -> Back.CLEAR
        selectMode -> Back.STOP_SELECTING
        else -> Back.CLOSE
    }

    enum class Back { CLEAR, STOP_SELECTING, CLOSE }

    /** The days a tile shows: only for an item in its hold that a run can erase after it. */
    fun days(item: HeldItem, nowMs: Long, cannotErase: Boolean): Int =
        if (item.kind == HeldKind.HELD && !item.asked && !cannotErase) CloudDeleteRules.daysLeft(item.purgeAfterMs, nowMs) else 0

    /** The thumbnail of a tile, never an original; [revealed] only after the Vault's lock agreed. An erased item has none to ask for. */
    fun thumb(item: HeldItem, sizePx: Int, paper: Int, ink: Int, days: Int = 0, revealed: Boolean = false, marked: Set<String> = emptySet()): CloudThumb =
        CloudThumb(
            item.id, sizePx, private(item, marked) && !revealed, item.isVideo == true, hasThumb = item.kind != HeldKind.ERASED_ON_PHONE,
            paper = paper, ink = ink, days = days, phone = item.onPhone,
        )
}
