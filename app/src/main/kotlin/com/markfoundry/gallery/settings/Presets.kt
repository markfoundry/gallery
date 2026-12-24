package com.markfoundry.gallery.settings

/**
 * Looks: named starting points for the grid. Each one is sparse: it pins only the layout keys below and never
 * touches theme, viewer or privacy choices. All looks pin the same keys, so switching between them is lossless.
 * Classic pins the defaults, so a fresh install reads "Classic".
 */
object Presets {
    /** One pinned value. */
    class Pin<T>(val setting: Setting<T>, val value: T) {
        fun apply(s: AppSettings): AppSettings = setting.set(s, value)
        fun holds(s: AppSettings): Boolean = setting.get(s) == value
        fun restore(into: AppSettings, from: AppSettings): AppSettings = setting.copy(from, into)
    }

    class Preset(val look: Look, val title: String, val blurb: String, val pins: List<Pin<*>>) {
        val keys: Set<String> get() = pins.mapTo(LinkedHashSet()) { it.setting.key }

        /** The value this look pins for [setting], or what [s] has when the look leaves it alone. */
        @Suppress("UNCHECKED_CAST")
        fun <T> valueOf(setting: Setting<T>, s: AppSettings): T =
            (pins.firstOrNull { it.setting === setting } as Pin<T>?)?.value ?: setting.get(s)
    }

    private fun preset(
        look: Look, title: String, blurb: String,
        columns: Int, landscape: Int, spacing: Int, corner: Int, shape: TileShape, grouping: Granularity,
        videoBadge: Boolean, favoriteBadge: Boolean,
    ) = with(SettingsRegistry) {
        Preset(
            look, title, blurb,
            listOf(
                Pin(columnsPortrait, columns), Pin(columnsLandscape, landscape), Pin(this.spacing, spacing),
                Pin(tileCorner, corner), Pin(tileShape, shape), Pin(this.grouping, grouping),
                Pin(this.videoBadge, videoBadge), Pin(this.favoriteBadge, favoriteBadge),
            ),
        )
    }

    val all: List<Preset> = listOf(
        preset(Look.CLASSIC, "Classic", "Four across, monthly headers", 4, 6, 2, 6, TileShape.SQUARE, Granularity.MONTH, true, true),
        preset(Look.COMPACT, "Compact", "More photos on screen, tight squares", 6, 8, 1, 0, TileShape.SQUARE, Granularity.MONTH, true, false),
        preset(Look.MAGAZINE, "Magazine", "Big photos in their own shape, by day", 2, 4, 8, 20, TileShape.ORIGINAL, Granularity.DAY, true, true),
        preset(Look.MINIMAL, "Minimal", "Soft tiles, no badges, by year", 3, 5, 6, 16, TileShape.SQUARE, Granularity.YEAR, false, false),
    )

    fun of(look: Look): Preset? = all.firstOrNull { it.look == look }

    fun matches(s: AppSettings, look: Look): Boolean = of(look)?.pins?.all { it.holds(s) } == true

    /** Sets every pinned value and records the look. */
    fun apply(s: AppSettings, look: Look): AppSettings {
        val p = of(look) ?: return s.copy(look = Look.CUSTOM)
        return p.pins.fold(s) { acc, pin -> pin.apply(acc) }.copy(look = look)
    }

    /**
     * Undo of [apply]: puts back only what the look pinned, from [before]. Anything else changed since (in the
     * seconds the Undo is on screen) survives.
     */
    fun undo(current: AppSettings, before: AppSettings, look: Look): AppSettings {
        val p = of(look) ?: return current
        return normalize(p.pins.fold(current) { acc, pin -> pin.restore(acc, before) }.copy(look = before.look))
    }

    /** The look these values amount to: the recorded one if it still holds, else any that matches, else Custom. */
    fun detect(s: AppSettings): Look = when {
        s.look != Look.CUSTOM && matches(s, s.look) -> s.look
        else -> all.firstOrNull { matches(s, it.look) }?.look ?: Look.CUSTOM
    }

    /** Called on every change: a pinned value edited by hand turns the look into Custom. */
    fun normalize(s: AppSettings): AppSettings {
        val look = detect(s)
        return if (look == s.look) s else s.copy(look = look)
    }
}
