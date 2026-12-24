package com.markfoundry.gallery.edit

/**
 * A filter as a few plain colour moves, applied in this order: channel gains, mono or saturation,
 * contrast, split toning (tints added to shadows and highlights), then black lift and white level.
 * Everything is 0..1 sRGB-encoded floats, so preview and export run the same arithmetic.
 */
data class FilterSpec(
    val id: String,
    val name: String,
    val gains: Triple<Float, Float, Float> = Triple(1f, 1f, 1f),
    val mono: Boolean = false,
    val saturation: Float = 1f,
    /** -1..1, the same curve as the Contrast slider. */
    val contrast: Float = 0f,
    val shadowTint: Triple<Float, Float, Float> = ZERO,
    val highlightTint: Triple<Float, Float, Float> = ZERO,
    /** Raises black to this level (0..1). */
    val lift: Float = 0f,
    /** Where white ends up (0..1). */
    val white: Float = 1f,
) {
    private companion object {
        val ZERO = Triple(0f, 0f, 0f)
    }
}

/** The editor's filters (5.14). "Filters" in the UI; "Look" only ever means the app's look. */
object Filters {
    const val NONE = "none"

    /** The design's ten (None first), then two more to make the twelve the brief asks for. */
    val all: List<FilterSpec> = listOf(
        FilterSpec(NONE, "None"),
        FilterSpec("vivid", "Vivid", saturation = 1.35f, contrast = 0.25f),
        FilterSpec("warm", "Warm", gains = Triple(1.08f, 1.02f, 0.86f), saturation = 1.05f),
        FilterSpec("cool", "Cool", gains = Triple(0.9f, 1.0f, 1.1f)),
        FilterSpec("fade", "Fade", saturation = 0.8f, contrast = -0.2f, lift = 0.12f, white = 0.94f),
        FilterSpec(
            "film", "Film", saturation = 0.9f, contrast = 0.2f, lift = 0.04f,
            shadowTint = Triple(0f, 0.04f, 0.06f), highlightTint = Triple(0.06f, 0.03f, 0f),
        ),
        FilterSpec("mono", "Mono", mono = true, contrast = 0.05f),
        FilterSpec("noir", "Noir", mono = true, contrast = 0.65f),
        FilterSpec("sepia", "Sepia", mono = true, gains = Triple(1.08f, 0.94f, 0.76f), lift = 0.03f),
        FilterSpec(
            "dusk", "Dusk", saturation = 1.1f, contrast = 0.1f,
            shadowTint = Triple(0.06f, 0f, 0.1f), highlightTint = Triple(0.1f, 0.04f, -0.02f),
        ),
        FilterSpec("chrome", "Chrome", gains = Triple(0.98f, 1f, 1.04f), saturation = 1.15f, contrast = 0.3f),
        FilterSpec(
            "vintage", "Vintage", gains = Triple(1.05f, 1.02f, 0.85f), saturation = 0.75f, lift = 0.08f, white = 0.96f,
            highlightTint = Triple(0.04f, 0.04f, 0f),
        ),
    )

    fun byId(id: String): FilterSpec = all.firstOrNull { it.id == id } ?: all.first()

    /** Filters [rgb] (three 0..1 floats, changed in place). */
    fun apply(spec: FilterSpec, rgb: FloatArray) {
        var r = rgb[0] * spec.gains.first
        var g = rgb[1] * spec.gains.second
        var b = rgb[2] * spec.gains.third
        if (spec.mono) {
            val l = luma(r, g, b)
            r = l; g = l; b = l
        } else if (spec.saturation != 1f) {
            val l = luma(r, g, b)
            r = l + (r - l) * spec.saturation
            g = l + (g - l) * spec.saturation
            b = l + (b - l) * spec.saturation
        }
        if (spec.contrast != 0f) {
            r = Tone.contrast(clamp01(r), spec.contrast)
            g = Tone.contrast(clamp01(g), spec.contrast)
            b = Tone.contrast(clamp01(b), spec.contrast)
        }
        val l = clamp01(luma(r, g, b))
        r += spec.shadowTint.first * (1 - l) + spec.highlightTint.first * l
        g += spec.shadowTint.second * (1 - l) + spec.highlightTint.second * l
        b += spec.shadowTint.third * (1 - l) + spec.highlightTint.third * l
        val span = spec.white - spec.lift
        rgb[0] = spec.lift + clamp01(r) * span
        rgb[1] = spec.lift + clamp01(g) * span
        rgb[2] = spec.lift + clamp01(b) * span
    }

    internal fun luma(r: Float, g: Float, b: Float) = 0.2126f * r + 0.7152f * g + 0.0722f * b

    internal fun clamp01(v: Float) = if (v < 0f) 0f else if (v > 1f) 1f else v
}
