package com.markfoundry.gallery.settings

import org.json.JSONObject

/**
 * Reads files written before schema 3, which changed the Classic defaults and the accent list (design 2.2 and 3),
 * before schema 5, which turned wallpaper colours off by default, and before schema 6, which removed the Magazine look.
 *
 * Layout: a file whose grid values equal one of the four v2 looks exactly (keys it does not store count as the v2
 * defaults) gets the schema-3 version of that look. So an untouched install moves to the new Classic, and someone who
 * picked Magazine gets Classic, as Magazine is gone ([toV6]). Any other layout is the user's own: every value it stores
 * stays, the v2 defaults fill in what it does not store (so the grid looks as it did), and the look reads Custom. Fields
 * that did not exist before schema 3 start at their defaults either way.
 *
 * Accent: v2 recorded a picked accent only together with wallpaper colours off (the picker turns them off). So accent
 * 0 (Blue, the old default) with wallpaper colours still on was never chosen and becomes Persimmon; Blue with
 * wallpaper colours off stays Blue. The accents v2 had beyond the first five keep their colour family: Forest becomes
 * Verdigris, Coral becomes Persimmon, Graphite keeps its name at its new index.
 *
 * Wallpaper colours: schema 5 made them off by default, so the app opens in Persimmon ([toV5]).
 */
internal object SettingsMigration {
    /** The grid values a v2 look wrote. A frozen copy of the v2 table: never edit. */
    private data class V2Layout(
        val columnsPortrait: Int, val columnsLandscape: Int, val spacingDp: Int, val tileCornerDp: Int,
        val tileShape: TileShape, val grouping: Granularity, val showVideoBadge: Boolean, val showFavoriteBadge: Boolean,
    )

    private val v2Classic = V2Layout(4, 6, 2, 6, TileShape.SQUARE, Granularity.MONTH, true, true)

    /** Each v2 layout and the look it reads as now. The third row is v2 Magazine, which no longer exists: it reads as Classic. */
    private val v2Looks = listOf(
        v2Classic to Look.CLASSIC,
        V2Layout(6, 8, 1, 0, TileShape.SQUARE, Granularity.MONTH, true, false) to Look.COMPACT,
        V2Layout(2, 4, 8, 20, TileShape.ORIGINAL, Granularity.DAY, true, true) to Look.CLASSIC,
        V2Layout(3, 5, 6, 16, TileShape.SQUARE, Granularity.YEAR, false, false) to Look.MINIMAL,
    )

    /** The stored name of the look schema 6 removed. */
    const val RETIRED_LOOK = "MAGAZINE"

    /** v2 accent index to schema-3 index; 0 to 4 keep their meaning. */
    private val accents = mapOf(5 to 1, 6 to 5, 7 to 6)

    /** [read] is [o] already parsed with schema-3 defaults for missing keys. */
    fun toV3(read: AppSettings, o: JSONObject): AppSettings {
        val d = v2Classic
        val stored = V2Layout(
            columnsPortrait = if (o.has("columnsPortrait")) read.columnsPortrait else d.columnsPortrait,
            columnsLandscape = if (o.has("columnsLandscape")) read.columnsLandscape else d.columnsLandscape,
            spacingDp = if (o.has("spacingDp")) read.spacingDp else d.spacingDp,
            tileCornerDp = if (o.has("tileCornerDp")) read.tileCornerDp else d.tileCornerDp,
            tileShape = AppSettings.enumOr(o.optString("tileShape"), d.tileShape),
            grouping = AppSettings.enumOr(o.optString("grouping"), d.grouping),
            showVideoBadge = o.optBoolean("showVideoBadge", d.showVideoBadge),
            showFavoriteBadge = o.optBoolean("showFavoriteBadge", d.showFavoriteBadge),
        )
        val look = v2Looks.firstOrNull { it.first == stored }?.second
        val layout = if (look != null) {
            LookPresets.apply(read, look)
        } else {
            read.copy(
                columnsPortrait = stored.columnsPortrait, columnsLandscape = stored.columnsLandscape,
                spacingDp = stored.spacingDp, tileCornerDp = stored.tileCornerDp, tileShape = stored.tileShape,
                grouping = stored.grouping, showVideoBadge = stored.showVideoBadge, showFavoriteBadge = stored.showFavoriteBadge,
                look = Look.CUSTOM,
            )
        }
        return layout.copy(accent = accent(o))
    }

    /**
     * Schema 5 (owner decision, 28 Dec): the app opens in its own accent, Persimmon, so wallpaper colours are off by
     * default. A file written before it holds `dynamicColor` with every other key, and `true` there is mostly the old
     * default, not a choice, so it reads as off. The store does not write when it loads, so this runs on every start
     * until the first change saves the file, which then carries schema 5. A file at schema 5 is never touched, which
     * lets a later deliberate "on" stay. A file without the key reads the new default. [read] has gone through [toV3] when it was
     * older than 3 (that step reads a missing key as the v2 default, on, to tell a never-picked Blue from a chosen one).
     * Anyone who wants the wallpaper's colours turns them back on in Settings > Theme and colour.
     */
    fun toV5(read: AppSettings): AppSettings = if (read.dynamicColor) read.copy(dynamicColor = false) else read

    /**
     * Schema 6 (owner request, 29 Dec) removed the Magazine look. A schema 3 to 5 file whose look is Magazine gets the
     * default look, Classic: Classic's layout values replace the Magazine ones (the grid, headers, badges and bar),
     * and every other setting stays (theme, accent, viewer, privacy). A file that had made Magazine Custom keeps its
     * own values; only the look it was based on, which is not a setting, reads Classic. [read] has an unknown look name
     * as Classic already, so this is the one place that tells a Magazine file from a Classic one. A file at schema 6 is
     * never touched, so a name that is unknown there reads as Classic with the values it stores. The store does not
     * write when it loads, so this runs on every start until the first change saves the file at schema 6.
     */
    fun toV6(read: AppSettings, o: JSONObject): AppSettings =
        if (o.optString("look") == RETIRED_LOOK) LookPresets.apply(read, Look.CLASSIC) else read

    /**
     * [AppSettings.videoAutoplayMode], from its own key, else from the two switches it replaced (12-25, the owner:
     * "auto play videos but at silent"). `videoAutoplay` off stays OFF; anything else is MUTED. `videoMute` is not
     * read: every saved file holds its old default (sound on), which cannot be told apart from a choice. An unknown
     * value falls back the same way.
     */
    fun autoplayMode(o: JSONObject): VideoAutoplay = AppSettings.enumOr(
        o.optString("videoAutoplayMode"),
        if (o.optBoolean("videoAutoplay", true)) VideoAutoplay.MUTED else VideoAutoplay.OFF,
    )

    private fun accent(o: JSONObject): Int {
        val raw = o.optInt("accent", 0)
        val next = if (raw == 0 && o.optBoolean("dynamicColor", true)) AppSettings.DEFAULT_ACCENT else accents[raw] ?: raw
        return next.coerceIn(0, AppSettings.ACCENT_COUNT - 1)
    }
}
