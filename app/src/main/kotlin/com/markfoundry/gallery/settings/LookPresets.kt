package com.markfoundry.gallery.settings

/**
 * Looks (design section 3, DESIGN-DOT 2.4): named patches over [AppSettings]. Choosing one writes every field of its
 * row in the table below. It never touches accent, theme mode, viewer or privacy choices; it does set the style
 * ([AppSettings.uiStyle]: Dot pins DOT, the others STANDARD). All looks pin the same keys, so switching between them is
 * lossless: Dot only ignores the accent, wallpaper colours, pure black and neutral backgrounds, it never writes them.
 * Classic pins the defaults, so a fresh install reads "Classic".
 *
 * Column counts are a zoom level ([zoomKeys]): a look sets them, but changing them (pinching the grid) keeps the look.
 * Any other pinned value edited turns the look into Custom, remembering the base in [AppSettings.lookBase]. A
 * Settings control that should turn even a column change into Custom calls [customized].
 */
object LookPresets {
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

    /** Pinned keys that do not decide which look the values amount to. */
    val zoomKeys: Set<String> = setOf("columnsPortrait", "columnsLandscape")

    /** One row of the design's Look table. */
    private class Row(
        val columns: Int, val landscape: Int, val gap: Int, val corner: Int, val edge: Int,
        val shape: TileShape, val grouping: Granularity,
        val header: HeaderStyle, val serif: Boolean, val sticky: Boolean, val lead: Boolean,
        val videoBadge: Boolean, val favoriteBadge: Boolean, val badge: BadgeStyle,
        val density: UiDensity, val bar: NavBarStyle, val labels: NavLabels, val hideBars: Boolean, val memories: Boolean,
        val style: UiStyle = UiStyle.STANDARD,
    )

    private fun preset(look: Look, title: String, blurb: String, r: Row) = with(SettingsRegistry) {
        Preset(
            look, title, blurb,
            listOf(
                Pin(columnsPortrait, r.columns), Pin(columnsLandscape, r.landscape), Pin(spacing, r.gap),
                Pin(tileCorner, r.corner), Pin(gridEdge, r.edge), Pin(tileShape, r.shape), Pin(grouping, r.grouping),
                Pin(headerStyle, r.header), Pin(headerSerif, r.serif), Pin(stickyHeaders, r.sticky), Pin(sectionLead, r.lead),
                Pin(videoBadge, r.videoBadge), Pin(favoriteBadge, r.favoriteBadge), Pin(badgeStyle, r.badge),
                Pin(density, r.density), Pin(navBarStyle, r.bar), Pin(navLabels, r.labels), Pin(hideBarsOnScroll, r.hideBars),
                Pin(memoriesStrip, r.memories), Pin(uiStyle, r.style),
            ),
        )
    }

    val all: List<Preset> = listOf(
        preset(
            Look.CLASSIC, "Classic", "Rounded tiles, floating bar",
            Row(
                4, 7, 3, 12, 4, TileShape.SQUARE, Granularity.DAY, HeaderStyle.STANDARD, false, true, false,
                true, true, BadgeStyle.PILL, UiDensity.COMFORTABLE, NavBarStyle.FLOATING, NavLabels.SELECTED, false, true,
            ),
        ),
        preset(
            Look.COMPACT, "Compact", "More per screen",
            Row(
                5, 8, 1, 0, 0, TileShape.SQUARE, Granularity.DAY, HeaderStyle.COMPACT, false, true, false,
                true, true, BadgeStyle.PLAIN, UiDensity.COMPACT, NavBarStyle.DOCKED, NavLabels.ALWAYS, false, false,
            ),
        ),
        preset(
            Look.MAGAZINE, "Magazine", "Large serif headers, a lead photo",
            Row(
                3, 5, 6, 20, 12, TileShape.TALL, Granularity.MONTH, HeaderStyle.LARGE, true, false, true,
                true, true, BadgeStyle.PILL, UiDensity.COMFORTABLE, NavBarStyle.FLOATING, NavLabels.SELECTED, false, true,
            ),
        ),
        preset(
            Look.MINIMAL, "Minimal", "Almost no chrome",
            Row(
                4, 7, 2, 2, 0, TileShape.SQUARE, Granularity.DAY, HeaderStyle.OVERLINE, false, false, false,
                false, false, BadgeStyle.PILL, UiDensity.COMFORTABLE, NavBarStyle.FLOATING, NavLabels.NEVER, true, false,
            ),
        ),
        // DESIGN-DOT 2.4. The memory strip works in Dot but the look starts without it (owner's answer to question 6).
        preset(
            Look.DOT, "Dot", "Black, white, one red. Dot-matrix dates",
            Row(
                4, 7, 2, 0, 0, TileShape.SQUARE, Granularity.DAY, HeaderStyle.DOT, false, true, false,
                true, true, BadgeStyle.PILL, UiDensity.COMFORTABLE, NavBarStyle.FLOATING, NavLabels.SELECTED, false, false,
                style = UiStyle.DOT,
            ),
        ),
    )

    fun of(look: Look): Preset? = all.firstOrNull { it.look == look }

    /** The design's contract (10.1): the patch that writes [look]'s row. */
    fun patch(look: Look): (AppSettings) -> AppSettings = { apply(it, look) }

    /** Every pinned value except the zoom keys holds. */
    fun matches(s: AppSettings, look: Look): Boolean =
        of(look)?.pins?.all { it.setting.key in zoomKeys || it.holds(s) } == true

    /** Every pinned value holds, columns included. */
    fun matchesExactly(s: AppSettings, look: Look): Boolean = of(look)?.pins?.all { it.holds(s) } == true

    /** Sets every pinned value and records the look. Custom has no values: it only marks [s] as customized. */
    fun apply(s: AppSettings, look: Look): AppSettings {
        val p = of(look) ?: return customized(s)
        return p.pins.fold(s) { acc, pin -> pin.apply(acc) }.copy(look = look, lookBase = look)
    }

    /** Marks [s] as Custom, keeping the base it came from. */
    fun customized(s: AppSettings): AppSettings =
        s.copy(look = Look.CUSTOM, lookBase = if (s.look != Look.CUSTOM) s.look else s.lookBase)

    /**
     * Undo of [apply]: puts back only what the look pinned, from [before]. Anything else changed since (in the
     * seconds the Undo is on screen) survives.
     */
    fun undo(current: AppSettings, before: AppSettings, look: Look): AppSettings {
        val p = of(look) ?: return current
        val restored = p.pins.fold(current) { acc, pin -> pin.restore(acc, before) }
        return normalize(restored.copy(look = before.look, lookBase = before.lookBase))
    }

    /**
     * The look these values amount to: the recorded one while its non-zoom values hold, else one whose every value
     * matches, else Custom.
     */
    fun detect(s: AppSettings): Look = when {
        s.look != Look.CUSTOM && matches(s, s.look) -> s.look
        else -> all.firstOrNull { matchesExactly(s, it.look) }?.look ?: Look.CUSTOM
    }

    /** Called on every change: a pinned value edited by hand turns the look into Custom; [AppSettings.lookBase] follows. */
    fun normalize(s: AppSettings): AppSettings {
        val look = detect(s)
        val base = when {
            look != Look.CUSTOM -> look
            s.look != Look.CUSTOM -> s.look
            else -> s.lookBase
        }
        return if (look == s.look && base == s.lookBase) s else s.copy(look = look, lookBase = base)
    }
}
