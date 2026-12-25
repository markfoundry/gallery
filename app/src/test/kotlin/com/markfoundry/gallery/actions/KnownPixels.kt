package com.markfoundry.gallery.actions

/**
 * A known 3 x 2 picture and what it looks like turned, written out by hand (not computed by the code under test), so a
 * test that rotates a file can state its expected pixels independently of how [HeifRotate] or [DecodeProbe] turn.
 *
 * The picture:      1 2 3
 *                   4 5 6
 * `irot` (ISO/IEC 23008-12) is the number of quarter turns anticlockwise a decoder applies, so [SHOWN] is what it shows.
 */
object KnownPixels {
    val SHOWN: Array<Array<IntArray>> = arrayOf(
        // irot 0
        arrayOf(intArrayOf(1, 2, 3), intArrayOf(4, 5, 6)),
        // irot 1: a quarter turn anticlockwise (the top right pixel, 3, goes to the top left)
        arrayOf(intArrayOf(3, 6), intArrayOf(2, 5), intArrayOf(1, 4)),
        // irot 2: upside down
        arrayOf(intArrayOf(6, 5, 4), intArrayOf(3, 2, 1)),
        // irot 3: three quarter turns anticlockwise, which is one to the right (the top left pixel, 1, goes to the top right)
        arrayOf(intArrayOf(4, 1), intArrayOf(5, 2), intArrayOf(6, 3)),
    )

    /** What [SHOWN] of each starting irot looks like after the viewer's "Rotate right" (a quarter turn clockwise), by hand. */
    val RIGHT_OF: Array<Array<IntArray>> = arrayOf(
        arrayOf(intArrayOf(4, 1), intArrayOf(5, 2), intArrayOf(6, 3)),
        arrayOf(intArrayOf(1, 2, 3), intArrayOf(4, 5, 6)),
        arrayOf(intArrayOf(3, 6), intArrayOf(2, 5), intArrayOf(1, 4)),
        arrayOf(intArrayOf(6, 5, 4), intArrayOf(3, 2, 1)),
    )

    /** The same after "Rotate left" (a quarter turn anticlockwise), by hand. */
    val LEFT_OF: Array<Array<IntArray>> = arrayOf(
        arrayOf(intArrayOf(3, 6), intArrayOf(2, 5), intArrayOf(1, 4)),
        arrayOf(intArrayOf(6, 5, 4), intArrayOf(3, 2, 1)),
        arrayOf(intArrayOf(4, 1), intArrayOf(5, 2), intArrayOf(6, 3)),
        arrayOf(intArrayOf(1, 2, 3), intArrayOf(4, 5, 6)),
    )

    /** The probe of [image] (rows of pixel values 1..6), at 40 grey levels a step. */
    fun probe(image: Array<IntArray>): DecodeProbe = DecodeProbe.of(image[0].size, image.size) { x, y -> image[y][x] * 40 }
}
