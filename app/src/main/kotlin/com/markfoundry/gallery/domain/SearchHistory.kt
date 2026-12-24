package com.markfoundry.gallery.domain

import java.util.Locale
import org.json.JSONArray

/** Recent searches, newest first. Pure list operations plus the JSON the store writes. */
object SearchHistory {
    /** Design 3: "Keep the last 8 searches". */
    const val MAX = 8

    /** Puts [query] first, drops an older copy that differs only in case or spacing, keeps at most [max]. */
    fun add(list: List<String>, query: String, max: Int = MAX): List<String> {
        val q = normalize(query)
        if (q.isEmpty()) return list
        val key = q.lowercase(Locale.ROOT)
        return (listOf(q) + list.filterNot { normalize(it).lowercase(Locale.ROOT) == key }).take(max)
    }

    fun remove(list: List<String>, query: String): List<String> {
        val key = normalize(query).lowercase(Locale.ROOT)
        return list.filterNot { normalize(it).lowercase(Locale.ROOT) == key }
    }

    fun toJson(list: List<String>): String = JSONArray(list).toString()

    /** Never throws; a broken file is an empty history. */
    fun fromJson(text: String?): List<String> {
        val a = try {
            JSONArray(text ?: return emptyList())
        } catch (_: Exception) {
            return emptyList()
        }
        var out = emptyList<String>()
        // Oldest first through add() so duplicates and the cap behave exactly like live use.
        for (i in a.length() - 1 downTo 0) (a.opt(i) as? String)?.let { out = add(out, it) }
        return out
    }

    private fun normalize(q: String) = q.trim().replace(Regex("\\s+"), " ")
}
