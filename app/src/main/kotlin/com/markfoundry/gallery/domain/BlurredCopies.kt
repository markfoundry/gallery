package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem

/**
 * What the user is told when a copy of a photo from a blurred folder lands in a folder that is not blurred, with the
 * folder to offer ([folderKey], as `Albums.keyOf` writes it).
 */
data class CopyNote(val folderKey: String, val folderName: String) {
    val message: String get() = "The copy is in $folderName and is not blurred"

    companion object {
        const val ACTION = "Blur that folder too"
    }
}

/**
 * Copies made by the app (a rotated copy, an edited copy, a cut-out, the still or clip of a Motion Photo) must not
 * quietly put a blurred photo's pixels in a folder that shows them sharp (docs/PRIVATE-BLUR.md). Pure rules: the folder
 * order a copy tries, and the note when it still ended up somewhere that is not blurred.
 */
object BlurredCopies {
    /**
     * [wanted]: the folders a copy of [item] tries, in order. When the item's own folder is marked, that folder goes
     * first, so the copy stays where the blur is. Otherwise [wanted] is returned as it was.
     */
    fun folders(item: MediaItem, blurred: PrivateFolders, wanted: List<String>): List<String> {
        // A photo whose folder is only known by its bucket name has no path a copy could go to.
        val own = item.relativePath
        if (own.isEmpty() || !blurred.isMarked(Albums.keyOf(item)) || wanted.firstOrNull() == own) return wanted
        return listOf(own) + wanted.filter { it != own }
    }

    /**
     * The note for a copy of [item] that landed in [landedPath] (its MediaStore RELATIVE_PATH), or null when nothing needs
     * saying: the item's folder is not marked, the copy is in it, the landing folder is blurred already or cannot be, or
     * where it landed is not known.
     */
    fun note(item: MediaItem, landedPath: String?, blurred: PrivateFolders): CopyNote? {
        val path = landedPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val landed = if (path.endsWith("/")) path else "$path/"
        val own = Albums.keyOf(item)
        if (!blurred.isMarked(own) || sameFolder(own, landed) || blurred.isMarked(landed) || !PrivateFolders.canBlur(landed)) return null
        return CopyNote(landed, landed.trimEnd('/').substringAfterLast('/').ifEmpty { landed })
    }

    private fun sameFolder(a: String, b: String) = a.trimEnd('/') == b.trimEnd('/')
}
