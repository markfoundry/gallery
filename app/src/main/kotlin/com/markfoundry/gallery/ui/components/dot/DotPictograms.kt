package com.markfoundry.gallery.ui.components.dot

/**
 * The six empty-state pictograms of the Dot style (DESIGN-DOT 3.2 and 3.4), drawn on a 9 x 9 dot grid by us. Used
 * large ([DotField]) in empty states and on the vault lock screen, never as toolbar icons (too coarse at 24 dp).
 */
object DotPictograms {
    const val SIZE = 9

    const val PHOTO = "photo"
    const val LOCK = "lock"
    const val TRASH = "trash"
    const val HEART = "heart"
    const val SEARCH = "search"
    const val CHECK = "check"

    /** Rows of nine, top to bottom, `#` = lit. */
    val PICTOGRAMS: Map<String, String> = mapOf(
        PHOTO to "......... ######### #.......# #.....#.# #.......# #..#....# #.###.#.# ######### .........",
        LOCK to "..#####.. .#.....#. .#.....#. ######### ######### ####.#### ####.#### ######### #########",
        TRASH to "...###... ######### ......... .#######. .#.#.#.#. .#.#.#.#. .#.#.#.#. .#.#.#.#. .#######.",
        HEART to ".##...##. ####.#### ######### ######### .#######. ..#####.. ...###... ....#.... .........",
        SEARCH to "..####... .#....#.. #......#. #......#. #......#. .#....#.. ..#####.. ......### .......##",
        CHECK to "......... ........# .......## ......##. #....##.. ##..##... .####.... ..##..... .........",
    )

    private val layouts = HashMap<String, DotLayout>()

    /** The pictogram's dots, lit ones in reveal order and the unlit ones as [DotLayout.ghost]; null for an unknown name. */
    fun layout(name: String): DotLayout? {
        val rows = PICTOGRAMS[name] ?: return null
        return synchronized(layouts) {
            layouts.getOrPut(name) {
                val lines = rows.split(' ')
                val lit = ArrayList<IntArray>()
                val ghost = ArrayList<IntArray>()
                for (r in 0 until SIZE) for (c in 0 until SIZE) (if (lines[r][c] == '#') lit else ghost) += intArrayOf(c, r, 0)
                DotLayout.build(1, SIZE, SIZE, lit, ghost)
            }
        }
    }

    /**
     * The pictogram for an empty state's Material icon, by the icon's name (so screens need no change): the photo
     * frame for photo icons, the lock, the bin, the heart, the magnifier, the check. Null when none fits; the empty
     * state then draws the icon in an outlined circle.
     */
    fun forIcon(iconName: String): String? {
        val n = iconName.substringAfterLast('.').lowercase()
        return when {
            "lock" in n -> LOCK
            "delete" in n || "trash" in n || "restorefromtrash" in n -> TRASH
            "favorite" in n || "heart" in n -> HEART
            "search" in n -> SEARCH
            "check" in n || "done" in n || "taskalt" in n -> CHECK
            "photo" in n || "image" in n || "collections" in n || "insertphoto" in n -> PHOTO
            else -> null
        }
    }
}
