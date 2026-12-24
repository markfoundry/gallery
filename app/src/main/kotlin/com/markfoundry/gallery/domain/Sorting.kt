package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.SortKey

object Sorting {
    /**
     * Ties are broken by id so the order is the same on every reload. Names sort the way people
     * read them: case-insensitive, with numbers compared by value ("IMG_2" before "IMG_10").
     * The comparators never allocate, which keeps a 50,000-item sort fast.
     */
    fun apply(items: List<MediaItem>, key: SortKey, descending: Boolean): List<MediaItem> {
        val date = Grouping.dateOf(key)
        val base: Comparator<MediaItem> = when {
            date != null -> Comparator.comparingLong { date(it) }
            key == SortKey.NAME -> Comparator { a, b -> naturalCompare(a.name, b.name) }
            else -> Comparator.comparingLong { it.sizeBytes }
        }
        val stable = base.thenComparingLong { it.id }
        return items.sortedWith(if (descending) stable.reversed() else stable)
    }

    /** Case-insensitive; runs of digits compare by value, then by length (so "07" follows "7"). */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                val si = i
                val sj = j
                while (i < a.length && a[i] == '0') i++
                while (j < b.length && b[j] == '0') j++
                val ni = i
                val nj = j
                while (i < a.length && a[i].isDigit()) i++
                while (j < b.length && b[j].isDigit()) j++
                val lenA = i - ni
                val lenB = j - nj
                if (lenA != lenB) return lenA.compareTo(lenB)
                for (k in 0 until lenA) {
                    val d = a[ni + k].compareTo(b[nj + k])
                    if (d != 0) return d
                }
                val zeros = (i - si).compareTo(j - sj)
                if (zeros != 0) return zeros
            } else {
                val d = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (d != 0) return d
                i++
                j++
            }
        }
        return (a.length - i).compareTo(b.length - j)
    }
}
