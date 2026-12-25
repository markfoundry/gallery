package com.markfoundry.gallery.ui.open

/**
 * Where a handed-over file lives, when the Uri says, so the standalone viewer can apply the private-folder rule to a
 * photo of a blurred folder (docs/PRIVATE-BLUR.md). MediaStore Uris are asked for their RELATIVE_PATH; the system's files
 * provider names the folder in its document id. Any other provider is unknown, and an unknown folder is not covered: a
 * file from a chat app or a browser is not in one of the user's folders.
 */
internal object OpenFolders {
    private const val FILES_PROVIDER = "com.android.externalstorage.documents"

    /** The folder inside a volume for the files provider's `volume:path/to/file` id; null for anything else. */
    fun ofDocument(authority: String?, documentId: String?): String? {
        if (authority != FILES_PROVIDER || documentId == null) return null
        val path = documentId.substringAfter(':', missingDelimiterValue = "").takeIf { it.isNotEmpty() } ?: return null
        val folder = path.substringBeforeLast('/', missingDelimiterValue = "")
        return if (folder.isEmpty()) null else "$folder/"
    }

    /** A relative path as MediaStore writes it (trailing slash); "" when there is none. */
    fun normalized(path: String?): String = path.orEmpty().let { if (it.isEmpty() || it.endsWith("/")) it else "$it/" }
}
