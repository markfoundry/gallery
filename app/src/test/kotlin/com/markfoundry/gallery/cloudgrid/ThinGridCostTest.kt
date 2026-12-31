package com.markfoundry.gallery.cloudgrid

import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.components.GridRows
import com.markfoundry.gallery.ui.library.TimelineKey
import com.markfoundry.gallery.ui.library.TimelineMemo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What 2,000 moved photos among 20,000 on the phone cost per publish of the list (docs/CLOUD_GRID.md, "Speed"): the tiles, the merge, the
 * timeline's sort, the grid's rows and the list's equals. The bounds are loose (a busy build machine); the numbers printed are the record.
 */
class ThinGridCostTest {
    private val local = List(20_000) { phoneFile(it * 2, id = 1L + it) }
    private val records = List(2_000) { moved(it * 20 + 1, media = 100_000L + it, trashUntil = if (it % 2 == 0) 99 else 0) }
    private val key = TimelineKey(hideScreenshots = false, sortKey = SortKey.TAKEN, descending = true)

    private fun <T> best(runs: Int = 7, block: () -> T): Pair<T, Double> {
        var out = block()
        var best = Double.MAX_VALUE
        repeat(runs) {
            val t = System.nanoTime()
            out = block()
            best = minOf(best, (System.nanoTime() - t) / 1e6)
        }
        return out to best
    }

    @Test
    fun twoThousandMovedAmongTwentyThousand() {
        val (tiles, tilesMs) = best { MovedTiles.of(records, local) }
        val (merged, mergeMs) = best { MovedTiles.merged(local, tiles, GridFilter.ALL) }
        val (shown, sortMs) = best { TimelineMemo.build(merged, key) }
        val (rows, rowsMs) = best { GridRows(shown, Grouping.dateOf(SortKey.TAKEN)).rows(Granularity.DAY) }
        val (plain, plainMs) = best { GridRows(TimelineMemo.build(local, key), Grouping.dateOf(SortKey.TAKEN)).rows(Granularity.DAY) }
        val again = TimelineMemo.build(MovedTiles.merged(local, MovedTiles.of(records, local), GridFilter.ALL), key)
        val (same, equalsMs) = best { shown == again }
        val (keys, keysMs) = best { rows.filterIsInstance<Row.Tile>().mapTo(HashSet(shown.size * 2)) { it.key } }
        println("thin grid cost, 20,000 on the phone + 2,000 moved: tiles %.1f ms, merge %.1f ms, sort %.1f ms, rows %.1f ms (%.1f ms with none moved, sort included), list equals %.1f ms, keys %.1f ms".format(tilesMs, mergeMs, sortMs, rowsMs, plainMs, equalsMs, keysMs))
        assertEquals(22_000, shown.size)
        assertEquals(22_000, keys.size)
        assertTrue(same)
        assertTrue(plain.isNotEmpty())
        assertTrue("tiles $tilesMs ms", tilesMs < 200)
        assertTrue("merge $mergeMs ms", mergeMs < 100)
        assertTrue("rows $rowsMs ms", rowsMs < 400)
    }
}
