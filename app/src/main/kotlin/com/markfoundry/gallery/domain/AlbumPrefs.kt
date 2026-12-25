package com.markfoundry.gallery.domain

import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.Look
import com.markfoundry.gallery.settings.SortKey
import org.json.JSONArray
import org.json.JSONObject

enum class AlbumSort(val label: String) {
    RECENT("Most recent"),
    NAME("Name"),
    SIZE("Size"),
}

/**
 * How one album shows its photos, remembered per album (design 5.17). Null fields follow the app's settings; [look]
 * null means the app's own Look.
 */
data class AlbumView(
    val sortKey: SortKey? = null,
    val descending: Boolean? = null,
    val grouping: Granularity? = null,
    val look: Look? = null,
) {
    val isDefault: Boolean get() = this == AlbumView()
}

/**
 * How the Library shows folders: which are pinned to the top of the grid (newest pin first), which are added to the
 * Collections row ([inRow], in the order they were added), which are hidden, the grid sort, names the user gave
 * albums inside the app ([names]; the folder on the phone keeps its own name), and per-album views. Keys are
 * [Album.key]s. Stored in its own small JSON file; files written before [inRow], [names] and [views] still read.
 */
data class AlbumPrefs(
    val pinned: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val sort: AlbumSort = AlbumSort.RECENT,
    val inRow: List<String> = emptyList(),
    val names: Map<String, String> = emptyMap(),
    val views: Map<String, AlbumView> = emptyMap(),
) {
    fun isPinned(key: String) = key in pinned

    fun isHidden(key: String) = key in hidden

    fun isInRow(key: String) = key in inRow

    /** Pinning shows the folder again if it was hidden, and moves it to the top of the pins. */
    fun pin(key: String) = copy(pinned = listOf(key) + (pinned - key), hidden = hidden - key)

    fun unpin(key: String) = copy(pinned = pinned - key)

    /** Adds the album's card after the others in the Collections row (and shows it again if it was hidden). */
    fun showInRow(key: String) = copy(inRow = (inRow - key) + key, hidden = hidden - key)

    fun removeFromRow(key: String) = copy(inRow = inRow - key)

    /** A hidden folder cannot stay pinned or in the row. */
    fun hide(key: String) = copy(hidden = hidden + key, pinned = pinned - key, inRow = inRow - key)

    fun unhide(key: String) = copy(hidden = hidden - key)

    /** The name the app shows for [album]: the user's, else the folder's. */
    fun nameOf(album: Album): String = names[album.key] ?: album.name

    /** A blank [name] (or the folder's own name) goes back to the folder's name. */
    fun rename(album: Album, name: String): AlbumPrefs {
        val n = name.trim()
        return copy(names = if (n.isEmpty() || n == album.name) names - album.key else names + (album.key to n))
    }

    fun viewOf(key: String): AlbumView = views[key] ?: AlbumView()

    fun withView(key: String, view: AlbumView) = copy(views = if (view.isDefault) views - key else views + (key to view))

    /**
     * Puts [key] back the way it was in [before]: hidden or not, its pin (at its old place) and its row card. Used
     * by Undo after hiding or unhiding, so a change made to other albums in the meantime survives.
     */
    fun restore(key: String, before: AlbumPrefs): AlbumPrefs {
        fun List<String>.restoredFrom(old: List<String>): List<String> {
            val without = this - key
            val at = old.indexOf(key)
            return if (at < 0) without else without.toMutableList().apply { add(at.coerceAtMost(size), key) }
        }
        return copy(
            hidden = if (key in before.hidden) hidden + key else hidden - key,
            pinned = pinned.restoredFrom(before.pinned),
            inRow = inRow.restoredFrom(before.inRow),
        )
    }

    /** Drops everything kept for [key]: an album of the user's own was deleted. */
    fun forget(key: String) = copy(pinned = pinned - key, hidden = hidden - key, inRow = inRow - key, names = names - key, views = views - key)

    /** Undo of [forget]: [key]'s pin, row card, hiding, name and view as they were in [before]; other changes stay. */
    fun unforget(key: String, before: AlbumPrefs): AlbumPrefs {
        val r = restore(key, before)
        return r.copy(
            names = before.names[key]?.let { r.names + (key to it) } ?: (r.names - key),
            views = before.views[key]?.let { r.views + (key to it) } ?: (r.views - key),
        )
    }

    fun toJson(): String = JSONObject()
        .put("version", VERSION)
        .put("pinned", JSONArray(pinned))
        .put("hidden", JSONArray(hidden.sorted()))
        .put("sort", sort.name)
        .put("inRow", JSONArray(inRow))
        .put("names", JSONObject().apply { for ((k, v) in names.toSortedMap()) put(k, v) })
        .put(
            "views",
            JSONObject().apply {
                for ((k, v) in views.toSortedMap()) {
                    put(
                        k,
                        JSONObject().apply {
                            v.sortKey?.let { put("sortKey", it.name) }
                            v.descending?.let { put("descending", it) }
                            v.grouping?.let { put("grouping", it.name) }
                            v.look?.let { put("look", it.name) }
                        },
                    )
                }
            },
        )
        .toString()

    companion object {
        const val VERSION = 2

        /** Never throws: a missing or broken file gives the defaults for whatever cannot be read. */
        fun fromJson(text: String?): AlbumPrefs {
            val o = try {
                JSONObject(text ?: return AlbumPrefs())
            } catch (_: Exception) {
                return AlbumPrefs()
            }
            return fromJsonObject(o)
        }

        /** [fromJson] of an object already parsed (the store parses its file once). Never throws. */
        fun fromJsonObject(o: JSONObject?): AlbumPrefs {
            if (o == null) return AlbumPrefs()
            val hidden = strings(o.optJSONArray("hidden")).toSet()
            return AlbumPrefs(
                pinned = strings(o.optJSONArray("pinned")).distinct().filterNot(hidden::contains),
                hidden = hidden,
                sort = AlbumSort.entries.firstOrNull { it.name == o.optString("sort") } ?: AlbumSort.RECENT,
                inRow = strings(o.optJSONArray("inRow")).distinct().filterNot(hidden::contains),
                names = o.optJSONObject("names")?.let { n ->
                    n.keys().asSequence().mapNotNull { k -> (n.opt(k) as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let { k to it } }.toMap()
                }.orEmpty(),
                views = o.optJSONObject("views")?.let { v ->
                    v.keys().asSequence().mapNotNull { k -> v.optJSONObject(k)?.let { k to view(it) } }.filterNot { it.second.isDefault }.toMap()
                }.orEmpty(),
            )
        }

        private fun view(o: JSONObject) = AlbumView(
            sortKey = SortKey.entries.firstOrNull { it.name == o.optString("sortKey") },
            descending = if (o.opt("descending") is Boolean) o.getBoolean("descending") else null,
            grouping = Granularity.entries.firstOrNull { it.name == o.optString("grouping") },
            look = Look.entries.firstOrNull { it.name == o.optString("look") && it != Look.CUSTOM },
        )

        internal fun strings(a: JSONArray?): List<String> {
            if (a == null) return emptyList()
            return (0 until a.length()).mapNotNull { i -> (a.opt(i) as? String)?.takeIf { it.isNotEmpty() } }
        }
    }
}
