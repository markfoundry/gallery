package com.markfoundry.gallery.ui.map

/**
 * Measured count labels, kept by count: a map has a few hundred distinct counts at most, and a frame draws a label for
 * every cluster in view, so the lookup is by the count itself and nothing is formatted or measured for one already
 * known. [label] makes a count's text (empty for none) and [measure] lays a text out; the cache starts over at [limit]
 * entries instead of growing with every count ever seen.
 */
internal class LabelCache<T : Any>(
    private val label: (count: Int) -> String = MapDots::label,
    private val measure: (text: String) -> T,
    private val limit: Int = MAX_LABELS,
) {
    private val cache = HashMap<Int, T>()

    val size: Int get() = cache.size

    /** The measured label of [count], or null when it has none (a single photo). */
    fun of(count: Int): T? {
        cache[count]?.let { return it }
        val text = label(count)
        if (text.isEmpty()) return null
        if (cache.size > limit) cache.clear()
        return measure(text).also { cache[count] = it }
    }

    private companion object {
        const val MAX_LABELS = 400
    }
}
