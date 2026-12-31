package com.markfoundry.gallery.settings

import org.json.JSONObject

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class Granularity { DAY, MONTH, YEAR }

/** SQUARE and TALL (3:4) crop to fill; ORIGINAL fits each photo inside its cell. Stored by name, so order is free. */
enum class TileShape { SQUARE, ORIGINAL, TALL }

enum class SortKey { TAKEN, ADDED, MODIFIED, NAME, SIZE }

/** `ALBUMS` is the Utilities tab, once called Library (the stored name stays for old files). */
enum class StartTab { PHOTOS, ALBUMS, SEARCH }

/** The three tabs' names, as the bar, the rail, their titles and Settings > Open on say them (layout A). */
object TabNames {
    const val PHOTOS = "Photos"
    const val UTILITIES = "Utilities"
    const val SEARCH = "Search"
}

enum class ViewerBackground { BLACK, THEME }

/**
 * Stored by name, so DOT before CUSTOM is safe for old files. A name that is not here (Magazine, removed in schema 6,
 * or anything unknown) reads as the default look, Classic.
 */
enum class Look { CLASSIC, COMPACT, MINIMAL, DOT, CUSTOM }

/** Section header styles of design section 3; DOT is the dot-matrix date of the Dot look (DESIGN-DOT 4). */
enum class HeaderStyle { STANDARD, COMPACT, LARGE, OVERLINE, DOT }

/**
 * The palette, type, shape and motion language (DESIGN-DOT 1). STANDARD follows the accent and wallpaper colours; DOT
 * is black, white and one signal red, with dot-matrix display type, round controls and stepped motion.
 */
enum class UiStyle { STANDARD, DOT }

/** Tile badges: a dark capsule, or a bare glyph with a shadow. */
enum class BadgeStyle { PILL, PLAIN }

/** COMPACT tightens type, list rows, top bars and chips (design 2.4). Touch targets stay 48 dp. */
enum class UiDensity { COMFORTABLE, COMPACT }

enum class NavBarStyle { FLOATING, DOCKED }

enum class NavLabels { ALWAYS, SELECTED, NEVER }

/** SYSTEM follows the phone's "Remove animations"; REDUCED forces it; FULL ignores it for the app's own motion. */
enum class MotionPref { SYSTEM, FULL, REDUCED }

/**
 * Which way the photo grids run. TOP_DOWN is Android's: the list starts at the top (newest first by default) and
 * scrolling down goes back in time. BOTTOM_UP is iOS Photos': the list starts at the bottom, where the grid opens and
 * stays, and scrolling up goes back in time. Either way a section reads left to right, top to bottom.
 */
enum class GridDirection { TOP_DOWN, BOTTOM_UP }

/**
 * What Save does in the editor (owner request 12-25): ASK shows the choice with "Save as copy" picked, COPY and REPLACE
 * skip it ("Always do this"). A photo that cannot be replaced is always saved as a copy. Date changes start on the
 * matching choice: In Photos only, Save a copy with this date, Write to the file.
 */
enum class SaveEditMode { ASK, COPY, REPLACE }

/**
 * Whether a video starts by itself when its page settles in the viewer. MUTED (the default) plays without sound and
 * takes no audio focus, so music from another app keeps playing. Stored by name.
 */
enum class VideoAutoplay { OFF, MUTED, WITH_SOUND }

/**
 * Which launcher icon the app shows (docs/ICON.md, "Light and dark"). DARK is the icon the app has always had and the default: nothing
 * is switched. LIGHT is its light sibling. SYSTEM follows the phone's theme (not the app's Theme setting): see [com.markfoundry.gallery.icon.AppIconPolicy].
 * Stored by name.
 */
enum class AppIconChoice { DARK, LIGHT, SYSTEM }

/**
 * Every visual and behavioural choice lives here, with a default on each field.
 * Stored as one JSON file. [SCHEMA_VERSION] only goes up; [fromJson] reads old files (see [SettingsMigration])
 * and falls back to defaults. To add a setting: add the field with a default, write it in [toJson], read it in
 * [fromJson], give it a [SettingsRegistry] entry (or list it in [SettingsRegistry.internalKeys]), add it to the test.
 * The grid fields' defaults are the Classic look (design section 3); [LookPresets] checks that.
 */
data class AppSettings(
    // Appearance
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val amoled: Boolean = false,
    /** Android 12 and later: the wallpaper's colours instead of [accent]. Off by default, so the app opens in its own Persimmon (schema 5). */
    val dynamicColor: Boolean = false,
    val accent: Int = DEFAULT_ACCENT,
    val look: Look = Look.CLASSIC,
    val textScalePercent: Int = 100,
    // Grid
    val columnsPortrait: Int = 4,
    val columnsLandscape: Int = 7,
    val spacingDp: Int = 3,
    val tileCornerDp: Int = 12,
    val tileShape: TileShape = TileShape.SQUARE,
    val grouping: Granularity = Granularity.DAY,
    val pinchToZoomColumns: Boolean = true,
    val showVideoBadge: Boolean = true,
    val showFavoriteBadge: Boolean = true,
    val hideScreenshots: Boolean = false,
    /** A small mark on the tiles of photos and videos that are backed up to the cloud as they are now (docs/CLOUD_GRID.md). */
    val showBackupMarks: Boolean = true,
    val sortKey: SortKey = SortKey.TAKEN,
    val sortDescending: Boolean = true,
    val startTab: StartTab = StartTab.PHOTOS,
    // Viewer
    val viewerBackground: ViewerBackground = ViewerBackground.BLACK,
    val tapToHideUi: Boolean = true,
    val swipeDownToClose: Boolean = true,
    val keepScreenOnInViewer: Boolean = false,
    val doubleTapZoomPercent: Int = 250,
    /** Legacy: replaced by [videoAutoplayMode]. Still read and written (older versions and backups use it); no row. */
    val videoAutoplay: Boolean = true,
    val videoLoop: Boolean = false,
    /** Legacy: replaced by [videoAutoplayMode]. Still read and written (older versions and backups use it); no row. */
    val videoMute: Boolean = false,
    // Delete, share, feel
    val trashRetentionDays: Int = 30,
    val confirmPermanentDelete: Boolean = true,
    val stripLocationOnShare: Boolean = true,
    val haptics: Boolean = true,
    /** True once the one-time offer for media management access has been answered (either way). */
    val manageMediaPrompted: Boolean = false,
    // Schema 3: the rest of the Look table (design section 3)
    val gridEdgeDp: Int = 4,
    val headerStyle: HeaderStyle = HeaderStyle.STANDARD,
    val headerSerif: Boolean = false,
    val stickyHeaders: Boolean = true,
    val badgeStyle: BadgeStyle = BadgeStyle.PILL,
    val density: UiDensity = UiDensity.COMFORTABLE,
    val navBarStyle: NavBarStyle = NavBarStyle.FLOATING,
    val navLabels: NavLabels = NavLabels.SELECTED,
    val hideBarsOnScroll: Boolean = false,
    val showMemoriesStrip: Boolean = true,
    /** The last named look; "Custom (based on Classic)" reads it. Kept up to date by [LookPresets.normalize]. */
    val lookBase: Look = Look.CLASSIC,
    // Schema 3: other new fields
    val neutralSurfaces: Boolean = true,
    val motion: MotionPref = MotionPref.SYSTEM,
    val fastScroller: Boolean = true,
    val dragSelect: Boolean = true,
    val autoGroupingOnZoom: Boolean = true,
    val settingsAdvanced: Boolean = false,
    val viewerInfoOnSwipeUp: Boolean = true,
    val motionPhotoAutoplay: Boolean = false,
    val saveRecentSearches: Boolean = true,
    val peopleEnabled: Boolean = false,
    /** 0 locks as soon as the app leaves the screen; else one of [VAULT_LOCK_CHOICES] seconds. */
    val vaultLockAfterSec: Int = 0,
    val vaultBiometric: Boolean = true,
    /** True once the welcome screen has been shown. */
    val onboardingDone: Boolean = false,
    // Added after schema 3 without a version bump: additive, and a file without the key reads the default.
    val gridDirection: GridDirection = GridDirection.TOP_DOWN,
    // Schema 4
    /** Palette, type, shape, motion and dot parts. Pinned by every look; editing it by hand makes the look Custom. */
    val uiStyle: UiStyle = UiStyle.STANDARD,
    // Added after schema 4 without a version bump: additive, and a file without the key reads the default.
    val saveEditMode: SaveEditMode = SaveEditMode.ASK,
    // Smart search (owner request 12-25), additive like saveEditMode. Off until the user turns it on; indexing waits for
    // the charger by default (the first scan is long) and keeps up with new photos once it is on.
    val smartSearchEnabled: Boolean = false,
    val smartSearchCharging: Boolean = true,
    val smartSearchAuto: Boolean = true,
    // Added after schema 4 without a version bump: additive. A file without videoAutoplayMode is read from the legacy
    // keys ([SettingsMigration.autoplayMode]); one without previewStrip reads the default.
    val videoAutoplayMode: VideoAutoplay = VideoAutoplay.MUTED,
    /** The row of thumbnails in the viewer, above the toolbar. */
    val previewStrip: Boolean = true,
    // Private blur (statsblur, 12-25), additive. The blurred folders themselves are in private_folders.json.
    /** Recent apps shows a blank card for Photos (FLAG_SECURE; screenshots and screen recording are blocked too). */
    val hideRecentsPreview: Boolean = false,
    /** The viewer shows a photo of a blurred folder blurred until it is tapped. */
    val blurInViewer: Boolean = false,
    // Live Text (text in photos), additive and on by default: reading a photo you view costs a second of the processor, and
    // the index of all photos is built only while charging.
    val liveTextEnabled: Boolean = true,
    val liveTextIndex: Boolean = true,
    val liveTextCharging: Boolean = true,
    // App icon (26 Dec), additive. DARK is the icon that ships; the other two switch the launcher entry (icon/AppIconSwitcher).
    val appIcon: AppIconChoice = AppIconChoice.DARK,
    // The log file (12-29), additive and on by default: counts and reasons only, on this phone, the last two megabytes (log/LogFile).
    val keepLogFile: Boolean = true,
    // First-run setup (setupdl, 26 Dec), additive bookkeeping like onboardingDone: kept out of settings backups, kept by
    // "Reset all settings" (SettingsRegistry.internalKeys, SettingsBackup.keepBookkeeping).
    /** The "one download for the smart features" step was answered (Download or Not now), or had nothing to ask. Never shown again. */
    val smartFeaturesAsked: Boolean = false,
    /** The "Take the tour" card on the first Photos grid was closed. */
    val tourOfferDismissed: Boolean = false,
    /** The tour was finished or skipped once. */
    val tourSeen: Boolean = false,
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
        .put("showBackupMarks", showBackupMarks)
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
        .put("gridEdgeDp", gridEdgeDp)
        .put("headerStyle", headerStyle.name)
        .put("headerSerif", headerSerif)
        .put("stickyHeaders", stickyHeaders)
        .put("badgeStyle", badgeStyle.name)
        .put("density", density.name)
        .put("navBarStyle", navBarStyle.name)
        .put("navLabels", navLabels.name)
        .put("hideBarsOnScroll", hideBarsOnScroll)
        .put("showMemoriesStrip", showMemoriesStrip)
        .put("lookBase", lookBase.name)
        .put("neutralSurfaces", neutralSurfaces)
        .put("motion", motion.name)
        .put("fastScroller", fastScroller)
        .put("dragSelect", dragSelect)
        .put("autoGroupingOnZoom", autoGroupingOnZoom)
        .put("settingsAdvanced", settingsAdvanced)
        .put("viewerInfoOnSwipeUp", viewerInfoOnSwipeUp)
        .put("motionPhotoAutoplay", motionPhotoAutoplay)
        .put("saveRecentSearches", saveRecentSearches)
        .put("peopleEnabled", peopleEnabled)
        .put("vaultLockAfterSec", vaultLockAfterSec)
        .put("vaultBiometric", vaultBiometric)
        .put("onboardingDone", onboardingDone)
        .put("gridDirection", gridDirection.name)
        .put("uiStyle", uiStyle.name)
        .put("saveEditMode", saveEditMode.name)
        .put("smartSearchEnabled", smartSearchEnabled)
        .put("smartSearchCharging", smartSearchCharging)
        .put("smartSearchAuto", smartSearchAuto)
        .put("videoAutoplayMode", videoAutoplayMode.name)
        .put("previewStrip", previewStrip)
        .put("hideRecentsPreview", hideRecentsPreview)
        .put("blurInViewer", blurInViewer)
        .put("liveTextEnabled", liveTextEnabled)
        .put("liveTextIndex", liveTextIndex)
        .put("liveTextCharging", liveTextCharging)
        .put("appIcon", appIcon.name)
        .put("keepLogFile", keepLogFile)
        .put("smartFeaturesAsked", smartFeaturesAsked)
        .put("tourOfferDismissed", tourOfferDismissed)
        .put("tourSeen", tourSeen)
        .toString()

    companion object {
        const val SCHEMA_VERSION = 6
        const val MIN_COLUMNS = 2
        /** Portrait columns go up to here; landscape and wide windows to [MAX_COLUMNS_LANDSCAPE]. */
        const val MAX_COLUMNS = 8
        const val MAX_COLUMNS_LANDSCAPE = 12
        const val MIN_TEXT_SCALE = 80
        const val MAX_TEXT_SCALE = 150
        /** Accent presets in the theme; [accent] is an index into them. */
        const val ACCENT_COUNT = 7
        /** Persimmon. */
        const val DEFAULT_ACCENT = 5
        const val MAX_GRID_EDGE = 16
        val VAULT_LOCK_CHOICES = listOf(0, 30, 60, 300)

        /**
         * Never throws: a missing, old or corrupt file gives defaults for whatever cannot be read. A file without a
         * schemaVersion is read as the current version (every file the app wrote has one). Older versions go through
         * [SettingsMigration].
         */
        fun fromJson(text: String?): AppSettings {
            val d = AppSettings()
            val o = try {
                JSONObject(text ?: return d)
            } catch (_: Exception) {
                return d
            }
            val read = read(o, d)
            val version = o.optInt("schemaVersion", SCHEMA_VERSION)
            // v4 added uiStyle, Look.DOT and HeaderStyle.DOT: defaults only. A v3 file has no uiStyle and reads STANDARD,
            // the value every v3 look pins, so its look stays what it was.
            val v3 = if (version < 3) SettingsMigration.toV3(read, o) else read
            // v5 turned wallpaper colours off by default; a file written before it is moved once ([SettingsMigration.toV5]).
            val v5 = if (version < 5) SettingsMigration.toV5(v3) else v3
            // v6 removed the Magazine look: a v3 to v5 file that names it gets Classic ([SettingsMigration.toV6]). Older
            // files are read by their layout in toV3, which already maps the v2 Magazine layout to Classic.
            return if (version in 3..5) SettingsMigration.toV6(v5, o) else v5
        }

        private fun read(o: JSONObject, d: AppSettings) = AppSettings(
            themeMode = enumOr(o.optString("themeMode"), d.themeMode),
            amoled = o.optBoolean("amoled", d.amoled),
            dynamicColor = o.optBoolean("dynamicColor", d.dynamicColor),
            accent = o.optInt("accent", d.accent).coerceIn(0, ACCENT_COUNT - 1),
            look = enumOr(o.optString("look"), d.look),
            textScalePercent = o.optInt("textScalePercent", d.textScalePercent).coerceIn(MIN_TEXT_SCALE, MAX_TEXT_SCALE),
            columnsPortrait = o.optInt("columnsPortrait", d.columnsPortrait).coerceIn(MIN_COLUMNS, MAX_COLUMNS),
            columnsLandscape = o.optInt("columnsLandscape", d.columnsLandscape).coerceIn(MIN_COLUMNS, MAX_COLUMNS_LANDSCAPE),
            spacingDp = o.optInt("spacingDp", d.spacingDp).coerceIn(0, 8),
            tileCornerDp = o.optInt("tileCornerDp", d.tileCornerDp).coerceIn(0, 24),
            tileShape = enumOr(o.optString("tileShape"), d.tileShape),
            grouping = enumOr(o.optString("grouping"), d.grouping),
            pinchToZoomColumns = o.optBoolean("pinchToZoomColumns", d.pinchToZoomColumns),
            showVideoBadge = o.optBoolean("showVideoBadge", d.showVideoBadge),
            showFavoriteBadge = o.optBoolean("showFavoriteBadge", d.showFavoriteBadge),
            hideScreenshots = o.optBoolean("hideScreenshots", d.hideScreenshots),
            showBackupMarks = o.optBoolean("showBackupMarks", d.showBackupMarks),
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
            gridEdgeDp = o.optInt("gridEdgeDp", d.gridEdgeDp).coerceIn(0, MAX_GRID_EDGE),
            headerStyle = enumOr(o.optString("headerStyle"), d.headerStyle),
            headerSerif = o.optBoolean("headerSerif", d.headerSerif),
            stickyHeaders = o.optBoolean("stickyHeaders", d.stickyHeaders),
            badgeStyle = enumOr(o.optString("badgeStyle"), d.badgeStyle),
            density = enumOr(o.optString("density"), d.density),
            navBarStyle = enumOr(o.optString("navBarStyle"), d.navBarStyle),
            navLabels = enumOr(o.optString("navLabels"), d.navLabels),
            hideBarsOnScroll = o.optBoolean("hideBarsOnScroll", d.hideBarsOnScroll),
            showMemoriesStrip = o.optBoolean("showMemoriesStrip", d.showMemoriesStrip),
            lookBase = enumOr(o.optString("lookBase"), d.lookBase).takeIf { it != Look.CUSTOM } ?: d.lookBase,
            neutralSurfaces = o.optBoolean("neutralSurfaces", d.neutralSurfaces),
            motion = enumOr(o.optString("motion"), d.motion),
            fastScroller = o.optBoolean("fastScroller", d.fastScroller),
            dragSelect = o.optBoolean("dragSelect", d.dragSelect),
            autoGroupingOnZoom = o.optBoolean("autoGroupingOnZoom", d.autoGroupingOnZoom),
            settingsAdvanced = o.optBoolean("settingsAdvanced", d.settingsAdvanced),
            viewerInfoOnSwipeUp = o.optBoolean("viewerInfoOnSwipeUp", d.viewerInfoOnSwipeUp),
            motionPhotoAutoplay = o.optBoolean("motionPhotoAutoplay", d.motionPhotoAutoplay),
            saveRecentSearches = o.optBoolean("saveRecentSearches", d.saveRecentSearches),
            peopleEnabled = o.optBoolean("peopleEnabled", d.peopleEnabled),
            vaultLockAfterSec = o.optInt("vaultLockAfterSec", d.vaultLockAfterSec).takeIf { it in VAULT_LOCK_CHOICES } ?: d.vaultLockAfterSec,
            vaultBiometric = o.optBoolean("vaultBiometric", d.vaultBiometric),
            onboardingDone = o.optBoolean("onboardingDone", d.onboardingDone),
            gridDirection = enumOr(o.optString("gridDirection"), d.gridDirection),
            uiStyle = enumOr(o.optString("uiStyle"), d.uiStyle),
            saveEditMode = enumOr(o.optString("saveEditMode"), d.saveEditMode),
            smartSearchEnabled = o.optBoolean("smartSearchEnabled", d.smartSearchEnabled),
            smartSearchCharging = o.optBoolean("smartSearchCharging", d.smartSearchCharging),
            smartSearchAuto = o.optBoolean("smartSearchAuto", d.smartSearchAuto),
            videoAutoplayMode = SettingsMigration.autoplayMode(o),
            previewStrip = o.optBoolean("previewStrip", d.previewStrip),
            hideRecentsPreview = o.optBoolean("hideRecentsPreview", d.hideRecentsPreview),
            blurInViewer = o.optBoolean("blurInViewer", d.blurInViewer),
            liveTextEnabled = o.optBoolean("liveTextEnabled", d.liveTextEnabled),
            liveTextIndex = o.optBoolean("liveTextIndex", d.liveTextIndex),
            liveTextCharging = o.optBoolean("liveTextCharging", d.liveTextCharging),
            appIcon = enumOr(o.optString("appIcon"), d.appIcon),
            keepLogFile = o.optBoolean("keepLogFile", d.keepLogFile),
            smartFeaturesAsked = o.optBoolean("smartFeaturesAsked", d.smartFeaturesAsked),
            tourOfferDismissed = o.optBoolean("tourOfferDismissed", d.tourOfferDismissed),
            tourSeen = o.optBoolean("tourSeen", d.tourSeen),
        )

        internal inline fun <reified E : Enum<E>> enumOr(name: String, fallback: E): E =
            enumValues<E>().firstOrNull { it.name == name } ?: fallback
    }
}
