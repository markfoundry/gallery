package com.markfoundry.gallery.ui.components.dot

import androidx.collection.LruCache

/**
 * The dot-matrix display face of the Dot style (DESIGN-DOT 3.2): our own 5 x 7 glyphs, drawn as dots, no font file.
 * Digits, A to Z and thirteen symbols; lower case maps to upper case. Pure Kotlin, so geometry is unit tested.
 *
 * Geometry is in pitch units: a dot centre sits at (column + 0.5, row + 0.5), a letter advances [ADVANCE] pitches
 * (5 columns and a gap), so a string of n letters is `6n - 1` pitches wide and [ROWS] high. Drawing scales the
 * canvas by the pitch in pixels, so one cached layout serves every size.
 */
object DotFont {
    const val COLUMNS = 5
    const val ROWS = 7
    const val ADVANCE = COLUMNS + 1

    /** Reveal buckets of the ripple-in (DESIGN-DOT 7.2, D1): dots light along the diagonal in this many steps. */
    const val BUCKETS = 8

    /** Dot diameter as a share of the pitch. */
    const val DOT = 0.84f

    /** Rows of five, top to bottom, `#` = dot (DESIGN-DOT 3.2). */
    val GLYPHS: Map<Char, String> = mapOf(
        '0' to ".###. #...# #..## #.#.# ##..# #...# .###.",
        '1' to "..#.. .##.. ..#.. ..#.. ..#.. ..#.. .###.",
        '2' to ".###. #...# ....# ...#. ..#.. .#... #####",
        '3' to ".###. #...# ....# ..##. ....# #...# .###.",
        '4' to "...#. ..##. .#.#. #..#. ##### ...#. ...#.",
        '5' to "##### #.... ####. ....# ....# #...# .###.",
        '6' to "..##. .#... #.... ####. #...# #...# .###.",
        '7' to "##### ....# ...#. ..#.. .#... .#... .#...",
        '8' to ".###. #...# #...# .###. #...# #...# .###.",
        '9' to ".###. #...# #...# .#### ....# ...#. .##..",
        'A' to ".###. #...# #...# ##### #...# #...# #...#",
        'B' to "####. #...# #...# ####. #...# #...# ####.",
        'C' to ".###. #...# #.... #.... #.... #...# .###.",
        'D' to "####. #...# #...# #...# #...# #...# ####.",
        'E' to "##### #.... #.... ####. #.... #.... #####",
        'F' to "##### #.... #.... ####. #.... #.... #....",
        'G' to ".###. #...# #.... #.### #...# #...# .####",
        'H' to "#...# #...# #...# ##### #...# #...# #...#",
        'I' to ".###. ..#.. ..#.. ..#.. ..#.. ..#.. .###.",
        'J' to "..### ...#. ...#. ...#. ...#. #..#. .##..",
        'K' to "#...# #..#. #.#.. ##... #.#.. #..#. #...#",
        'L' to "#.... #.... #.... #.... #.... #.... #####",
        'M' to "#...# ##.## #.#.# #.#.# #...# #...# #...#",
        'N' to "#...# ##..# #.#.# #..## #...# #...# #...#",
        'O' to ".###. #...# #...# #...# #...# #...# .###.",
        'P' to "####. #...# #...# ####. #.... #.... #....",
        'Q' to ".###. #...# #...# #...# #.#.# #..#. .##.#",
        'R' to "####. #...# #...# ####. #.#.. #..#. #...#",
        'S' to ".#### #.... #.... .###. ....# ....# ####.",
        'T' to "##### ..#.. ..#.. ..#.. ..#.. ..#.. ..#..",
        'U' to "#...# #...# #...# #...# #...# #...# .###.",
        'V' to "#...# #...# #...# #...# #...# .#.#. ..#..",
        'W' to "#...# #...# #...# #.#.# #.#.# ##.## #...#",
        'X' to "#...# #...# .#.#. ..#.. .#.#. #...# #...#",
        'Y' to "#...# #...# .#.#. ..#.. ..#.. ..#.. ..#..",
        'Z' to "##### ....# ...#. ..#.. .#... #.... #####",
        ' ' to "..... ..... ..... ..... ..... ..... .....",
        '.' to "..... ..... ..... ..... ..... .##.. .##..",
        ',' to "..... ..... ..... ..... .##.. ..#.. .#...",
        ':' to "..... .##.. .##.. ..... .##.. .##.. .....",
        '-' to "..... ..... ..... ##### ..... ..... .....",
        '/' to "....# ....# ...#. ..#.. .#... #.... #....",
        '+' to "..... ..#.. ..#.. ##### ..#.. ..#.. .....",
        '%' to "##..# ##..# ...#. ..#.. .#... #..## #..##",
        '!' to "..#.. ..#.. ..#.. ..#.. ..#.. ..... ..#..",
        '?' to ".###. #...# ....# ...#. ..#.. ..... ..#..",
        '\'' to "..#.. ..#.. ..... ..... ..... ..... .....",
        '>' to "#.... .#... ..#.. ...#. ..#.. .#... #....",
        '<' to "....# ...#. ..#.. .#... ..#.. ...#. ....#",
    )

    /** Each glyph as 35 bits, row-major from the top left (bit `row * 5 + column`). */
    private val bits: Map<Char, Long> = GLYPHS.mapValues { (_, rows) -> pack(rows, COLUMNS, ROWS) }

    /** True when every character of [text] has a glyph (lower case counts as upper case). */
    fun supports(text: String): Boolean = text.isNotEmpty() && text.all { it.uppercaseChar() in bits }

    /** Whether the dot at [column], [row] of [c] is lit; false for characters without a glyph. */
    fun lit(c: Char, column: Int, row: Int): Boolean {
        val b = bits[c.uppercaseChar()] ?: return false
        return b and (1L shl (row * COLUMNS + column)) != 0L
    }

    /** Pitches across [chars] letters: `6n - 1`, 0 for none. */
    fun widthPitches(chars: Int): Int = if (chars <= 0) 0 else chars * ADVANCE - 1

    private val layouts = LruCache<String, DotLayout>(96)
    private val glyphs = HashMap<Char, DotGlyph>()

    /** The dots of [text], cached (an LRU of 96 strings): headers, counters and titles build theirs once. */
    fun layout(text: String): DotLayout {
        val key = text.uppercase()
        return synchronized(layouts) { layouts[key] } ?: DotLayout.of(key).also { synchronized(layouts) { layouts.put(key, it) } }
    }

    /** One character's dots ordered by column, for counters that swap a glyph column by column (D2). */
    fun glyph(c: Char): DotGlyph = synchronized(glyphs) { glyphs.getOrPut(c.uppercaseChar()) { DotGlyph.of(c.uppercaseChar()) } }

    internal fun pack(rows: String, columns: Int, height: Int): Long {
        val lines = rows.split(' ')
        require(lines.size == height && lines.all { it.length == columns }) { "a glyph is $columns x $height: $rows" }
        var b = 0L
        for (r in 0 until height) for (c in 0 until columns) if (lines[r][c] == '#') b = b or (1L shl (r * columns + c))
        return b
    }
}

/**
 * The dots of one string, in pitch units. [lit] holds x, y pairs sorted into [DotFont.BUCKETS] reveal buckets by
 * `column + row` (the diagonal of the ripple-in); [bucketEnds] are the running counts of pairs, so a reveal of p
 * draws the first `bucketEnds[ceil(p * 8) - 1]` dots in one call. [ghost] holds the unlit positions. [cells] keeps the
 * integer column, row pairs of [lit] in the same order (tests, pictograms). [owner] says which character each lit dot
 * belongs to (one highlighted character, `signalAt`).
 */
class DotLayout internal constructor(
    val chars: Int,
    val widthPitches: Int,
    val heightPitches: Int,
    val cells: ShortArray,
    val lit: FloatArray,
    val ghost: FloatArray,
    val bucketEnds: IntArray,
    val owner: ShortArray,
) {
    /** Number of lit dots. */
    val count: Int get() = lit.size / 2

    /** Lit dots to draw at [reveal] (0 to 1) of the ripple-in. */
    fun revealed(reveal: Float): Int = when {
        reveal >= 1f -> count
        reveal <= 0f -> 0
        else -> bucketEnds[(kotlin.math.ceil(reveal * DotFont.BUCKETS).toInt() - 1).coerceIn(0, DotFont.BUCKETS - 1)]
    }

    companion object {
        internal fun of(text: String): DotLayout {
            val litCells = ArrayList<IntArray>()
            val ghostCells = ArrayList<IntArray>()
            text.forEachIndexed { i, ch ->
                for (r in 0 until DotFont.ROWS) for (c in 0 until DotFont.COLUMNS) {
                    val cell = intArrayOf(i * DotFont.ADVANCE + c, r, i)
                    if (DotFont.lit(ch, c, r)) litCells += cell else ghostCells += cell
                }
            }
            val width = DotFont.widthPitches(text.length)
            return build(text.length, width, DotFont.ROWS, litCells, ghostCells)
        }

        /** Shared by strings and pictograms: sorts [litCells] (column, row, owner) into the reveal buckets. */
        internal fun build(chars: Int, width: Int, height: Int, litCells: List<IntArray>, ghostCells: List<IntArray>): DotLayout {
            val maxSum = (width - 1).coerceAtLeast(0) + (height - 1)
            fun bucket(cell: IntArray) = ((cell[0] + cell[1]) * DotFont.BUCKETS / (maxSum + 1)).coerceIn(0, DotFont.BUCKETS - 1)
            val sorted = litCells.sortedWith(compareBy({ bucket(it) }, { it[0] + it[1] }, { it[0] }))
            val ends = IntArray(DotFont.BUCKETS)
            for (cell in sorted) ends[bucket(cell)]++
            for (k in 1 until DotFont.BUCKETS) ends[k] += ends[k - 1]
            val cells = ShortArray(sorted.size * 2)
            val lit = FloatArray(sorted.size * 2)
            val owner = ShortArray(sorted.size)
            sorted.forEachIndexed { i, cell ->
                cells[i * 2] = cell[0].toShort()
                cells[i * 2 + 1] = cell[1].toShort()
                lit[i * 2] = cell[0] + 0.5f
                lit[i * 2 + 1] = cell[1] + 0.5f
                owner[i] = cell[2].toShort()
            }
            val ghost = FloatArray(ghostCells.size * 2)
            ghostCells.forEachIndexed { i, cell ->
                ghost[i * 2] = cell[0] + 0.5f
                ghost[i * 2 + 1] = cell[1] + 0.5f
            }
            return DotLayout(chars, width, height, cells, lit, ghost, ends, owner)
        }
    }
}

/**
 * One glyph's lit dots in pitch units, ordered by column then row; [columnEnds] are running pair counts per column,
 * so "columns before k" is a prefix and "columns from k" a suffix ([DotCounter] swaps glyphs column by column), and
 * [rows] lists the same dots row-major with [rowEnds] (the scroller bubble rolls by rows).
 */
class DotGlyph internal constructor(val points: FloatArray, val columnEnds: IntArray, val rows: FloatArray, val rowEnds: IntArray) {
    val count: Int get() = points.size / 2

    companion object {
        internal fun of(c: Char): DotGlyph {
            val byColumn = ArrayList<Float>()
            val columnEnds = IntArray(DotFont.COLUMNS)
            for (col in 0 until DotFont.COLUMNS) {
                for (r in 0 until DotFont.ROWS) if (DotFont.lit(c, col, r)) { byColumn += col + 0.5f; byColumn += r + 0.5f }
                columnEnds[col] = byColumn.size / 2
            }
            val byRow = ArrayList<Float>()
            val rowEnds = IntArray(DotFont.ROWS)
            for (r in 0 until DotFont.ROWS) {
                for (col in 0 until DotFont.COLUMNS) if (DotFont.lit(c, col, r)) { byRow += col + 0.5f; byRow += r + 0.5f }
                rowEnds[r] = byRow.size / 2
            }
            return DotGlyph(byColumn.toFloatArray(), columnEnds, byRow.toFloatArray(), rowEnds)
        }
    }
}
