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
        val base: Comparator<MediaItem> = when (key) {
            SortKey.TAKEN -> Comparator { a, b -> a.takenMs.compareTo(b.takenMs) }
            SortKey.ADDED -> Comparator { a, b -> a.addedSec.compareTo(b.addedSec) }
            SortKey.MODIFIED -> Comparator { a, b -> a.modifiedSec.compareTo(b.modifiedSec) }
            SortKey.NAME -> Comparator { a, b -> naturalCompare(a.name, b.name) }
            SortKey.SIZE -> Comparator { a, b -> a.sizeBytes.compareTo(b.sizeBytes) }
        }
        val stable = Comparator<MediaItem> { a, b ->
            val c = base.compare(a, b)
            if (c != 0) c else a.id.compareTo(b.id)
        }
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
