package com.markfoundry.gallery.settings

import org.json.JSONObject

/** Where an entry appears on the settings screen, in this order. */
enum class Section(val title: String, val blurb: String) {
    APPEARANCE("Appearance", "Look, theme, colour and text size"),
    GRID("Grid and layout", "How the photo grid looks and sorts"),
    VIEWER("Viewer", "Opening photos and playing videos"),
    DELETE_SHARE("Delete and share", "Trash, confirmations and sharing"),
    LIBRARY("Library and privacy", "What the app can see, and what it does with it"),
    BACKUP("Backup and restore", "Keep your settings in a file"),
    ABOUT("About", "Version, licence and name"),
}

/** Facts about the phone that decide whether a setting can be used. */
data class Env(val sdk: Int)

sealed interface Availability {
    data object Enabled : Availability
    data class Disabled(val reason: String) : Availability
    data object Hidden : Availability
}

/** Anything the settings search can find: a setting, or a card such as "Export settings" or "Privacy". */
sealed interface Entry {
    val key: String
    val title: String
    val summary: String
    val section: Section
    val simple: Boolean
    val keywords: List<String>
}

/** A card on the screen that is not a single value (status, actions, about). Search finds it by these words. */
data class CardEntry(
    override val key: String,
    override val title: String,
    override val summary: String,
    override val section: Section,
    override val keywords: List<String>,
) : Entry {
    override val simple: Boolean get() = true
}

/**
 * One setting, declared once. [key] is its JSON key in [AppSettings.toJson]. The screen, the search, reset,
 * presets and import all go through [get] and [set], so a setting cannot be half wired.
 */
sealed class Setting<T>(
    final override val key: String,
    final override val title: String,
    final override val summary: String,
    final override val section: Section,
    final override val simple: Boolean,
    final override val keywords: List<String>,
    val get: (AppSettings) -> T,
    val set: (AppSettings, T) -> AppSettings,
    private val rule: (AppSettings, Env) -> Availability,
) : Entry {
    fun isChanged(s: AppSettings): Boolean = get(s) != get(DEFAULTS)
    open fun reset(s: AppSettings): AppSettings = set(s, get(DEFAULTS))
    fun availability(s: AppSettings, env: Env): Availability = rule(s, env)

    /** Copies this setting's value from [from] into [into]; everything else in [into] stays. */
    fun copy(from: AppSettings, into: AppSettings): AppSettings = set(into, get(from))

    /** How the current value reads in words ("4 columns", "Dark", "On"). */
    abstract fun label(s: AppSettings): String

    /** A value different from the one in [s], for tests and previews. */
    abstract fun other(s: AppSettings): AppSettings

    /** Whether a raw JSON value is one this setting understands (before clamping). */
    abstract fun accepts(raw: Any?): Boolean

    /** Search text beyond title, summary and keywords (option names). */
    open val extraSearchText: List<String> get() = emptyList()
}

class ToggleSetting(
    key: String, title: String, summary: String, section: Section, simple: Boolean, keywords: List<String>,
    get: (AppSettings) -> Boolean, set: (AppSettings, Boolean) -> AppSettings,
    availability: (AppSettings, Env) -> Availability = { _, _ -> Availability.Enabled },
) : Setting<Boolean>(key, title, summary, section, simple, keywords, get, set, availability) {
    override fun label(s: AppSettings) = if (get(s)) "On" else "Off"
    override fun other(s: AppSettings) = set(s, !get(s))
    override fun accepts(raw: Any?) = raw is Boolean
}

data class Option<T>(val value: T, val label: String)

class ChoiceSetting<T>(
    key: String, title: String, summary: String, section: Section, simple: Boolean, keywords: List<String>,
    val options: List<Option<T>>,
    get: (AppSettings) -> T, set: (AppSettings, T) -> AppSettings,
    availability: (AppSettings, Env) -> Availability = { _, _ -> Availability.Enabled },
) : Setting<T>(key, title, summary, section, simple, keywords, get, set, availability) {
    fun selectedIndex(s: AppSettings): Int = options.indexOfFirst { it.value == get(s) }
    fun select(s: AppSettings, index: Int): AppSettings = set(s, options[index].value)
    override fun label(s: AppSettings) = options.getOrNull(selectedIndex(s))?.label.orEmpty()
    override fun other(s: AppSettings) = select(s, (selectedIndex(s) + 1).mod(options.size))
    override fun accepts(raw: Any?): Boolean = raw != null && options.any { jsonOf(it.value) == raw }
    override val extraSearchText get() = options.map { it.label }

    // How an option is written in the JSON file: enums by name, booleans as booleans.
    private fun jsonOf(value: T): Any = when (value) {
        is Enum<*> -> value.name
        else -> value as Any
    }
}

enum class IntStyle { SLIDER, ACCENT }

class IntSetting(
    key: String, title: String, summary: String, section: Section, simple: Boolean, keywords: List<String>,
    val min: Int, val max: Int, val step: Int,
    /** Commit while dragging (cheap, previews live) or only on release (text size re-lays out the screen). */
    val live: Boolean,
    val style: IntStyle = IntStyle.SLIDER,
    format: (Int) -> String,
    get: (AppSettings) -> Int, set: (AppSettings, Int) -> AppSettings,
    availability: (AppSettings, Env) -> Availability = { _, _ -> Availability.Enabled },
) : Setting<Int>(key, title, summary, section, simple, keywords, get, set, availability) {
    private val formatter = format
    fun format(v: Int): String = formatter(v)
    override fun label(s: AppSettings) = format(get(s))
    override fun other(s: AppSettings) = set(s, if (get(s) == max) min else max)
    override fun accepts(raw: Any?) = raw is Number && raw.toDouble() == raw.toLong().toDouble()

    /** Slider positions between the ends (Material's `steps`). */
    val steps: Int get() = ((max - min) / step - 1).coerceAtLeast(0)
}

/** The look presets ("Classic", "Compact"...). Shown as preview cards; resetting it applies Classic. */
class LookSetting(
    key: String, title: String, summary: String, section: Section, simple: Boolean, keywords: List<String>,
) : Setting<Look>(key, title, summary, section, simple, keywords, { it.look }, { s, v -> s.copy(look = v) }, { _, _ -> Availability.Enabled }) {
    override fun reset(s: AppSettings) = LookPresets.apply(s, Look.CLASSIC)
    override fun label(s: AppSettings) = s.look.name.lowercase().replaceFirstChar { it.uppercase() }
    override fun other(s: AppSettings) = set(s, if (s.look == Look.COMPACT) Look.CLASSIC else Look.COMPACT)
    override fun accepts(raw: Any?) = raw is String && Look.entries.any { it.name == raw }
    override val extraSearchText get() = LookPresets.all.map { it.title }
}

private val DEFAULTS = AppSettings()

/** Every setting, in screen order. Adding a field to [AppSettings] without an entry here fails a unit test. */
object SettingsRegistry {
    /** JSON keys that are bookkeeping, not settings: never shown, exported or imported. */
    val internalKeys = setOf("schemaVersion", "manageMediaPrompted", "onboardingDone", "lookBase")

    private fun lightOnly(reason: String): (AppSettings, Env) -> Availability =
        { s, _ -> if (s.themeMode == ThemeMode.LIGHT) Availability.Disabled(reason) else Availability.Enabled }

    /**
     * Hidden until the screen that uses the field is built (design 10.3), so no control does nothing. The area that
     * wires the field replaces this rule with its own (usually none).
     */
    private val notBuiltYet: (AppSettings, Env) -> Availability = { _, _ -> Availability.Hidden }

    // Appearance
    val look = LookSetting(
        "look", "Look", "A starting point for the grid. Tap one to apply it; change anything after and it becomes Custom.",
        Section.APPEARANCE, true, listOf("preset", "style", "layout", "theme", "custom"),
    )
    val themeMode = ChoiceSetting(
        "themeMode", "Theme", "Follow the phone, or stay light or dark", Section.APPEARANCE, true,
        listOf("dark mode", "night", "light", "appearance", "system"),
        listOf(Option(ThemeMode.SYSTEM, "System"), Option(ThemeMode.LIGHT, "Light"), Option(ThemeMode.DARK, "Dark")),
        { it.themeMode }, { s, v -> s.copy(themeMode = v) },
    )
    val amoled = ToggleSetting(
        "amoled", "Pure black", "Black backgrounds in dark mode. Saves power on OLED screens", Section.APPEARANCE, true,
        listOf("amoled", "oled", "black", "battery", "night", "dark"),
        { it.amoled }, { s, v -> s.copy(amoled = v) }, lightOnly("Only in dark mode. Theme is set to Light."),
    )
    val dynamicColor = ToggleSetting(
        "dynamicColor", "Wallpaper colours", "Take the app's colours from your wallpaper", Section.APPEARANCE, true,
        listOf("dynamic", "material you", "monet", "wallpaper", "colour", "color"),
        { it.dynamicColor }, { s, v -> s.copy(dynamicColor = v) },
        { _, env -> if (env.sdk >= 31) Availability.Enabled else Availability.Hidden },
    )
    val accent = IntSetting(
        "accent", "Accent colour", "The colour buttons, switches and highlights are built from", Section.APPEARANCE, true,
        listOf("color", "colour", "accent", "tint", "palette", "theme"),
        min = 0, max = AppSettings.ACCENT_COUNT - 1, step = 1, live = true, style = IntStyle.ACCENT,
        format = { "Accent ${it + 1}" }, get = { it.accent }, set = { s, v -> s.copy(accent = v) },
    )
    val textScale = IntSetting(
        "textScalePercent", "Text size", "On top of the phone's own font size", Section.APPEARANCE, true,
        listOf("font", "text", "size", "bigger", "smaller", "accessibility", "large", "read"),
        min = AppSettings.MIN_TEXT_SCALE, max = AppSettings.MAX_TEXT_SCALE, step = 10, live = false,
        format = { "$it%" }, get = { it.textScalePercent }, set = { s, v -> s.copy(textScalePercent = v) },
    )
    val haptics = ToggleSetting(
        "haptics", "Haptic feedback", "Small vibrations for long press, selection and switches", Section.APPEARANCE, false,
        listOf("vibration", "vibrate", "haptic", "feel", "buzz", "touch"),
        { it.haptics }, { s, v -> s.copy(haptics = v) },
    )
    val neutralSurfaces = ToggleSetting(
        "neutralSurfaces", "Neutral backgrounds", "Keeps colour casts away from photos. Wallpaper colours tint buttons only",
        Section.APPEARANCE, false, listOf("neutral", "grey", "gray", "background", "tint", "cast", "wallpaper", "surface"),
        { it.neutralSurfaces }, { s, v -> s.copy(neutralSurfaces = v) },
        { s, env ->
            when {
                env.sdk < 31 -> Availability.Hidden
                !s.dynamicColor -> Availability.Disabled("Only with wallpaper colours. Accent colours always use neutral backgrounds.")
                else -> Availability.Enabled
            }
        },
    )
    val motion = ChoiceSetting(
        "motion", "Animations", "Follow the phone's \"Remove animations\", or choose", Section.APPEARANCE, false,
        listOf("animation", "motion", "reduce", "transition", "movement", "accessibility"),
        listOf(Option(MotionPref.SYSTEM, "System"), Option(MotionPref.FULL, "Full"), Option(MotionPref.REDUCED, "Reduced")),
        { it.motion }, { s, v -> s.copy(motion = v) },
    )
    val navBarStyle = ChoiceSetting(
        "navBarStyle", "Bar", "A floating pill over the photos, or a bar along the bottom", Section.APPEARANCE, false,
        listOf("navigation", "tabs", "bottom bar", "floating", "docked", "pill"),
        listOf(Option(NavBarStyle.FLOATING, "Floating"), Option(NavBarStyle.DOCKED, "Docked")),
        { it.navBarStyle }, { s, v -> s.copy(navBarStyle = v) },
    )
    val navLabels = ChoiceSetting(
        "navLabels", "Bar labels", "Names under the tab icons", Section.APPEARANCE, false,
        listOf("labels", "tab names", "text", "navigation", "icons"),
        listOf(Option(NavLabels.ALWAYS, "Always"), Option(NavLabels.SELECTED, "Selected tab"), Option(NavLabels.NEVER, "Never")),
        { it.navLabels }, { s, v -> s.copy(navLabels = v) },
    )
    val hideBarsOnScroll = ToggleSetting(
        "hideBarsOnScroll", "Hide bar while scrolling", "The tab bar slides away as you scroll down and back as you scroll up",
        Section.APPEARANCE, false, listOf("hide", "bar", "scroll", "immersive", "navigation", "full screen"),
        { it.hideBarsOnScroll }, { s, v -> s.copy(hideBarsOnScroll = v) },
    )
    val density = ChoiceSetting(
        "density", "Density", "Compact fits more rows and smaller titles. Touch targets stay the same", Section.APPEARANCE, false,
        listOf("density", "compact", "comfortable", "spacing", "dense", "rows"),
        listOf(Option(UiDensity.COMFORTABLE, "Comfortable"), Option(UiDensity.COMPACT, "Compact")),
        { it.density }, { s, v -> s.copy(density = v) },
    )
    val settingsAdvanced = ToggleSetting(
        "settingsAdvanced", "Advanced settings", "Show every setting, not only the everyday ones", Section.APPEARANCE, false,
        listOf("advanced", "simple", "all settings", "more"),
        { it.settingsAdvanced }, { s, v -> s.copy(settingsAdvanced = v) },
        // Drawn by the settings screen as its Simple / Advanced switch, not as a row.
        { _, _ -> Availability.Hidden },
    )

    // Grid and layout
    val columnsPortrait = IntSetting(
        "columnsPortrait", "Columns", "Photos per row with the phone upright. Pinching the grid changes it too", Section.GRID, true,
        listOf("grid", "size", "zoom", "columns", "thumbnails", "portrait", "per row"),
        min = AppSettings.MIN_COLUMNS, max = AppSettings.MAX_COLUMNS, step = 1, live = true,
        format = { "$it columns" }, get = { it.columnsPortrait }, set = { s, v -> s.copy(columnsPortrait = v) },
    )
    val columnsLandscape = IntSetting(
        "columnsLandscape", "Columns in landscape", "Photos per row with the phone sideways", Section.GRID, false,
        listOf("grid", "columns", "landscape", "sideways", "tablet", "rotate"),
        min = AppSettings.MIN_COLUMNS, max = AppSettings.MAX_COLUMNS_LANDSCAPE, step = 1, live = true,
        format = { "$it columns" }, get = { it.columnsLandscape }, set = { s, v -> s.copy(columnsLandscape = v) },
    )
    val spacing = IntSetting(
        "spacingDp", "Spacing", "The gap between photos", Section.GRID, false,
        listOf("gap", "gutter", "padding", "margin", "space", "tight"),
        min = 0, max = 8, step = 1, live = true,
        format = { if (it == 0) "None" else "$it dp" }, get = { it.spacingDp }, set = { s, v -> s.copy(spacingDp = v) },
    )
    val tileCorner = IntSetting(
        "tileCornerDp", "Corner rounding", "Round the corners of each thumbnail", Section.GRID, false,
        listOf("radius", "round", "corners", "shape", "rounded"),
        min = 0, max = 24, step = 2, live = true,
        format = { if (it == 0) "Square corners" else "$it dp" }, get = { it.tileCornerDp }, set = { s, v -> s.copy(tileCornerDp = v) },
    )
    val tileShape = ChoiceSetting(
        "tileShape", "Thumbnail shape", "Square crops, or each photo in its own shape", Section.GRID, false,
        listOf("crop", "aspect", "ratio", "fit", "thumbnail"),
        listOf(Option(TileShape.SQUARE, "Square"), Option(TileShape.TALL, "Tall"), Option(TileShape.ORIGINAL, "Original shape")),
        { it.tileShape }, { s, v -> s.copy(tileShape = v) },
    )
    val grouping = ChoiceSetting(
        "grouping", "Group by", "Date headers in the timeline", Section.GRID, true,
        listOf("headers", "sections", "date", "timeline", "group", "month", "year", "day"),
        listOf(Option(Granularity.DAY, "Day"), Option(Granularity.MONTH, "Month"), Option(Granularity.YEAR, "Year")),
        { it.grouping }, { s, v -> s.copy(grouping = v) },
    )
    val sortKey = ChoiceSetting(
        "sortKey", "Sort by", "Date headers show only when sorting by date taken", Section.GRID, false,
        listOf("order", "sort", "arrange", "date", "name", "size"),
        listOf(
            Option(SortKey.TAKEN, "Date taken"), Option(SortKey.ADDED, "Date added"), Option(SortKey.MODIFIED, "Date changed"),
            Option(SortKey.NAME, "Name"), Option(SortKey.SIZE, "Size"),
        ),
        { it.sortKey }, { s, v -> s.copy(sortKey = v) },
    )
    val sortDescending = ChoiceSetting(
        "sortDescending", "Order", "Descending puts the newest, largest or Z first", Section.GRID, false,
        listOf("descending", "ascending", "reverse", "oldest", "newest", "order"),
        listOf(Option(true, "Descending"), Option(false, "Ascending")),
        { it.sortDescending }, { s, v -> s.copy(sortDescending = v) },
    )
    val pinchToZoom = ToggleSetting(
        "pinchToZoomColumns", "Pinch to change columns", "Pinch the grid in or out to see more or fewer photos", Section.GRID, false,
        listOf("pinch", "zoom", "gesture", "columns"),
        { it.pinchToZoomColumns }, { s, v -> s.copy(pinchToZoomColumns = v) },
    )
    val videoBadge = ToggleSetting(
        "showVideoBadge", "Video badge", "A play mark and the length on videos", Section.GRID, false,
        listOf("video", "duration", "length", "badge", "icon", "overlay"),
        { it.showVideoBadge }, { s, v -> s.copy(showVideoBadge = v) },
    )
    val favoriteBadge = ToggleSetting(
        "showFavoriteBadge", "Favourite badge", "A heart on your favourites", Section.GRID, false,
        listOf("favorite", "favourite", "heart", "star", "badge", "overlay"),
        { it.showFavoriteBadge }, { s, v -> s.copy(showFavoriteBadge = v) },
    )
    val startTab = ChoiceSetting(
        "startTab", "Open on", "The tab the app starts on, from the next launch", Section.GRID, false,
        listOf("start", "launch", "home", "default", "tab", "open"),
        listOf(Option(StartTab.PHOTOS, "Photos"), Option(StartTab.ALBUMS, "Library"), Option(StartTab.SEARCH, "Search")),
        { it.startTab }, { s, v -> s.copy(startTab = v) },
    )
    val gridEdge = IntSetting(
        "gridEdgeDp", "Grid edge", "Space between the grid and the screen edges", Section.GRID, false,
        listOf("edge", "margin", "inset", "border", "padding", "side"),
        min = 0, max = AppSettings.MAX_GRID_EDGE, step = 2, live = true,
        format = { if (it == 0) "None" else "$it dp" }, get = { it.gridEdgeDp }, set = { s, v -> s.copy(gridEdgeDp = v) },
        availability = notBuiltYet,
    )
    val headerStyle = ChoiceSetting(
        "headerStyle", "Headers", "How the date headers in the timeline look", Section.GRID, false,
        listOf("headers", "date", "title", "section", "large", "overline"),
        listOf(
            Option(HeaderStyle.STANDARD, "Standard"), Option(HeaderStyle.COMPACT, "Compact"),
            Option(HeaderStyle.LARGE, "Large"), Option(HeaderStyle.OVERLINE, "Overline"),
        ),
        { it.headerStyle }, { s, v -> s.copy(headerStyle = v) }, notBuiltYet,
    )
    val headerSerif = ToggleSetting(
        "headerSerif", "Serif headers", "Large titles and headers in a serif font", Section.GRID, false,
        listOf("serif", "font", "typeface", "headers", "magazine"),
        { it.headerSerif }, { s, v -> s.copy(headerSerif = v) }, notBuiltYet,
    )
    val stickyHeaders = ToggleSetting(
        "stickyHeaders", "Sticky headers", "The current date stays at the top while you scroll", Section.GRID, false,
        listOf("sticky", "pinned", "headers", "date", "scroll"),
        { it.stickyHeaders }, { s, v -> s.copy(stickyHeaders = v) }, notBuiltYet,
    )
    val sectionLead = ToggleSetting(
        "sectionLead", "Lead photo", "The first photo of each section spans the full width", Section.GRID, false,
        listOf("lead", "hero", "large", "first photo", "magazine"),
        { it.sectionLead }, { s, v -> s.copy(sectionLead = v) }, notBuiltYet,
    )
    val badgeStyle = ChoiceSetting(
        "badgeStyle", "Badge style", "Video and favourite marks on a dark pill, or plain", Section.GRID, false,
        listOf("badge", "pill", "plain", "overlay", "icon"),
        listOf(Option(BadgeStyle.PILL, "Pill"), Option(BadgeStyle.PLAIN, "Plain")),
        { it.badgeStyle }, { s, v -> s.copy(badgeStyle = v) }, notBuiltYet,
    )
    val memoriesStrip = ToggleSetting(
        "showMemoriesStrip", "Memories on Photos", "A row of memories and recent days above the timeline", Section.GRID, false,
        listOf("memories", "strip", "recent days", "trips", "on this day"),
        { it.showMemoriesStrip }, { s, v -> s.copy(showMemoriesStrip = v) }, notBuiltYet,
    )
    val fastScroller = ToggleSetting(
        "fastScroller", "Fast scroller", "A handle at the edge to jump through years", Section.GRID, false,
        listOf("scroller", "scrubber", "scrollbar", "jump", "handle", "fast"),
        { it.fastScroller }, { s, v -> s.copy(fastScroller = v) }, notBuiltYet,
    )
    val dragSelect = ToggleSetting(
        "dragSelect", "Drag to select", "After a long press, drag across photos to select a range", Section.GRID, false,
        listOf("drag", "select", "range", "multi", "swipe"),
        { it.dragSelect }, { s, v -> s.copy(dragSelect = v) }, notBuiltYet,
    )
    val autoGroupingOnZoom = ToggleSetting(
        "autoGroupingOnZoom", "Switch to months and years when zoomed out", "Pinching out far groups by month, then by year",
        Section.GRID, false, listOf("zoom", "pinch", "months", "years", "group", "headers"),
        { it.autoGroupingOnZoom }, { s, v -> s.copy(autoGroupingOnZoom = v) }, notBuiltYet,
    )

    // Viewer
    val viewerBackground = ChoiceSetting(
        "viewerBackground", "Background", "Behind a photo when it is open", Section.VIEWER, false,
        listOf("backdrop", "black", "colour", "color", "viewer"),
        listOf(Option(ViewerBackground.BLACK, "Black"), Option(ViewerBackground.THEME, "Theme")),
        { it.viewerBackground }, { s, v -> s.copy(viewerBackground = v) },
    )
    val tapToHideUi = ToggleSetting(
        "tapToHideUi", "Tap to hide controls", "Tap a photo to see it without bars", Section.VIEWER, false,
        listOf("immersive", "fullscreen", "full screen", "controls", "bars", "hide"),
        { it.tapToHideUi }, { s, v -> s.copy(tapToHideUi = v) },
    )
    val swipeDownToClose = ToggleSetting(
        "swipeDownToClose", "Swipe down to close", "Drag a photo down to go back to the grid", Section.VIEWER, false,
        listOf("gesture", "dismiss", "close", "swipe", "drag", "back"),
        { it.swipeDownToClose }, { s, v -> s.copy(swipeDownToClose = v) },
    )
    val keepScreenOn = ToggleSetting(
        "keepScreenOnInViewer", "Keep screen on", "The screen stays on while a photo or video is open", Section.VIEWER, false,
        listOf("awake", "sleep", "timeout", "display", "screen", "slideshow"),
        { it.keepScreenOnInViewer }, { s, v -> s.copy(keepScreenOnInViewer = v) },
    )
    val doubleTapZoom = IntSetting(
        "doubleTapZoomPercent", "Double-tap zoom", "How far a double tap zooms in", Section.VIEWER, false,
        listOf("zoom", "magnify", "double tap", "enlarge"),
        min = 150, max = 500, step = 50, live = true,
        format = { v -> if (v % 100 == 0) "${v / 100}x" else "${v / 100}.${(v % 100) / 10}x" },
        get = { it.doubleTapZoomPercent }, set = { s, v -> s.copy(doubleTapZoomPercent = v) },
    )
    val videoAutoplay = ToggleSetting(
        "videoAutoplay", "Play videos automatically", "A video starts as soon as it opens", Section.VIEWER, true,
        listOf("autoplay", "video", "play", "start"),
        { it.videoAutoplay }, { s, v -> s.copy(videoAutoplay = v) },
    )
    val videoLoop = ToggleSetting(
        "videoLoop", "Loop videos", "Start again from the beginning at the end", Section.VIEWER, false,
        listOf("repeat", "loop", "replay", "video"),
        { it.videoLoop }, { s, v -> s.copy(videoLoop = v) },
    )
    val videoMute = ToggleSetting(
        "videoMute", "Start muted", "Videos open with the sound off", Section.VIEWER, false,
        listOf("sound", "audio", "mute", "silent", "volume", "video"),
        { it.videoMute }, { s, v -> s.copy(videoMute = v) },
    )
    val viewerInfoOnSwipeUp = ToggleSetting(
        "viewerInfoOnSwipeUp", "Swipe up for info", "Swipe a photo up to see its details", Section.VIEWER, false,
        listOf("info", "details", "exif", "swipe up", "metadata"),
        { it.viewerInfoOnSwipeUp }, { s, v -> s.copy(viewerInfoOnSwipeUp = v) }, notBuiltYet,
    )
    val motionPhotoAutoplay = ToggleSetting(
        "motionPhotoAutoplay", "Play motion photos", "Play the moving part once when a motion photo opens", Section.VIEWER, false,
        listOf("motion photo", "live photo", "autoplay", "play"),
        { it.motionPhotoAutoplay }, { s, v -> s.copy(motionPhotoAutoplay = v) }, notBuiltYet,
    )

    // Delete and share
    val trashRetention = IntSetting(
        "trashRetentionDays", "Keep in Trash for", "Deleted photos can be restored until then", Section.DELETE_SHARE, true,
        listOf("trash", "bin", "recycle", "delete", "restore", "days", "retention"),
        min = 1, max = 60, step = 1, live = false,
        format = { if (it == 1) "1 day" else "$it days" }, get = { it.trashRetentionDays }, set = { s, v -> s.copy(trashRetentionDays = v) },
    )
    val confirmPermanentDelete = ToggleSetting(
        "confirmPermanentDelete", "Confirm permanent delete", "Ask before deleting for good from Trash", Section.DELETE_SHARE, false,
        listOf("confirm", "dialog", "delete", "warning", "ask", "forever"),
        { it.confirmPermanentDelete }, { s, v -> s.copy(confirmPermanentDelete = v) },
    )
    val stripLocation = ToggleSetting(
        "stripLocationOnShare", "Remove location when sharing", "Shared copies leave out where the photo was taken", Section.DELETE_SHARE, true,
        listOf("gps", "location", "privacy", "exif", "metadata", "share", "place"),
        { it.stripLocationOnShare }, { s, v -> s.copy(stripLocationOnShare = v) },
    )

    // Library and privacy
    val hideScreenshots = ToggleSetting(
        "hideScreenshots", "Hide screenshots", "Leave screenshots out of the timeline. They stay in their album", Section.LIBRARY, true,
        listOf("screenshot", "screen capture", "hide", "clutter", "timeline"),
        { it.hideScreenshots }, { s, v -> s.copy(hideScreenshots = v) },
    )
    val saveRecentSearches = ToggleSetting(
        "saveRecentSearches", "Remember searches", "Keep your last 8 searches on this phone", Section.LIBRARY, false,
        listOf("recent", "history", "searches", "remember", "privacy"),
        { it.saveRecentSearches }, { s, v -> s.copy(saveRecentSearches = v) }, notBuiltYet,
    )
    val peopleEnabled = ToggleSetting(
        "peopleEnabled", "People", "Group photos by face, on this phone only", Section.LIBRARY, false,
        listOf("people", "faces", "face", "recognition", "persons"),
        { it.peopleEnabled }, { s, v -> s.copy(peopleEnabled = v) }, notBuiltYet,
    )
    val vaultLockAfter = ChoiceSetting(
        "vaultLockAfterSec", "Lock the Vault", "When the Vault locks again after you leave it", Section.LIBRARY, false,
        listOf("vault", "lock", "timeout", "private", "pin"),
        listOf(Option(0, "Immediately"), Option(30, "After 30 seconds"), Option(60, "After 1 minute"), Option(300, "After 5 minutes")),
        { it.vaultLockAfterSec }, { s, v -> s.copy(vaultLockAfterSec = v) }, notBuiltYet,
    )
    val vaultBiometric = ToggleSetting(
        "vaultBiometric", "Unlock the Vault with fingerprint or face", "Your PIN always works too", Section.LIBRARY, false,
        listOf("vault", "biometric", "fingerprint", "face unlock", "pin"),
        { it.vaultBiometric }, { s, v -> s.copy(vaultBiometric = v) }, notBuiltYet,
    )

    val settings: List<Setting<*>> = listOf(
        look, themeMode, amoled, dynamicColor, accent, textScale, haptics,
        neutralSurfaces, motion, navBarStyle, navLabels, hideBarsOnScroll, density, settingsAdvanced,
        columnsPortrait, columnsLandscape, spacing, tileCorner, tileShape, grouping, sortKey, sortDescending,
        pinchToZoom, videoBadge, favoriteBadge, startTab,
        gridEdge, headerStyle, headerSerif, stickyHeaders, sectionLead, badgeStyle, memoriesStrip,
        fastScroller, dragSelect, autoGroupingOnZoom,
        viewerBackground, tapToHideUi, swipeDownToClose, keepScreenOn, doubleTapZoom, videoAutoplay, videoLoop, videoMute,
        viewerInfoOnSwipeUp, motionPhotoAutoplay,
        trashRetention, confirmPermanentDelete, stripLocation,
        hideScreenshots, saveRecentSearches, peopleEnabled, vaultLockAfter, vaultBiometric,
    )

    object Cards {
        val access = CardEntry(
            "access", "Photo access", "Full, selected photos only, or none", Section.LIBRARY,
            listOf("permission", "full", "partial", "selected", "allow", "access", "library"),
        )
        val mediaManagement = CardEntry(
            "mediaManagement", "Media management", "Trash and edit without a prompt for every photo", Section.LIBRARY,
            listOf("manage media", "special access", "trash", "delete", "permission", "prompt", "dialog"),
        )
        val privacy = CardEntry(
            "privacy", "Privacy", "No internet, no analytics. Every permission the app has, in plain words", Section.LIBRARY,
            listOf("internet", "network", "analytics", "tracking", "permissions", "offline", "data", "ads"),
        )
        val backup = CardEntry(
            "backup", "Export or import settings", "Save every setting to a file, or load one", Section.BACKUP,
            listOf("backup", "restore", "export", "import", "file", "json", "save", "load", "transfer", "new phone"),
        )
        val resetAll = CardEntry(
            "resetAll", "Reset all settings", "Back to how the app came", Section.BACKUP,
            listOf("defaults", "factory", "reset", "clear", "start over"),
        )
        val about = CardEntry(
            "about", "About Photos", "Version, licence and the working name", Section.ABOUT,
            listOf("version", "build", "licence", "license", "polyform", "name", "copyright", "about"),
        )
        val all = listOf(access, mediaManagement, privacy, backup, resetAll, about)
    }

    val entries: List<Entry> = settings + Cards.all

    fun byKey(key: String): Setting<*>? = settings.firstOrNull { it.key == key }

    fun visible(entry: Entry, s: AppSettings, env: Env): Boolean =
        entry !is Setting<*> || entry.availability(s, env) != Availability.Hidden

    /** The entries a section shows: Simple mode shows only the everyday ones. Cards always show. */
    fun sectionEntries(section: Section, s: AppSettings, env: Env, advanced: Boolean): List<Entry> =
        entries.filter { it.section == section && (advanced || it.simple) && visible(it, s, env) }

    /** How many settings in [section] differ from the defaults. */
    fun changedCount(section: Section, s: AppSettings): Int = settings.count { it.section == section && it.isChanged(s) }

    /**
     * Every word of [query] must match somewhere (title, keywords, summary, option names, section). Ignores Simple
     * mode on purpose, so an advanced setting is still one search away. Best matches first.
     */
    fun search(query: String, s: AppSettings, env: Env): List<Entry> {
        val terms = query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (terms.isEmpty()) return emptyList()
        return entries
            .filter { visible(it, s, env) }
            .mapNotNull { e -> score(e, terms)?.let { e to it } }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    private fun words(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    private class SearchText(val title: List<String>, val keywords: List<String>, val extra: List<String>)

    private val searchText = HashMap<String, SearchText>()

    /** Matches the start of words only, so "reset" finds "Reset all" but not "preset". */
    private fun score(e: Entry, terms: List<String>): Int? {
        val text = searchText.getOrPut(e.key) {
            val extra = (e as? Setting<*>)?.extraSearchText.orEmpty() + e.summary + e.section.title
            SearchText(words(e.title), e.keywords.flatMap(::words), extra.flatMap(::words))
        }
        var total = 0
        for (t in terms) {
            total += when {
                text.title.any { it.startsWith(t) } -> 5
                text.keywords.any { it.startsWith(t) } -> 3
                text.extra.any { it.startsWith(t) } -> 1
                else -> return null
            }
        }
        return total
    }

    /** The JSON keys [AppSettings.toJson] writes, minus bookkeeping. */
    fun jsonSettingKeys(): Set<String> = JSONObject(DEFAULTS.toJson()).keys().asSequence().toSet() - internalKeys
}
