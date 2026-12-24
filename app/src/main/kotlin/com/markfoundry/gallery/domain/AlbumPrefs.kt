package com.markfoundry.gallery.domain

import org.json.JSONArray
import org.json.JSONObject

enum class AlbumSort(val label: String) {
    RECENT("Recent"),
    NAME("Name"),
    SIZE("Size"),
}

/**
 * How the Albums tab shows folders: which are pinned (newest pin first), which are hidden from the
 * list, and the sort. Keys are [Album.key]s. Stored in its own small JSON file.
 */
data class AlbumPrefs(
    val pinned: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val sort: AlbumSort = AlbumSort.RECENT,
) {
    fun isPinned(key: String) = key in pinned

    fun isHidden(key: String) = key in hidden

    /** Pinning shows the folder again if it was hidden, and moves it to the top of the pins. */
    fun pin(key: String) = copy(pinned = listOf(key) + (pinned - key), hidden = hidden - key)

    fun unpin(key: String) = copy(pinned = pinned - key)

    /** A hidden folder cannot stay pinned. */
    fun hide(key: String) = copy(hidden = hidden + key, pinned = pinned - key)

    fun unhide(key: String) = copy(hidden = hidden - key)

    fun toJson(): String = JSONObject()
        .put("version", VERSION)
        .put("pinned", JSONArray(pinned))
        .put("hidden", JSONArray(hidden.sorted()))
        .put("sort", sort.name)
        .toString()

    companion object {
        const val VERSION = 1

        /** Never throws: a missing or broken file gives the defaults for whatever cannot be read. */
        fun fromJson(text: String?): AlbumPrefs {
            val o = try {
                JSONObject(text ?: return AlbumPrefs())
            } catch (_: Exception) {
                return AlbumPrefs()
            }
            return AlbumPrefs(
                pinned = strings(o.optJSONArray("pinned")).distinct(),
                hidden = strings(o.optJSONArray("hidden")).toSet(),
                sort = AlbumSort.entries.firstOrNull { it.name == o.optString("sort") } ?: AlbumSort.RECENT,
            ).let { it.copy(pinned = it.pinned.filterNot(it.hidden::contains)) }
        }

        internal fun strings(a: JSONArray?): List<String> {
            if (a == null) return emptyList()
            return (0 until a.length()).mapNotNull { i -> (a.opt(i) as? String)?.takeIf { it.isNotEmpty() } }
        }
    }
}
