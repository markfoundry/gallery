package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * The folders whose thumbnails are blurred (docs/PRIVATE-BLUR.md), and whether the user lifted the blur for this
 * session ([revealed]). One rule decides every surface: [isBlurred]. A folder is an album's key ([Albums.keyOf]: the
 * relative path, or the bucket name when the path is unknown), so a subfolder is its own album and a folder moved or
 * renamed by another app is no longer blurred. Blur hides pictures from a glance over the shoulder; it is not
 * security, the Vault is.
 *
 * Only [keys] are saved. [revealed] lasts until the app leaves the screen.
 */
data class PrivateFolders(val keys: Set<String> = emptySet(), val revealed: Boolean = false) {
    /** At least one folder is marked, revealed or not. */
    val any: Boolean get() = keys.isNotEmpty()

    /** True when thumbnails of [folderKey] are blurred now. */
    fun isBlurred(folderKey: String): Boolean = !revealed && folderKey in keys

    /** The rule every thumbnail goes through. Allocation-free: the key is a string the item already holds. */
    fun isBlurred(item: MediaItem): Boolean = keys.isNotEmpty() && !revealed && Albums.keyOf(item) in keys

    /** The folder is marked, whether or not the blur is lifted for now. */
    fun isMarked(folderKey: String): Boolean = folderKey in keys

    fun blur(folderKey: String): PrivateFolders = if (canBlur(folderKey)) copy(keys = keys + folderKey) else this

    fun unblur(folderKey: String): PrivateFolders = copy(keys = keys - folderKey)

    fun withBlurred(folderKey: String, on: Boolean): PrivateFolders = if (on) blur(folderKey) else unblur(folderKey)

    fun reveal(on: Boolean): PrivateFolders = if (revealed == on) this else copy(revealed = on)

    /** How many of [items] are blurred now. */
    fun count(items: List<MediaItem>): Int = if (keys.isEmpty() || revealed) 0 else items.count { Albums.keyOf(it) in keys }

    /** Sorted, so saving the same folders never changes the file. [revealed] is never written. */
    fun toJson(): String = JSONObject().put("version", VERSION).put("folders", JSONArray(keys.sorted())).toString()

    companion object {
        const val VERSION = 1

        /** A user's own album has no folder: its photos live in other folders, which are blurred (or not) on their own. */
        fun canBlur(folderKey: String): Boolean = folderKey.isNotEmpty() && !VirtualAlbums.isKey(folderKey)

        /** Never throws: a missing or broken file blurs nothing, and unreadable entries are skipped. */
        fun fromJson(text: String?): PrivateFolders {
            val o = try {
                JSONObject(text ?: return PrivateFolders())
            } catch (_: Exception) {
                return PrivateFolders()
            }
            return fromJsonObject(o)
        }

        /** [fromJson] of an object the store already parsed. */
        fun fromJsonObject(o: JSONObject?): PrivateFolders {
            val folders = o?.optJSONArray("folders") ?: return PrivateFolders()
            val keys = (0 until folders.length()).mapNotNull { i -> (folders.opt(i) as? String)?.takeIf(::canBlur) }
            return PrivateFolders(keys.toSet())
        }
    }
}
