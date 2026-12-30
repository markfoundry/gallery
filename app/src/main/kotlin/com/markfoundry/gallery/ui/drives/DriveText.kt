package com.markfoundry.gallery.ui.drives

import com.markfoundry.gallery.data.drive.TreeIds
import com.markfoundry.gallery.domain.SizeFormat
import java.util.Locale

/** The words of the Drives screens. Pure, so the wording is tested. */
object DriveText {
    const val COPY = "Copy to phone"

    /** Where a granted folder is, for its row: "Card or USB drive, Trips/Goa", "Phone storage, Pictures". */
    fun where(tree: String): String {
        val id = TreeIds.treeDocumentId(tree)
        if (TreeIds.authority(tree) != TreeIds.EXTERNAL_STORAGE || id == null) return "Folder or drive"
        val path = TreeIds.pathOf(id).trim('/')
        val volume = if (TreeIds.isPhoneStorage(tree)) "Phone storage" else "Card or USB drive"
        return if (path.isEmpty()) volume else "$volume, $path"
    }

    /** The Utilities card's line under "Drives and folders". */
    fun added(n: Int, locale: Locale = Locale.getDefault()): String = when (n) {
        0 -> "Browse a USB drive, card or folder"
        1 -> "1 drive or folder"
        else -> "${SizeFormat.count(n, locale)} drives and folders"
    }

    /** The Utilities tab's "Drives" tool card: a count leads. */
    fun toolLine(n: Int, locale: Locale = Locale.getDefault()): String = if (n == 0) "None added" else "${SizeFormat.count(n, locale)} added"

    /** "12 photos, 3 videos". */
    fun contents(photos: Int, videos: Int, locale: Locale = Locale.getDefault()): String {
        val parts = listOfNotNull(
            photos.takeIf { it > 0 }?.let { if (it == 1) "1 photo" else "${SizeFormat.count(it, locale)} photos" },
            videos.takeIf { it > 0 }?.let { if (it == 1) "1 video" else "${SizeFormat.count(it, locale)} videos" },
        )
        return if (parts.isEmpty()) "No photos or videos" else parts.joinToString(", ")
    }

    fun otherFiles(n: Int, locale: Locale = Locale.getDefault()): String =
        if (n == 1) "1 other file is not shown" else "${SizeFormat.count(n, locale)} other files are not shown"

    fun selected(n: Int, locale: Locale = Locale.getDefault()): String = "${SizeFormat.count(n, locale)} selected"

    /** "3 of 12 copied". */
    fun copyProgress(done: Int, total: Int, locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.count(done, locale)} of ${SizeFormat.count(total, locale)} copied"
}
