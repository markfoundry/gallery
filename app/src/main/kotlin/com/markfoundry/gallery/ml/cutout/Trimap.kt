package com.markfoundry.gallery.ml.cutout

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Which parts of a matte are certain and which are left for the edge refinement to decide. Sure foreground is the matte at
 * 0.95 or more, sure background the matte at 0.05 or less, each shrunk by half the band so the unknown band straddles the
 * edge; the band is about 1.5% of the picture's long side wide.
 */
object Trimap {
    const val BACKGROUND: Byte = 0
    const val UNKNOWN: Byte = 1
    const val FOREGROUND: Byte = 2

    /** The matte at or above this is certainly the subject (before shrinking). The owner's 0.95. */
    const val SURE_FOREGROUND = 0.95f

    /** [SURE_FOREGROUND] as a byte of alpha: 243. A pixel at this alpha or more starts the sure foreground (before shrinking). */
    val SURE_FOREGROUND_BYTE: Int = Math.ceil(SURE_FOREGROUND * 255.0).toInt()

    /** The matte at or below this is certainly not the subject (before shrinking). The owner's 0.05. */
    const val SURE_BACKGROUND = 0.05f

    /** The unknown band's width as a share of the long side: the owner's 1.5%. */
    const val BAND_SHARE = 0.015f

    /** How far each sure region is pulled back from where it starts: half the band, at least 1 px. */
    fun radius(w: Int, h: Int): Int = max(1, (max(w, h) * BAND_SHARE / 2f).roundToInt())

    /** The trimap of [alpha] (0 to 255, [w] x [h]): [BACKGROUND], [UNKNOWN] or [FOREGROUND] per pixel. */
    fun build(alpha: ByteArray, w: Int, h: Int, radius: Int = radius(w, h), cancelled: () -> Boolean = Matte.NEVER): ByteArray {
        val fgFrom = SURE_FOREGROUND_BYTE
        val bgUpTo = Math.floor(SURE_BACKGROUND * 255.0).toInt() // 12
        val fg = BooleanArray(alpha.size) { (alpha[it].toInt() and 0xFF) >= fgFrom }
        val bg = BooleanArray(alpha.size) { (alpha[it].toInt() and 0xFF) <= bgUpTo }
        val sureFg = Morphology.erode(fg, w, h, radius, cancelled)
        val sureBg = Morphology.erode(bg, w, h, radius, cancelled)
        return ByteArray(alpha.size) { if (sureFg[it]) FOREGROUND else if (sureBg[it]) BACKGROUND else UNKNOWN }
    }
}

/** The contrast curve after the guided filter: a smoothstep between two levels, so edges are crisp but still anti-aliased. */
object EdgeCurve {
    /** Below this the filtered matte is background: taste (the owner's "about 0.3"). */
    const val LOW = 0.3f

    /** Above this it is foreground: taste (the owner's "about 0.7"). */
    const val HIGH = 0.7f

    fun apply(v: Float): Float {
        val t = ((v - LOW) / (HIGH - LOW)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
