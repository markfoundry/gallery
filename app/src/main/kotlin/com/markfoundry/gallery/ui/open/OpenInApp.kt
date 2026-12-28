package com.markfoundry.gallery.ui.open

import android.content.Context
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.IndexRow
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaStoreProvider
import com.markfoundry.gallery.data.decodeOrNull
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.ui.privacy.PrivateBlur

/**
 * "Open in <app>" on the standalone viewer of another app's photo (the owner's decision after core-8). The viewer stays a
 * standalone one, and Back still returns to the sender; a photo that is also in this app's library has a button that hands it to
 * the app's own viewer (Delete, Edit, Favourite, Info, swiping through the library). The user presses it, so the task switch
 * is theirs. The main screen decides again when it gets the request ([com.markfoundry.gallery.ui.viewer.ViewerRestore.request]).
 */
internal object OpenInApp {
    /** The button's test tag. */
    const val TAG = "open-with-open-in-app-btn"

    /** The button's label; the app's name comes from [AppInfo.NAME] only. */
    fun label(): String = "Open in ${AppInfo.NAME}"

    /**
     * The library id the button hands over for the handed-over file at [uri], or null (no button). Only a MediaStore photo or video
     * ([OpenRequests.mediaStoreId]: another provider's file, the photo picker, the Vault's own files and audio have none) that
     * [row] (the library's own query of that id) says is in the library, with full access to it, and not in a folder marked
     * private: the library's viewer would show the photo it opens on sharp. Anything unknown means no button.
     */
    fun offered(uri: String, access: Access, row: IndexRow?, folders: PrivateFolders): Long? {
        val id = OpenRequests.mediaStoreId(uri) ?: return null
        if (access != Access.FULL || row == null || row.id != id) return null
        // Trashed rows are left out by the query itself; an untyped row in a hidden folder is not in the library either.
        if (row.hidden || row.expiresSec > 0) return null
        if (folders.isMarked(row.relativePath.ifEmpty { row.bucket })) return null
        return id
    }

    /** [offered] for a handed-over [uri], asking MediaStore for its row with the library's own selection. Off the main thread. */
    fun libraryIdOf(context: Context, uri: String): Long? {
        val id = OpenRequests.mediaStoreId(uri) ?: return null
        val access = MediaAccess.current(context)
        if (access != Access.FULL) return null
        val row = decodeOrNull { MediaStoreProvider(context).rows(longArrayOf(id))?.firstOrNull() }
        return offered(uri, access, row, PrivateBlur.current)
    }
}
