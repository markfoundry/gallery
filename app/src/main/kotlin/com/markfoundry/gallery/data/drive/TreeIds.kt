package com.markfoundry.gallery.data.drive

import java.io.ByteArrayOutputStream

/**
 * Reads the tree Uris the system folder picker returns (`content://com.android.externalstorage.documents/tree/1234-ABCD%3ADCIM`)
 * without Android's Uri class, so it runs in unit tests. Only the external storage provider (phone storage, memory cards,
 * USB drives) has names worth reading; any other provider's tree gets a plain name.
 */
object TreeIds {
    const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
    private const val PRIMARY = "primary"

    /** The document id of the tree's root folder, decoded ("1234-ABCD:DCIM"); null when [uri] is not a tree Uri. */
    fun treeDocumentId(uri: String): String? {
        val i = uri.indexOf("/tree/")
        if (i < 0) return null
        val part = uri.substring(i + "/tree/".length).substringBefore('/')
        if (part.isEmpty()) return null
        return percentDecoded(part)
    }

    /**
     * [part] with its %XX escapes read as UTF-8 bytes; null for an escape that is not two hex digits. A plus in a Uri is a
     * plus, not a space. Plain Kotlin on purpose: nothing of `java.net` is needed to read a folder's id.
     */
    private fun percentDecoded(part: String): String? {
        val out = ByteArrayOutputStream(part.length)
        var i = 0
        while (i < part.length) {
            val at = part.indexOf('%', i).let { if (it < 0) part.length else it }
            out.write(part.substring(i, at).toByteArray(Charsets.UTF_8))
            if (at == part.length) break
            if (at + 3 > part.length) return null
            val byte = part.substring(at + 1, at + 3).takeIf { h -> h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' } }?.toInt(16) ?: return null
            out.write(byte)
            i = at + 3
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    fun authority(uri: String): String? =
        if (uri.startsWith("content://")) uri.removePrefix("content://").substringBefore('/').ifEmpty { null } else null

    /** "1234-ABCD" of "1234-ABCD:DCIM/Camera"; the whole id when it has no colon. */
    fun volumeOf(docId: String): String = docId.substringBefore(':')

    /** "DCIM/Camera" of "1234-ABCD:DCIM/Camera"; empty at the root. */
    fun pathOf(docId: String): String = if (':' in docId) docId.substringAfter(':') else ""

    /**
     * The library's folder key (`Albums.keyOf`: the relative path, "DCIM/Camera/") of the file [docId] in [tree], so the
     * private-folder rule reads the same for a photo on a card as for one on the phone. Only the system's storage
     * provider has paths in its ids: any other, and a file at the root of a drive, have no key (empty, never blurred).
     */
    fun folderKeyOf(tree: String, docId: String): String {
        if (authority(tree) != EXTERNAL_STORAGE) return ""
        val folder = pathOf(docId).substringBeforeLast('/', "")
        return if (folder.isEmpty()) "" else "$folder/"
    }

    /** The phone's own storage (not a card or a USB drive). */
    fun isPhoneStorage(uri: String): Boolean = rootIdOf(uri) == PRIMARY

    /** The id of the volume's entry in the provider's roots table ("primary" or "1234-ABCD"), for its free space. */
    fun rootIdOf(uri: String): String? {
        if (authority(uri) != EXTERNAL_STORAGE) return null
        return treeDocumentId(uri)?.let(::volumeOf)
    }

    /** True when a storage volume (primary, or with the FAT/exFAT serial [uuid]) is the one the tree's [volumeId] names. */
    fun isVolume(volumeId: String, isPrimary: Boolean, uuid: String?): Boolean =
        if (volumeId == PRIMARY) isPrimary else !isPrimary && uuid != null && uuid.equals(volumeId, ignoreCase = true)

    /** What to call a granted tree until the provider tells: the folder's name, "Phone storage", or "Drive 1234-ABCD". */
    fun defaultName(uri: String): String {
        if (authority(uri) != EXTERNAL_STORAGE) return "Drive or folder"
        val id = treeDocumentId(uri) ?: return "Drive or folder"
        val last = pathOf(id).trim('/').substringAfterLast('/')
        return when {
            last.isNotEmpty() -> last
            volumeOf(id) == PRIMARY -> "Phone storage"
            else -> "Drive ${volumeOf(id)}"
        }
    }
}
