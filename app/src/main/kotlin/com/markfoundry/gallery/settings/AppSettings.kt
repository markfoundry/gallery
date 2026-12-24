package com.markfoundry.gallery.settings

import org.json.JSONObject

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class Granularity { DAY, MONTH, YEAR }

enum class TileShape { SQUARE, ORIGINAL }

enum class SortKey { TAKEN, ADDED, MODIFIED, NAME, SIZE }

enum class StartTab { PHOTOS, ALBUMS, SEARCH }

enum class ViewerBackground { BLACK, THEME }

enum class Look { CLASSIC, COMPACT, MAGAZINE, MINIMAL, CUSTOM }

/**
 * Every visual and behavioural choice lives here, with a default on each field.
 * Stored as one JSON file. [SCHEMA_VERSION] only goes up; [fromJson] reads old files and falls back to defaults.
 * To add a setting: add the field with a default, write it in [toJson], read it in [fromJson], add it to the test.
 */
data class AppSettings(
    // Appearance
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val amoled: Boolean = false,
    val dynamicColor: Boolean = true,
    val accent: Int = 0,
    val look: Look = Look.CLASSIC,
    val textScalePercent: Int = 100,
    // Grid
    val columnsPortrait: Int = 4,
    val columnsLandscape: Int = 6,
    val spacingDp: Int = 2,
    val tileCornerDp: Int = 6,
    val tileShape: TileShape = TileShape.SQUARE,
    val grouping: Granularity = Granularity.MONTH,
    val pinchToZoomColumns: Boolean = true,
    val showVideoBadge: Boolean = true,
    val showFavoriteBadge: Boolean = true,
    val hideScreenshots: Boolean = false,
    val sortKey: SortKey = SortKey.TAKEN,
    val sortDescending: Boolean = true,
    val startTab: StartTab = StartTab.PHOTOS,
    // Viewer
    val viewerBackground: ViewerBackground = ViewerBackground.BLACK,
    val tapToHideUi: Boolean = true,
    val swipeDownToClose: Boolean = true,
    val keepScreenOnInViewer: Boolean = false,
    val doubleTapZoomPercent: Int = 250,
    val videoAutoplay: Boolean = true,
    val videoLoop: Boolean = false,
    val videoMute: Boolean = false,
    // Delete, share, feel
    val trashRetentionDays: Int = 30,
    val confirmPermanentDelete: Boolean = true,
    val stripLocationOnShare: Boolean = true,
    val haptics: Boolean = true,
    /** True once the one-time offer for media management access has been answered (either way). */
    val manageMediaPrompted: Boolean = false,
) {
    fun toJson(): String = JSONObject()
        .put("schemaVersion", SCHEMA_VERSION)
        .put("themeMode", themeMode.name)
        .put("amoled", amoled)
        .put("dynamicColor", dynamicColor)
        .put("accent", accent)
        .put("look", look.name)
        .put("textScalePercent", textScalePercent)
        .put("columnsPortrait", columnsPortrait)
        .put("columnsLandscape", columnsLandscape)
        .put("spacingDp", spacingDp)
        .put("tileCornerDp", tileCornerDp)
        .put("tileShape", tileShape.name)
        .put("grouping", grouping.name)
        .put("pinchToZoomColumns", pinchToZoomColumns)
        .put("showVideoBadge", showVideoBadge)
        .put("showFavoriteBadge", showFavoriteBadge)
        .put("hideScreenshots", hideScreenshots)
        .put("sortKey", sortKey.name)
        .put("sortDescending", sortDescending)
        .put("startTab", startTab.name)
        .put("viewerBackground", viewerBackground.name)
        .put("tapToHideUi", tapToHideUi)
        .put("swipeDownToClose", swipeDownToClose)
        .put("keepScreenOnInViewer", keepScreenOnInViewer)
        .put("doubleTapZoomPercent", doubleTapZoomPercent)
        .put("videoAutoplay", videoAutoplay)
        .put("videoLoop", videoLoop)
        .put("videoMute", videoMute)
        .put("trashRetentionDays", trashRetentionDays)
        .put("confirmPermanentDelete", confirmPermanentDelete)
        .put("stripLocationOnShare", stripLocationOnShare)
        .put("haptics", haptics)
        .put("manageMediaPrompted", manageMediaPrompted)
        .toString()

    companion object {
        const val SCHEMA_VERSION = 2
        const val MIN_COLUMNS = 2
        const val MAX_COLUMNS = 8
        const val MIN_TEXT_SCALE = 80
        const val MAX_TEXT_SCALE = 150
        /** Accent presets in the theme; [accent] is an index into them. */
        const val ACCENT_COUNT = 8

        /** Never throws: a missing, old or corrupt file gives defaults for whatever cannot be read. */
        fun fromJson(text: String?): AppSettings {
            val d = AppSettings()
            val o = try {
                JSONObject(text ?: return d)
            } catch (_: Exception) {
                return d
            }
            return AppSettings(
                themeMode = enumOr(o.optString("themeMode"), d.themeMode),
                amoled = o.optBoolean("amoled", d.amoled),
                dynamicColor = o.optBoolean("dynamicColor", d.dynamicColor),
                accent = o.optInt("accent", d.accent).coerceIn(0, ACCENT_COUNT - 1),
                look = enumOr(o.optString("look"), d.look),
                textScalePercent = o.optInt("textScalePercent", d.textScalePercent).coerceIn(MIN_TEXT_SCALE, MAX_TEXT_SCALE),
                columnsPortrait = o.optInt("columnsPortrait", d.columnsPortrait).coerceIn(MIN_COLUMNS, MAX_COLUMNS),
                columnsLandscape = o.optInt("columnsLandscape", d.columnsLandscape).coerceIn(MIN_COLUMNS, MAX_COLUMNS),
                spacingDp = o.optInt("spacingDp", d.spacingDp).coerceIn(0, 8),
                tileCornerDp = o.optInt("tileCornerDp", d.tileCornerDp).coerceIn(0, 24),
                tileShape = enumOr(o.optString("tileShape"), d.tileShape),
                grouping = enumOr(o.optString("grouping"), d.grouping),
                pinchToZoomColumns = o.optBoolean("pinchToZoomColumns", d.pinchToZoomColumns),
                showVideoBadge = o.optBoolean("showVideoBadge", d.showVideoBadge),
                showFavoriteBadge = o.optBoolean("showFavoriteBadge", d.showFavoriteBadge),
                hideScreenshots = o.optBoolean("hideScreenshots", d.hideScreenshots),
                sortKey = enumOr(o.optString("sortKey"), d.sortKey),
                sortDescending = o.optBoolean("sortDescending", d.sortDescending),
                startTab = enumOr(o.optString("startTab"), d.startTab),
                viewerBackground = enumOr(o.optString("viewerBackground"), d.viewerBackground),
                tapToHideUi = o.optBoolean("tapToHideUi", d.tapToHideUi),
                swipeDownToClose = o.optBoolean("swipeDownToClose", d.swipeDownToClose),
                keepScreenOnInViewer = o.optBoolean("keepScreenOnInViewer", d.keepScreenOnInViewer),
                doubleTapZoomPercent = o.optInt("doubleTapZoomPercent", d.doubleTapZoomPercent).coerceIn(150, 500),
                videoAutoplay = o.optBoolean("videoAutoplay", d.videoAutoplay),
                videoLoop = o.optBoolean("videoLoop", d.videoLoop),
                videoMute = o.optBoolean("videoMute", d.videoMute),
                trashRetentionDays = o.optInt("trashRetentionDays", d.trashRetentionDays).coerceIn(1, 60),
                confirmPermanentDelete = o.optBoolean("confirmPermanentDelete", d.confirmPermanentDelete),
                stripLocationOnShare = o.optBoolean("stripLocationOnShare", d.stripLocationOnShare),
                haptics = o.optBoolean("haptics", d.haptics),
                manageMediaPrompted = o.optBoolean("manageMediaPrompted", d.manageMediaPrompted),
            )
        }

        private inline fun <reified E : Enum<E>> enumOr(name: String, fallback: E): E =
            enumValues<E>().firstOrNull { it.name == name } ?: fallback
    }
}
