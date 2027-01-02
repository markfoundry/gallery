package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.backup.cloud.removal.DeleteItem
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState

/**
 * The viewer's bin for the page shown. [item] is what a tap hands the confirm sheet, null while the action is off; [off] why, when the list is the
 * reason. The tap keeps this value, so what is confirmed is what was on screen when the sheet opened.
 */
internal data class ViewerBin(val off: String?, val item: DeleteItem?, val librarySize: Int)

internal object CloudViewerDelete {
    /** Off exactly when the library's bulk Delete is ([CloudLibraryPage.binOn]), and for an id the list does not name (it has nothing to hand over). */
    fun bin(state: LibraryState, id: String?): ViewerBin {
        val page = CloudLibraryPage.of(state)
        val item = id?.let { CloudTiles.deleteItems(page.rows, listOf(it)).singleOrNull() }
        return ViewerBin(CloudLibraryPage.binOff(page, page.rows), item?.takeIf { CloudLibraryPage.binOn(page, page.rows, chosen = true) }, page.rows.size)
    }

    /** The page to show once [id] has left [pages]: the next one, else the one before; null when none is left. */
    fun pageAfter(pages: List<String>, id: String): Int? {
        val at = pages.indexOf(id)
        return if (at < 0 || pages.size < 2) null else minOf(at, pages.size - 2)
    }
}
