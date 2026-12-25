package com.markfoundry.gallery.domain

/**
 * The folded text of every indexed photo, in memory, for one search at a time: [ids] and their [norms] side by side. A search
 * is a scan with `String.indexOf` (the text of 16,000 photos in a few milliseconds, docs/LIVE-TEXT.md), so no SQL full-text
 * index is needed, and Chinese text matches in the middle of a phrase, which a word tokenizer would not.
 */
class TextSnapshot(val ids: LongArray, val norms: Array<String>) {
    init {
        require(ids.size == norms.size) { "TextSnapshot: ${ids.size} ids for ${norms.size} texts" }
    }

    val size: Int get() = ids.size

    class Hit(val id: Long, val rank: Int)

    /**
     * The photos whose text has every one of [tokens] ([TextSearch.match]), among those [allowed] accepts, best first (whole
     * words, then earlier matches, then newer ids), at most [max].
     */
    fun search(tokens: List<String>, allowed: ((Long) -> Boolean)? = null, max: Int = MAX_HITS): List<Hit> {
        if (tokens.isEmpty()) return emptyList()
        val hits = ArrayList<Hit>()
        for (i in ids.indices) {
            val id = ids[i]
            if (allowed != null && !allowed(id)) continue
            val m = TextSearch.match(norms[i], tokens) ?: continue
            hits += Hit(id, m.rank)
        }
        hits.sortWith(compareByDescending<Hit> { it.rank }.thenByDescending { it.id })
        return if (hits.size > max) hits.subList(0, max).toList() else hits
    }

    companion object {
        const val MAX_HITS = 300
    }
}
