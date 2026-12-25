package com.markfoundry.gallery.data

import android.os.Environment
import android.provider.MediaStore.Files.FileColumns
import com.markfoundry.gallery.domain.FormatSupport
import com.markfoundry.gallery.domain.FormatKind
import java.io.File

/**
 * Which MediaStore rows are the library, in one place: the library index ([MediaStoreProvider]), [MediaSource] (the
 * Trash and plain reads) and the Cleanup scanner ([MediaStoreScanSource]) all use [SELECTION], so a diff, a fetch by
 * id and a full read cover the same rows.
 *
 * Photos and videos are the rows MediaStore typed as such (MEDIA_TYPE_IMAGE, MEDIA_TYPE_VIDEO), plus rows it left
 * untyped (MEDIA_TYPE_NONE) whose MIME type is still an image or video one. Some Android versions and phone makers
 * leave HEIC, AVIF, JPEG XL, RAW, MKV, WebM and other files untyped. Stock Android 11 and later only ever show an app
 * the untyped rows it made itself (checked on API 35), so on those phones the second half finds nothing and costs one
 * index lookup on `media_type`. Untyped rows in hidden folders (a dot name, or a `.nomedia` file, see
 * [HiddenFolders]) stay out, as MediaStore keeps them out of its typed rows. Audio, documents and apps never match.
 */
object MediaQuery {
    private const val TYPE = FileColumns.MEDIA_TYPE
    private const val MIME = FileColumns.MIME_TYPE
    private const val PATH = FileColumns.RELATIVE_PATH
    private const val NAME = FileColumns.DISPLAY_NAME

    /**
     * Written so that SQLite can serve both halves from the `media_type` index (the OR of two indexed terms); the MIME
     * and path tests only run on the few untyped rows.
     */
    const val SELECTION = "$TYPE IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO}) OR " +
        "($TYPE = ${FileColumns.MEDIA_TYPE_NONE} AND ($MIME LIKE 'image/%' OR $MIME LIKE 'video/%') AND " +
        "$PATH NOT LIKE '.%' AND $PATH NOT LIKE '%/.%' AND $NAME NOT LIKE '.%')"

    /** [SELECTION], with [extra] ANDed onto the whole of it. */
    fun selection(extra: String?): String = if (extra == null) SELECTION else "($SELECTION) AND $extra"

    /**
     * What a row of [SELECTION] is: MediaStore's own type when it gave one, else the MIME type's family (the file
     * name's when the MIME type says nothing). Null for anything that is not a photo or a video: those rows are
     * dropped, never shown.
     */
    fun kind(mediaType: Int, mime: String?, name: String?): FormatKind? = when (mediaType) {
        FileColumns.MEDIA_TYPE_IMAGE -> FormatKind.IMAGE
        FileColumns.MEDIA_TYPE_VIDEO -> FormatKind.VIDEO
        FileColumns.MEDIA_TYPE_NONE -> FormatSupport.kindOf(mime, name)?.takeIf { it != FormatKind.AUDIO }
        else -> null
    }

    /** The MIME type the app uses for a row: MediaStore's, or the extension's when MediaStore's says nothing. */
    fun mime(mime: String?, name: String?): String = FormatSupport.mimeOf(mime, name)

    fun untyped(mediaType: Int): Boolean = mediaType == FileColumns.MEDIA_TYPE_NONE
}

/**
 * MediaStore's hidden-folder rule for the untyped rows [MediaQuery.SELECTION] lets in: a file whose name, or any
 * folder above it, starts with a dot, or that sits in a folder (or below one) holding a `.nomedia` file. [exists] says
 * whether a path relative to the volume root exists; answers are kept for the life of this object (one read). A
 * folder that cannot be checked counts as hidden. The volume root itself is never checked.
 */
class HiddenFolders(private val exists: (String) -> Boolean) {
    private val folders = HashMap<String, Boolean>()

    fun isHidden(relativePath: String, name: String): Boolean {
        if (name.startsWith('.')) return true
        val parts = relativePath.split('/').filter { it.isNotEmpty() }
        if (parts.any { it.startsWith('.') }) return true
        for (depth in parts.size downTo 1) {
            val folder = parts.subList(0, depth).joinToString("/")
            val hidden = folders.getOrPut(folder) {
                try {
                    exists("$folder/.nomedia")
                } catch (_: Exception) {
                    true
                }
            }
            if (hidden) return true
        }
        return false
    }

    companion object {
        /** On the primary volume (the only one whose root an app can name without storage access). */
        fun primary(): HiddenFolders {
            val root = Environment.getExternalStorageDirectory()
            return HiddenFolders { File(root, it).exists() }
        }
    }
}

/**
 * Types the rows of one read for both readers ([MediaSource], [IndexRowReader]), so they agree on every row. After
 * [type], [isVideo], [mime], [untyped] and [hidden] describe that row; nothing is allocated for a typed row whose
 * MIME type is already clean (the common case), and equal MIME types share one string.
 */
internal class RowTyper(private val folders: HiddenFolders) {
    var isVideo = false
        private set
    var mime = ""
        private set
    var untyped = false
        private set
    var hidden = false
        private set
    private val mimes = HashMap<String, String>()

    fun type(mediaType: Int, rawMime: String?, name: String, relativePath: String) {
        val kind = MediaQuery.kind(mediaType, rawMime, name)
        isVideo = kind == FormatKind.VIDEO
        untyped = MediaQuery.untyped(mediaType)
        mime = if (rawMime != null && !FormatSupport.isVague(rawMime)) {
            mimes.getOrPut(rawMime) { MediaQuery.mime(rawMime, name).let { m -> mimes.getOrPut(m) { m } } }
        } else {
            MediaQuery.mime(rawMime, name).let { m -> mimes.getOrPut(m) { m } }
        }
        hidden = kind == null || (untyped && folders.isHidden(relativePath, name))
    }
}
