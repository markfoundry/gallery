package com.markfoundry.gallery.edit

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Tone curves shared by the sliders and the filters. Inputs and outputs are 0..1 sRGB-encoded. */
object Tone {
    fun toLinear(v: Float): Float = if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()

    fun toSrgb(v: Float): Float = if (v <= 0.0031308f) v * 12.92f else (1.055 * v.toDouble().pow(1 / 2.4) - 0.055).toFloat()

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    /** [amount] -1..1: positive blends toward an S-curve, negative flattens toward mid grey. */
    fun contrast(v: Float, amount: Float): Float =
        if (amount >= 0) v + (v * v * (3 - 2 * v) - v) * amount
        else v + (0.5f + (v - 0.5f) * 0.5f - v) * -amount

    /** [amount] -1..1: positive lifts the bright half, negative pulls it down (recovers highlights). */
    fun highlights(v: Float, amount: Float): Float {
        val w = smooth(0.5f, 1f, v)
        return v + amount * 0.35f * w * (if (amount > 0) 1 - v else v)
    }

    /** [amount] -1..1: positive opens up the dark half, negative deepens it. */
    fun shadows(v: Float, amount: Float): Float {
        val w = 1 - smooth(0f, 0.5f, v)
        return v + amount * 0.35f * w * (if (amount > 0) 1 - v else v)
    }
}

/**
 * Every per-pixel colour step of an edit, built once per render: the tone and white-balance part is three
 * 256-entry tables, then saturation and vibrance, then the filter blended by its intensity. With nothing
 * to do, [isIdentity] is true and the renderer skips colour entirely, so "no edit" is bit-exact.
 */
class ColorPlan(adjust: Adjustments, filter: FilterChoice) {
    private val lutR = FloatArray(256)
    private val lutG = FloatArray(256)
    private val lutB = FloatArray(256)
    private val saturation = 1 + adjust[AdjustParam.SATURATION] / 100f
    private val vibrance = adjust[AdjustParam.VIBRANCE] / 100f
    private val spec: FilterSpec? = if (filter.isNone) null else Filters.byId(filter.id).takeIf { it.id != Filters.NONE }
    private val strength = filter.intensity / 100f
    private val tablesIdentity: Boolean

    val isIdentity: Boolean

    init {
        val ev = adjust[AdjustParam.EXPOSURE] / 100f * EV_RANGE
        val gain = 2f.pow(ev)
        val warmth = adjust[AdjustParam.WARMTH] / 100f
        val tint = adjust[AdjustParam.TINT] / 100f
        val gains = floatArrayOf(gain * (1 + 0.12f * warmth), gain * (1 - 0.1f * tint), gain * (1 - 0.12f * warmth))
        val contrast = adjust[AdjustParam.CONTRAST] / 100f
        val highlights = adjust[AdjustParam.HIGHLIGHTS] / 100f
        val shadows = adjust[AdjustParam.SHADOWS] / 100f
        tablesIdentity = ev == 0f && warmth == 0f && tint == 0f && contrast == 0f && highlights == 0f && shadows == 0f
        val luts = arrayOf(lutR, lutG, lutB)
        for (c in 0..2) for (i in 0..255) {
            var v = i / 255f
            if (!tablesIdentity) {
                if (gains[c] != 1f) v = Tone.toSrgb(Filters.clamp01(Tone.toLinear(v) * gains[c]))
                if (contrast != 0f) v = Tone.contrast(v, contrast)
                if (highlights != 0f) v = Tone.highlights(v, highlights)
                if (shadows != 0f) v = Tone.shadows(v, shadows)
            }
            luts[c][i] = Filters.clamp01(v)
        }
        isIdentity = tablesIdentity && saturation == 1f && vibrance == 0f && spec == null
    }

    private val rgb = FloatArray(3)
    private val before = FloatArray(3)

    /** Colours one opaque pixel. Not thread-safe (scratch arrays); one plan per rendering thread. */
    fun apply(p: Int): Int {
        if (isIdentity) return p
        var r = lutR[Pixels.r(p)]
        var g = lutG[Pixels.g(p)]
        var b = lutB[Pixels.b(p)]
        if (saturation != 1f || vibrance != 0f) {
            val l = Filters.luma(r, g, b)
            var k = saturation
            if (vibrance != 0f) {
                // Vibrance moves muted colours more than already saturated ones.
                val sat = maxOf(r, g, b) - minOf(r, g, b)
                k *= 1 + vibrance * (1 - sat)
            }
            r = Filters.clamp01(l + (r - l) * k)
            g = Filters.clamp01(l + (g - l) * k)
            b = Filters.clamp01(l + (b - l) * k)
        }
        if (spec != null) {
            rgb[0] = r; rgb[1] = g; rgb[2] = b
            before[0] = r; before[1] = g; before[2] = b
            Filters.apply(spec, rgb)
            r = before[0] + (rgb[0] - before[0]) * strength
            g = before[1] + (rgb[1] - before[1]) * strength
            b = before[2] + (rgb[2] - before[2]) * strength
        }
        return Pixels.rgb(Pixels.to8(r), Pixels.to8(g), Pixels.to8(b))
    }

    companion object {
        /** Brightness +-100 is +-1 stop. */
        const val EV_RANGE = 1f
    }
}

/** "Auto" (5.13): Brightness, Contrast, Highlights and Shadows from the luma histogram of the preview. */
object AutoAdjust {
    /** Luma histogram (256 bins) of [src], reading about [samples] pixels spread over the image. */
    fun histogram(src: Raster, samples: Int = 65_536): IntArray {
        val hist = IntArray(256)
        val step = maxOf(1, kotlin.math.sqrt(src.width.toDouble() * src.height / samples).toInt())
        var y = step / 2
        while (y < src.height) {
            var x = step / 2
            while (x < src.width) {
                hist[Pixels.clamp8(Pixels.luma(src.argb(x, y)).roundToInt())]++
                x += step
            }
            y += step
        }
        return hist
    }

    fun compute(hist: IntArray): Adjustments {
        require(hist.size == 256) { "AutoAdjust.compute: need 256 bins" }
        val total = hist.sum()
        if (total == 0) return Adjustments()
        var meanLinear = 0.0
        for (i in 0..255) meanLinear += hist[i] * Tone.toLinear(i / 255f).toDouble()
        meanLinear = (meanLinear / total).coerceAtLeast(1e-4)
        // Aim the mean at middle grey (18% linear), damped so Auto never swings hard.
        val ev = (ln(0.18 / meanLinear) / ln(2.0)) * 0.7
        val exposure = (ev / ColorPlan.EV_RANGE * 100).roundToInt().coerceIn(-60, 60)
        val spread = (percentile(hist, total, 0.98) - percentile(hist, total, 0.02)) / 255f
        val contrast = if (spread < 0.85f) ((0.85f - spread) * 120).roundToInt().coerceIn(0, 50) else 0
        val bright = (250..255).sumOf { hist[it] }.toFloat() / total
        val dark = (0..5).sumOf { hist[it] }.toFloat() / total
        val highlights = if (bright > 0.02f) -(minOf(1f, bright * 10) * 50).roundToInt() else 0
        val shadows = if (dark > 0.02f) (minOf(1f, dark * 10) * 50).roundToInt() else 0
        return Adjustments()
            .with(AdjustParam.EXPOSURE, exposure)
            .with(AdjustParam.CONTRAST, contrast)
            .with(AdjustParam.HIGHLIGHTS, highlights)
            .with(AdjustParam.SHADOWS, shadows)
    }

    private fun percentile(hist: IntArray, total: Int, p: Double): Int {
        val target = total * p
        var acc = 0
        for (i in 0..255) {
            acc += hist[i]
            if (acc >= target) return i
        }
        return 255
    }
}
