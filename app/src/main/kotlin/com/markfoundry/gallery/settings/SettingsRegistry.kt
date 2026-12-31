package com.markfoundry.gallery.settings

import com.markfoundry.gallery.AppInfo
import org.json.JSONObject

/**
 * The settings pages of design 5.38 to 5.45, in home order. [key] is the `settings/{page}` route argument. HOME holds
 * only the Simple / Advanced control; PEOPLE and VAULT hold fields whose real state lives in those areas.
 */
enum class Page(val key: String, val title: String) {
    HOME("home", "Settings"),
    LOOK("look", "App look"),
    THEME("theme", "Theme and colour"),
    GRID("grid", "Grid"),
    VIEWER("viewer", "Viewer"),
    DELETE_SHARE("delete", "Delete and share"),
    PRIVACY("privacy", "Privacy"),
    PEOPLE("people", "People"),
    /** Smart search (owner request 12-25): its own page, reached as `settings/smartsearch` too. */
    SMART_SEARCH("smartsearch", "Smart search"),
    /** Live Text (12-25): copy text from a photo, and search the text in photos. Reached as `settings/livetext`. */
    LIVE_TEXT("livetext", "Live Text"),
    VAULT("vault", "Vault"),
    /** The settings file: save, restore, reset. Not "Back up settings": the photo backup is the row called Backup. */
    BACKUP("backup", "Settings file"),
    ABOUT("about", "About"),
    /** Reached from About: every library inside the app and its licence in full. */
    LICENCES("licences", "Licences");

    companion object {
        fun of(key: String?): Page? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Facts about the phone and the screen that decide whether an entry can be used. [systemDark]: the phone is in dark
 * mode now (Pure black follows the effective theme). [canOpenRoutes]: the settings screen can open other screens
 * (Trash, Cleanup), so their link rows show.
 */
data class Env(val sdk: Int, val systemDark: Boolean = false, val canOpenRoutes: Boolean = false)

sealed interface Availability {
    data object Enabled : Availability
    data class Disabled(val reason: String) : Availability
    data object Hidden : Availability
}

/** Anything the settings search can find: a setting, or a card such as "Open Trash" or "Internet use". */
sealed interface Entry {
    val key: String
    val title: String
    val summary: String
    val page: Page
    val simple: Boolean
    val keywords: List<String>
}

/**
 * A row on a page that is not a single value (status, links, actions). Search finds it by these words. [needsRoutes]:
 * it opens another screen, so it shows only when the settings screen can open routes.
 */
data class CardEntry(
    override val key: String,
    override val title: String,
    override val summary: String,
    override val page: Page,
    override val keywords: List<String>,
    override val simple: Boolean = true,
    val needsRoutes: Boolean = false,
) : Entry

/**
 * One setting, declared once. [key] is its JSON key in [AppSettings.toJson]. The screen, the search, reset,
 * presets and import all go through [get] and [set], so a setting cannot be half wired.
 */
sealed class Setting<T>(
    final override val key: String,
    final override val title: String,
    final override val summary: String,
    final override val page: Page,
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
    key: String, title: String, summary: String, page: Page, simple: Boolean, keywords: List<String>,
    get: (AppSettings) -> Boolean, set: (AppSettings, Boolean) -> AppSettings,
    availability: (AppSettings, Env) -> Availability = { _, _ -> Availability.Enabled },
) : Setting<Boolean>(key, title, summary, page, simple, keywords, get, set, availability) {
    override fun label(s: AppSettings) = if (get(s)) "On" else "Off"
    override fun other(s: AppSettings) = set(s, !get(s))
    override fun accepts(raw: Any?) = raw is Boolean
}

data class Option<T>(val value: T, val label: String)

/** [menu]: drawn as a dropdown (long lists such as Sort by) instead of a segmented control. */
class ChoiceSetting<T>(
    key: String, title: String, summary: String, page: Page, simple: Boolean, keywords: List<String>,
    val options: List<Option<T>>,
    get: (AppSettings) -> T, set: (AppSettings, T) -> AppSettings,
    availability: (AppSettings, Env) -> Availability = { _, _ -> Availability.Enabled },
    val menu: Boolean = false,
) : Setting<T>(key, title, summary, page, simple, keywords, get, set, availability) {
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

/** SLIDER: a slider with the value beside it. STEPPER: minus, value, plus. ACCENT: the colour swatches. */
enum class IntStyle { SLIDER, STEPPER, ACCENT }

class IntSetting(
    key: String, title: String, summary: String, page: Page, simple: Boolean, keywords: List<String>,
    val min: Int, val max: Int, val step: Int,
    /** Commit while dragging (cheap, previews live) or only on release (text size re-lays out the screen). */
    val live: Boolean,
    val style: IntStyle = IntStyle.SLIDER,
    /** The unit TalkBack reads after the value ("Tile corners, 12 dp"). */
    val unit: String = "",
    format: (Int) -> String,
    get: (AppSettings) -> Int, set: (AppSettings, Int) -> AppSettings,
    availability: (AppSettings, Env) -> Availability = { _, _ -> Availability.Enabled },
) : Setting<Int>(key, title, summary, page, simple, keywords, get, set, availability) {
    private val formatter = format
    fun format(v: Int): String = formatter(v)
    override fun label(s: AppSettings) = format(get(s))
    override fun other(s: AppSettings) = set(s, if (get(s) == max) min else max)
    override fun accepts(raw: Any?) = raw is Number && raw.toDouble() == raw.toLong().toDouble()

    /** Slider positions between the ends (Material's `steps`). */
    val steps: Int get() = ((max - min) / step - 1).coerceAtLeast(0)

    /** [v] moved to the nearest allowed value. */
    fun snap(v: Float): Int = (min + Math.round((v - min) / step) * step).coerceIn(min, max)
}

/** The look presets ("Classic", "Compact"...). Shown as previews and a radio list; resetting it applies Classic. */
class LookSetting(
    key: String, title: String, summary: String, page: Page, simple: Boolean, keywords: List<String>,
) : Setting<Look>(key, title, summary, page, simple, keywords, { it.look }, { s, v -> s.copy(look = v) }, { _, _ -> Availability.Enabled }) {
    override fun reset(s: AppSettings) = LookPresets.apply(s, Look.CLASSIC)
    override fun label(s: AppSettings) = LookPresets.of(s.look)?.title ?: "Custom"
    override fun other(s: AppSettings) = set(s, if (s.look == Look.COMPACT) Look.CLASSIC else Look.COMPACT)
    override fun accepts(raw: Any?) = raw is String && Look.entries.any { it.name == raw }
    override val extraSearchText get() = LookPresets.all.map { it.title }
}

private val DEFAULTS = AppSettings()

/** Every setting, in screen order. Adding a field to [AppSettings] without an entry here fails a unit test. */
object SettingsRegistry {
    /** JSON keys that are bookkeeping, not settings: never shown, exported or imported. */
    val internalKeys = setOf(
        "schemaVersion", "manageMediaPrompted", "onboardingDone", "lookBase",
        "smartFeaturesAsked", "tourOfferDismissed", "tourSeen",
    )

    /**
     * Settings a newer one replaced, kept in the file and in backups so older versions still read them. Nothing reads
     * them and they have no row, so a restore preview leaves them out.
     */
    val legacyKeys = setOf("videoAutoplay", "videoMute")

    /**
     * Settings that were removed from the app. An older file or backup may still hold them: they are ignored, and a
     * restore does not list them as skipped. `sectionLead` (the Lead photo, schema 6) went with the Magazine look.
     */
    val retiredKeys = setOf("sectionLead")

    /**
     * Accent names by stored index (design 2.2; the theme's `AccentSeeds` has the colours, a test keeps the two in
     * step) and the order the picker shows them in: Persimmon, the default, first.
     */
    val accentNames = listOf("Blue", "Verdigris", "Amber", "Rose", "Violet", "Persimmon", "Graphite")
    val accentOrder = listOf(5, 0, 1, 2, 3, 4, 6)

    private val hidden: (AppSettings, Env) -> Availability = { _, _ -> Availability.Hidden }

    /** Why a colour setting is greyed out while the Dot style is on (DESIGN-DOT 2.3). */
    const val NOT_USED_BY_DOT = "Not used by the Dot style."

    /** Under the Colour group while Dot is on (DESIGN-DOT 5, "Settings"). */
    const val DOT_COLOURS_KEPT = "Your accent and wallpaper choices are kept and return when you pick another look."

    /**
     * Settings the Dot style overrides (DESIGN-DOT 2.3): kept, and shown disabled with the reason. A row [next] hides
     * (no wallpaper colours before Android 12) stays hidden; everything else reads [NOT_USED_BY_DOT] while Dot is on.
     */
    private fun unlessDot(next: (AppSettings, Env) -> Availability = { _, _ -> Availability.Enabled }): (AppSettings, Env) -> Availability =
        { s, env ->
            val base = next(s, env)
            if (s.uiStyle == UiStyle.DOT && base != Availability.Hidden) Availability.Disabled(NOT_USED_BY_DOT) else base
        }

    // Home: the Simple / Advanced control (drawn by the screen, not as a row).
    val settingsAdvanced = ToggleSetting(
        "settingsAdvanced", "Advanced settings", "Show every setting, not only the everyday ones", Page.HOME, false,
        listOf("advanced", "simple", "all settings", "more"),
        { it.settingsAdvanced }, { s, v -> s.copy(settingsAdvanced = v) }, hidden,
    )

    // App look
    val look = LookSetting(
        "look", "Look", "Tap a look to apply it. Change anything after and it becomes Custom.", Page.LOOK, true,
        listOf("preset", "style", "layout", "custom", "look"),
    )
    /** Drawn under the look picker as a segmented control; Dot pins DOT, every other look STANDARD (DESIGN-DOT 2.3). */
    val uiStyle = ChoiceSetting(
        "uiStyle", "Style", "Standard follows your colours. Dot is black, white and one red, with dot-matrix headings", Page.LOOK, true,
        listOf("dot", "matrix", "mono", "monochrome", "black and white", "industrial", "led", "pixel"),
        listOf(Option(UiStyle.STANDARD, "Standard"), Option(UiStyle.DOT, "Dot")),
        { it.uiStyle }, { s, v -> s.copy(uiStyle = v) },
    )
    val columnsPortrait = IntSetting(
        "columnsPortrait", "Columns", "Photos per row with the phone upright. Pinching the grid changes it too", Page.LOOK, false,
        listOf("grid", "size", "zoom", "columns", "thumbnails", "portrait", "per row"),
        min = AppSettings.MIN_COLUMNS, max = AppSettings.MAX_COLUMNS, step = 1, live = true, style = IntStyle.STEPPER, unit = "columns",
        format = { "$it" }, get = { it.columnsPortrait }, set = { s, v -> s.copy(columnsPortrait = v) },
    )
    val columnsLandscape = IntSetting(
        "columnsLandscape", "Columns in landscape", "Photos per row with the phone sideways or on a wide screen", Page.LOOK, false,
        listOf("grid", "columns", "landscape", "sideways", "tablet", "rotate"),
        min = AppSettings.MIN_COLUMNS, max = AppSettings.MAX_COLUMNS_LANDSCAPE, step = 1, live = true, style = IntStyle.STEPPER, unit = "columns",
        format = { "$it" }, get = { it.columnsLandscape }, set = { s, v -> s.copy(columnsLandscape = v) },
    )
    val spacing = IntSetting(
        "spacingDp", "Gap", "The space between photos", Page.LOOK, false,
        listOf("gap", "gutter", "padding", "margin", "space", "spacing", "tight"),
        min = 0, max = 8, step = 1, live = true, unit = "dp",
        format = { "$it" }, get = { it.spacingDp }, set = { s, v -> s.copy(spacingDp = v) },
    )
    val tileCorner = IntSetting(
        "tileCornerDp", "Tile corners", "How round the corners of each photo are", Page.LOOK, false,
        listOf("radius", "round", "corners", "shape", "rounded"),
        min = 0, max = 24, step = 2, live = true, unit = "dp",
        format = { "$it" }, get = { it.tileCornerDp }, set = { s, v -> s.copy(tileCornerDp = v) },
    )
    val gridEdge = IntSetting(
        "gridEdgeDp", "Grid edge", "Space between the grid and the screen edges", Page.LOOK, false,
        listOf("edge", "margin", "inset", "border", "padding", "side"),
        min = 0, max = AppSettings.MAX_GRID_EDGE, step = 2, live = true, unit = "dp",
        format = { "$it" }, get = { it.gridEdgeDp }, set = { s, v -> s.copy(gridEdgeDp = v) },
    )
    val tileShape = ChoiceSetting(
        "tileShape", "Tile shape", "Square and tall crop to fill; original shows the whole photo", Page.LOOK, false,
        listOf("crop", "aspect", "ratio", "fit", "thumbnail", "portrait"),
        listOf(Option(TileShape.SQUARE, "Square"), Option(TileShape.TALL, "Tall"), Option(TileShape.ORIGINAL, "Original")),
        { it.tileShape }, { s, v -> s.copy(tileShape = v) },
    )
    val headerStyle = ChoiceSetting(
        "headerStyle", "Header style", "How the date headers in the timeline look", Page.LOOK, false,
        listOf("headers", "date", "title", "section", "large", "overline", "dot"),
        listOf(
            Option(HeaderStyle.STANDARD, "Standard"), Option(HeaderStyle.COMPACT, "Compact"),
            Option(HeaderStyle.LARGE, "Large"), Option(HeaderStyle.OVERLINE, "Overline"), Option(HeaderStyle.DOT, "Dot"),
        ),
        { it.headerStyle }, { s, v -> s.copy(headerStyle = v) },
    )
    val headerSerif = ToggleSetting(
        "headerSerif", "Serif headers", "Large titles and headers in a serif font", Page.LOOK, false,
        listOf("serif", "font", "typeface", "headers"),
        { it.headerSerif }, { s, v -> s.copy(headerSerif = v) },
    )
    val stickyHeaders = ToggleSetting(
        "stickyHeaders", "Sticky headers", "The current date stays at the top while you scroll", Page.LOOK, false,
        listOf("sticky", "pinned", "headers", "date", "scroll"),
        { it.stickyHeaders }, { s, v -> s.copy(stickyHeaders = v) },
    )
    val videoBadge = ToggleSetting(
        "showVideoBadge", "Video badge", "A play mark and the length on videos", Page.LOOK, false,
        listOf("video", "duration", "length", "badge", "icon", "overlay"),
        { it.showVideoBadge }, { s, v -> s.copy(showVideoBadge = v) },
    )
    val favoriteBadge = ToggleSetting(
        "showFavoriteBadge", "Favourite badge", "A heart on your favourites", Page.LOOK, false,
        listOf("favorite", "favourite", "heart", "badge", "overlay"),
        { it.showFavoriteBadge }, { s, v -> s.copy(showFavoriteBadge = v) },
    )
    val badgeStyle = ChoiceSetting(
        "badgeStyle", "Badge style", "Video and favourite marks on a dark pill, or plain", Page.LOOK, false,
        listOf("badge", "pill", "plain", "overlay", "icon"),
        listOf(Option(BadgeStyle.PILL, "Pill"), Option(BadgeStyle.PLAIN, "Plain")),
        { it.badgeStyle }, { s, v -> s.copy(badgeStyle = v) },
    )
    val density = ChoiceSetting(
        "density", "Density", "Compact fits more rows and smaller titles. Touch targets stay the same", Page.LOOK, false,
        listOf("density", "compact", "comfortable", "dense", "rows"),
        listOf(Option(UiDensity.COMFORTABLE, "Comfortable"), Option(UiDensity.COMPACT, "Compact")),
        { it.density }, { s, v -> s.copy(density = v) },
    )
    val navBarStyle = ChoiceSetting(
        "navBarStyle", "Bar", "A floating pill over the photos, or a bar along the bottom", Page.LOOK, false,
        listOf("navigation", "tabs", "bottom bar", "floating", "docked", "pill"),
        listOf(Option(NavBarStyle.FLOATING, "Floating"), Option(NavBarStyle.DOCKED, "Docked")),
        { it.navBarStyle }, { s, v -> s.copy(navBarStyle = v) },
    )
    val navLabels = ChoiceSetting(
        "navLabels", "Bar labels", "Names next to the tab icons", Page.LOOK, false,
        listOf("labels", "tab names", "text", "navigation", "icons"),
        listOf(Option(NavLabels.ALWAYS, "Always"), Option(NavLabels.SELECTED, "Selected"), Option(NavLabels.NEVER, "Never")),
        { it.navLabels }, { s, v -> s.copy(navLabels = v) },
    )
    val hideBarsOnScroll = ToggleSetting(
        "hideBarsOnScroll", "Hide bars on scroll", "The tab bar slides away as you scroll down and back as you scroll up",
        Page.LOOK, false, listOf("hide", "bar", "scroll", "immersive", "navigation", "full screen"),
        { it.hideBarsOnScroll }, { s, v -> s.copy(hideBarsOnScroll = v) },
    )
    val memoriesStrip = ToggleSetting(
        "showMemoriesStrip", "Memory strip", "A row of memories and recent days above the timeline", Page.LOOK, false,
        listOf("memories", "strip", "recent days", "trips", "on this day"),
        { it.showMemoriesStrip }, { s, v -> s.copy(showMemoriesStrip = v) },
    )

    // Theme and colour
    val themeMode = ChoiceSetting(
        "themeMode", "Theme", "Follow the phone, or stay light or dark", Page.THEME, true,
        listOf("dark mode", "night", "light", "appearance", "system"),
        listOf(Option(ThemeMode.SYSTEM, "System"), Option(ThemeMode.LIGHT, "Light"), Option(ThemeMode.DARK, "Dark")),
        { it.themeMode }, { s, v -> s.copy(themeMode = v) },
    )
    val amoled = ToggleSetting(
        "amoled", "Pure black background", "For OLED screens. Dark theme only.", Page.THEME, true,
        listOf("amoled", "oled", "black", "battery", "night", "dark"),
        { it.amoled }, { s, v -> s.copy(amoled = v) },
        unlessDot { s, env ->
            when {
                s.themeMode == ThemeMode.LIGHT -> Availability.Disabled("Dark theme only. Theme is set to Light.")
                s.themeMode == ThemeMode.SYSTEM && !env.systemDark -> Availability.Disabled("Dark theme only. The phone is in light mode now.")
                else -> Availability.Enabled
            }
        },
    )
    val dynamicColor = ToggleSetting(
        "dynamicColor", "Use wallpaper colours", "Android 12 and later", Page.THEME, true,
        listOf("dynamic", "material you", "monet", "wallpaper", "colour", "color"),
        { it.dynamicColor }, { s, v -> s.copy(dynamicColor = v) },
        unlessDot { _, env -> if (env.sdk >= 31) Availability.Enabled else Availability.Hidden },
    )
    val accent = IntSetting(
        "accent", "Accent colour", "The colour buttons, switches and highlights are built from", Page.THEME, true,
        listOf("color", "colour", "accent", "tint", "palette") + accentNames.map { it.lowercase() },
        min = 0, max = AppSettings.ACCENT_COUNT - 1, step = 1, live = true, style = IntStyle.ACCENT,
        format = { accentNames.getOrElse(it) { "Accent ${it + 1}" } }, get = { it.accent }, set = { s, v -> s.copy(accent = v) },
        availability = unlessDot { s, env ->
            if (env.sdk >= 31 && s.dynamicColor) Availability.Disabled("Turn off wallpaper colours to pick an accent.") else Availability.Enabled
        },
    )
    val neutralSurfaces = ToggleSetting(
        "neutralSurfaces", "Neutral backgrounds", "Keeps colour casts away from photos", Page.THEME, false,
        listOf("neutral", "grey", "gray", "background", "tint", "cast", "wallpaper", "surface"),
        { it.neutralSurfaces }, { s, v -> s.copy(neutralSurfaces = v) },
        unlessDot { s, env ->
            when {
                env.sdk < 31 -> Availability.Hidden
                !s.dynamicColor -> Availability.Disabled("Only with wallpaper colours. Accent colours always use neutral backgrounds.")
                else -> Availability.Enabled
            }
        },
    )
    val textScale = IntSetting(
        "textScalePercent", "Text size", "On top of the phone's own font size, up to 200% in all", Page.THEME, false,
        listOf("font", "text", "size", "bigger", "smaller", "accessibility", "large", "read"),
        min = AppSettings.MIN_TEXT_SCALE, max = AppSettings.MAX_TEXT_SCALE, step = 5, live = false, unit = "percent",
        format = { "$it%" }, get = { it.textScalePercent }, set = { s, v -> s.copy(textScalePercent = v) },
    )
    val motion = ChoiceSetting(
        "motion", "Animations", "System follows the phone's \"Remove animations\"", Page.THEME, false,
        listOf("animation", "motion", "reduce", "transition", "movement", "accessibility"),
        listOf(Option(MotionPref.SYSTEM, "System"), Option(MotionPref.FULL, "Full"), Option(MotionPref.REDUCED, "Reduced")),
        { it.motion }, { s, v -> s.copy(motion = v) },
    )
    val haptics = ToggleSetting(
        "haptics", "Vibration feedback", "Small vibrations for long press, selection and switches", Page.THEME, false,
        listOf("vibration", "vibrate", "haptic", "haptics", "feel", "buzz", "touch"),
        { it.haptics }, { s, v -> s.copy(haptics = v) },
    )

    // Grid
    val grouping = ChoiceSetting(
        "grouping", "Group by", "Date headers in the timeline", Page.GRID, true,
        listOf("headers", "sections", "date", "timeline", "group", "month", "year", "day"),
        listOf(Option(Granularity.DAY, "Day"), Option(Granularity.MONTH, "Month"), Option(Granularity.YEAR, "Year")),
        { it.grouping }, { s, v -> s.copy(grouping = v) },
        { s, _ -> if (s.sortKey == SortKey.TAKEN) Availability.Enabled else Availability.Disabled("Grouping needs sorting by date taken") },
    )
    val sortKey = ChoiceSetting(
        "sortKey", "Sort by", "The order of the timeline", Page.GRID, true,
        listOf("order", "sort", "arrange", "date", "name", "size"),
        listOf(
            Option(SortKey.TAKEN, "Date taken"), Option(SortKey.ADDED, "Date added"), Option(SortKey.MODIFIED, "Date changed"),
            Option(SortKey.NAME, "Name"), Option(SortKey.SIZE, "Size"),
        ),
        { it.sortKey }, { s, v -> s.copy(sortKey = v) }, menu = true,
    )
    val sortDescending = ToggleSetting(
        "sortDescending", "Newest first", "Off puts the oldest, smallest or A first", Page.GRID, true,
        listOf("descending", "ascending", "reverse", "oldest", "newest", "order", "largest", "z to a"),
        { it.sortDescending }, { s, v -> s.copy(sortDescending = v) },
    )
    /** Drawn as two cards with a preview each (settings `DirectionRow`), not as a segmented control. */
    val gridDirection = ChoiceSetting(
        "gridDirection", "Scroll direction", "Where the newest photos sit, and where the grid opens", Page.GRID, true,
        listOf("scroll", "direction", "bottom", "upside down", "iphone", "ios", "apple", "newest at the bottom", "flip"),
        listOf(Option(GridDirection.TOP_DOWN, "Top to bottom"), Option(GridDirection.BOTTOM_UP, "Bottom to top")),
        { it.gridDirection }, { s, v -> s.copy(gridDirection = v) },
    )
    val hideScreenshots = ToggleSetting(
        "hideScreenshots", "Hide screenshots in timeline", "They stay in their album and in Screenshots", Page.GRID, true,
        listOf("screenshot", "screen capture", "hide", "clutter", "timeline"),
        { it.hideScreenshots }, { s, v -> s.copy(hideScreenshots = v) },
    )
    val backupMarks = ToggleSetting(
        "showBackupMarks", "Show backup marks", "A small cloud with a tick on photos and videos that are backed up to your cloud", Page.GRID, true,
        listOf("backup", "backed up", "cloud", "mark", "badge", "tick", "uploaded"),
        { it.showBackupMarks }, { s, v -> s.copy(showBackupMarks = v) },
    )
    val pinchToZoom = ToggleSetting(
        "pinchToZoomColumns", "Pinch to change columns", "Pinch the grid in or out to see more or fewer photos", Page.GRID, true,
        listOf("pinch", "zoom", "gesture", "columns"),
        { it.pinchToZoomColumns }, { s, v -> s.copy(pinchToZoomColumns = v) },
    )
    val autoGroupingOnZoom = ToggleSetting(
        "autoGroupingOnZoom", "Switch to months and years when zoomed out", "Pinching out far groups by month, then by year",
        Page.GRID, false, listOf("zoom", "pinch", "months", "years", "group", "headers"),
        { it.autoGroupingOnZoom }, { s, v -> s.copy(autoGroupingOnZoom = v) },
    )
    val fastScroller = ToggleSetting(
        "fastScroller", "Fast scroller", "A handle at the edge to jump through months and years", Page.GRID, false,
        listOf("scroller", "scrubber", "scrollbar", "jump", "handle", "fast"),
        { it.fastScroller }, { s, v -> s.copy(fastScroller = v) },
    )
    val dragSelect = ToggleSetting(
        "dragSelect", "Drag to select", "After a long press, drag across photos to select a range", Page.GRID, false,
        listOf("drag", "select", "range", "multi", "swipe"),
        { it.dragSelect }, { s, v -> s.copy(dragSelect = v) },
    )
    val startTab = ChoiceSetting(
        "startTab", "Open on", "The tab the app starts on, from the next launch", Page.GRID, false,
        listOf("start", "launch", "home", "default", "tab", "open"),
        listOf(Option(StartTab.PHOTOS, TabNames.PHOTOS), Option(StartTab.ALBUMS, TabNames.UTILITIES), Option(StartTab.SEARCH, TabNames.SEARCH)),
        { it.startTab }, { s, v -> s.copy(startTab = v) },
    )

    // Viewer
    val viewerBackground = ChoiceSetting(
        "viewerBackground", "Background", "Behind a photo when it is open", Page.VIEWER, true,
        listOf("backdrop", "black", "colour", "color", "viewer"),
        listOf(Option(ViewerBackground.BLACK, "Black"), Option(ViewerBackground.THEME, "Theme")),
        { it.viewerBackground }, { s, v -> s.copy(viewerBackground = v) },
    )
    val tapToHideUi = ToggleSetting(
        "tapToHideUi", "Tap to hide controls", "Tap a photo to see it without bars", Page.VIEWER, false,
        listOf("immersive", "fullscreen", "full screen", "controls", "bars", "hide"),
        { it.tapToHideUi }, { s, v -> s.copy(tapToHideUi = v) },
    )
    val swipeDownToClose = ToggleSetting(
        "swipeDownToClose", "Swipe down to close", "Drag a photo down to go back to the grid", Page.VIEWER, true,
        listOf("gesture", "dismiss", "close", "swipe", "drag", "back"),
        { it.swipeDownToClose }, { s, v -> s.copy(swipeDownToClose = v) },
    )
    val viewerInfoOnSwipeUp = ToggleSetting(
        "viewerInfoOnSwipeUp", "Swipe up for details", "Swipe a photo up to see its date, place and camera", Page.VIEWER, false,
        listOf("info", "details", "exif", "swipe up", "metadata"),
        { it.viewerInfoOnSwipeUp }, { s, v -> s.copy(viewerInfoOnSwipeUp = v) },
    )
    val doubleTapZoom = IntSetting(
        "doubleTapZoomPercent", "Double-tap zoom", "How far a double tap zooms in", Page.VIEWER, false,
        listOf("zoom", "magnify", "double tap", "enlarge"),
        min = 150, max = 500, step = 50, live = true, unit = "percent",
        format = { "$it%" }, get = { it.doubleTapZoomPercent }, set = { s, v -> s.copy(doubleTapZoomPercent = v) },
    )
    val keepScreenOn = ToggleSetting(
        "keepScreenOnInViewer", "Keep screen on", "The screen stays on while a photo or video is open", Page.VIEWER, false,
        listOf("awake", "sleep", "timeout", "display", "screen", "slideshow"),
        { it.keepScreenOnInViewer }, { s, v -> s.copy(keepScreenOnInViewer = v) },
    )
    val previewStrip = ToggleSetting(
        "previewStrip", "Preview strip", "A row of thumbnails above the buttons. Tap or drag it to jump", Page.VIEWER, true,
        listOf("strip", "filmstrip", "film strip", "thumbnails", "scrubber", "preview", "jump", "browse"),
        { it.previewStrip }, { s, v -> s.copy(previewStrip = v) },
    )
    /**
     * The one autoplay row (12-25). Muted does not start by itself while TalkBack is on or motion is reduced (the
     * phone's "Remove animations", or Animations set to Reduced here): a moving video is motion, and a TalkBack user
     * presses Play and hears it. With sound and Off are always what they say.
     */
    val videoAutoplayMode = ChoiceSetting(
        "videoAutoplayMode", "Autoplay videos",
        "Muted plays without sound and leaves your music on. It waits for a tap while TalkBack is on or animations are " +
            "reduced",
        Page.VIEWER, true,
        listOf("autoplay", "video", "play", "start", "sound", "audio", "mute", "muted", "silent", "volume"),
        listOf(Option(VideoAutoplay.OFF, "Off"), Option(VideoAutoplay.MUTED, "Muted"), Option(VideoAutoplay.WITH_SOUND, "With sound")),
        { it.videoAutoplayMode }, { s, v -> s.copy(videoAutoplayMode = v) },
    )
    /** Legacy switches [videoAutoplayMode] replaced: kept in the file and in backups for older versions, never shown. */
    val videoAutoplay = ToggleSetting(
        "videoAutoplay", "Play automatically (old)", "Replaced by Autoplay videos", Page.VIEWER, false,
        listOf("autoplay"),
        { it.videoAutoplay }, { s, v -> s.copy(videoAutoplay = v) }, hidden,
    )
    val videoMute = ToggleSetting(
        "videoMute", "Start muted (old)", "Replaced by Autoplay videos", Page.VIEWER, false,
        listOf("mute"),
        { it.videoMute }, { s, v -> s.copy(videoMute = v) }, hidden,
    )
    val videoLoop = ToggleSetting(
        "videoLoop", "Repeat", "Start a video again from the beginning at the end", Page.VIEWER, false,
        listOf("repeat", "loop", "replay", "video"),
        { it.videoLoop }, { s, v -> s.copy(videoLoop = v) },
    )
    val motionPhotoAutoplay = ToggleSetting(
        "motionPhotoAutoplay", "Play once when opened", "The moving part of a Motion Photo plays once", Page.VIEWER, false,
        listOf("motion photo", "live photo", "autoplay", "play"),
        { it.motionPhotoAutoplay }, { s, v -> s.copy(motionPhotoAutoplay = v) },
    )

    // Viewer: editing (owner request 12-25)
    val saveEditMode = ChoiceSetting(
        "saveEditMode", "When saving an edit", "What Save does in the editor. Date changes start on the same choice", Page.VIEWER, true,
        listOf("edit", "editor", "save", "copy", "replace", "overwrite", "original", "date", "exif", "metadata", "ask"),
        listOf(
            Option(SaveEditMode.ASK, "Ask every time"), Option(SaveEditMode.COPY, "Always save a copy"),
            Option(SaveEditMode.REPLACE, "Always replace the original"),
        ),
        { it.saveEditMode }, { s, v -> s.copy(saveEditMode = v) }, menu = true,
    )

    // Delete and share
    /** Android sets how long Trash keeps an item; this field is kept for old files and has no effect, so it has no row. */
    val trashRetention = IntSetting(
        "trashRetentionDays", "Keep in Trash for", "Deleted photos can be restored until then", Page.DELETE_SHARE, false,
        listOf("trash", "bin", "recycle", "delete", "restore", "days", "retention"),
        min = 1, max = 60, step = 1, live = false, unit = "days",
        format = { if (it == 1) "1 day" else "$it days" }, get = { it.trashRetentionDays }, set = { s, v -> s.copy(trashRetentionDays = v) },
        availability = hidden,
    )
    val confirmPermanentDelete = ToggleSetting(
        "confirmPermanentDelete", "Ask before deleting permanently", "Off skips the question for one item in Trash. Empty Trash always asks",
        Page.DELETE_SHARE, true, listOf("confirm", "dialog", "delete", "warning", "ask", "forever", "permanently"),
        { it.confirmPermanentDelete }, { s, v -> s.copy(confirmPermanentDelete = v) },
    )
    /** What [com.markfoundry.gallery.actions.LocationStrip] does, in words: photos and videos, GPS and place names. */
    val stripLocation = ToggleSetting(
        "stripLocationOnShare", "Remove location when sharing",
        "Shared photos and videos leave out GPS and place names; originals keep them. If one cannot be cleaned, " +
            "you see \"Location kept on 1 item\".",
        Page.DELETE_SHARE, true,
        listOf("gps", "location", "privacy", "exif", "metadata", "share", "place"),
        { it.stripLocationOnShare }, { s, v -> s.copy(stripLocationOnShare = v) },
    )

    // Privacy
    val saveRecentSearches = ToggleSetting(
        "saveRecentSearches", "Remember recent searches", "Keep your last searches on this phone", Page.PRIVACY, false,
        listOf("recent", "history", "searches", "remember", "privacy"),
        { it.saveRecentSearches }, { s, v -> s.copy(saveRecentSearches = v) },
    )

    // Private blur (statsblur, 12-25): folders are marked in the album options sheet; these two switches go with them.
    val hideRecentsPreview = ToggleSetting(
        "hideRecentsPreview", "Hide app preview in recent apps",
        "Recent apps shows a blank card for ${AppInfo.NAME}. Screenshots and screen recording stop working in the app too",
        Page.PRIVACY, true,
        listOf("recent apps", "recents", "app switcher", "overview", "preview", "screenshot", "secure", "blank", "hide", "private"),
        { it.hideRecentsPreview }, { s, v -> s.copy(hideRecentsPreview = v) },
    )
    val blurInViewer = ToggleSetting(
        "blurInViewer", "Blur also in the viewer until tapped",
        "Photos you swipe to in a blurred folder are always blurred until tapped. This blurs the one you opened too",
        Page.PRIVACY, false,
        listOf("blur", "blurred", "private", "viewer", "tap", "hide", "folder", "reveal"),
        { it.blurInViewer }, { s, v -> s.copy(blurInViewer = v) },
    )

    // The log file (12-29): what the app did, kept on this phone for whoever has to find out why a long backup stopped.
    val keepLogFile = ToggleSetting(
        "keepLogFile", "Keep a log file",
        "What ${AppInfo.NAME} did: counts, ids and reasons, never file or place names, and no error messages in a release build. It stays on this phone and keeps the last 2 MB",
        Page.PRIVACY, false,
        listOf("log", "logs", "log file", "diagnostics", "debug", "support", "troubleshoot", "report", "history", "privacy"),
        { it.keepLogFile }, { s, v -> s.copy(keepLogFile = v) },
    )

    // Smart search (owner request 12-25). The switch is the consent: nothing is indexed and no model is loaded while it
    // is off. The two indexing switches only mean something once it is on.
    private val unlessSmartOn: (AppSettings, Env) -> Availability = { s, _ ->
        if (s.smartSearchEnabled) Availability.Enabled else Availability.Disabled(SMART_OFF)
    }

    /** Why the indexing switches are greyed out. */
    const val SMART_OFF = "Turn on Smart search first."

    val smartSearchEnabled = ToggleSetting(
        "smartSearchEnabled", "Smart search", "Find photos by what is in them, like bike or Christmas tree. On this phone only",
        Page.SMART_SEARCH, true,
        listOf("smart search", "content", "objects", "things", "what is in", "recognise", "recognize", "clip", "ai", "find", "describe"),
        { it.smartSearchEnabled }, { s, v -> s.copy(smartSearchEnabled = v) },
    )
    val smartSearchCharging = ToggleSetting(
        "smartSearchCharging", "Only while charging",
        "The first scan looks at every photo and takes a while, so it waits for the charger",
        Page.SMART_SEARCH, true, listOf("charging", "charger", "battery", "power", "index", "scan", "smart search"),
        { it.smartSearchCharging }, { s, v -> s.copy(smartSearchCharging = v) }, unlessSmartOn,
    )
    val smartSearchAuto = ToggleSetting(
        "smartSearchAuto", "Keep up automatically", "New photos are added when you open Search, and once a day while the phone is idle",
        Page.SMART_SEARCH, true, listOf("automatic", "auto", "new photos", "background", "index", "keep up", "smart search"),
        { it.smartSearchAuto }, { s, v -> s.copy(smartSearchAuto = v) }, unlessSmartOn,
    )

    // Live Text (12-25): on by default, like the rest of the viewer. The index waits for the charger; the viewer reads the one
    // photo you look at. Search and indexing only mean something while Live Text itself is on.
    private val unlessLiveTextOn: (AppSettings, Env) -> Availability = { s, _ ->
        if (s.liveTextEnabled) Availability.Enabled else Availability.Disabled(LIVE_TEXT_OFF)
    }
    private val unlessLiveTextIndexOn: (AppSettings, Env) -> Availability = { s, _ ->
        when {
            !s.liveTextEnabled -> Availability.Disabled(LIVE_TEXT_OFF)
            !s.liveTextIndex -> Availability.Disabled(LIVE_TEXT_INDEX_OFF)
            else -> Availability.Enabled
        }
    }

    /** Why the Live Text switches are greyed out. */
    const val LIVE_TEXT_OFF = "Turn on Live Text first."
    const val LIVE_TEXT_INDEX_OFF = "Turn on Search text in photos first."

    val liveTextEnabled = ToggleSetting(
        "liveTextEnabled", "Live Text", "Copy and share the text you see in a photo. Printed Chinese and English, read on this phone only",
        Page.LIVE_TEXT, true,
        listOf("live text", "text in photos", "copy text", "ocr", "read text", "recognise", "recognize", "scan text", "words"),
        { it.liveTextEnabled }, { s, v -> s.copy(liveTextEnabled = v) },
    )
    val liveTextIndex = ToggleSetting(
        "liveTextIndex", "Search text in photos", "Find a photo by the words in it. Photos are read on this phone while it charges",
        Page.LIVE_TEXT, true,
        listOf("search", "text", "index", "find", "words", "live text", "screenshots", "documents"),
        { it.liveTextIndex }, { s, v -> s.copy(liveTextIndex = v) }, unlessLiveTextOn,
    )
    val liveTextCharging = ToggleSetting(
        "liveTextCharging", "Only while charging",
        "Reading every photo takes a while and uses the battery, so it waits for the charger",
        Page.LIVE_TEXT, true, listOf("charging", "charger", "battery", "power", "index", "scan", "live text"),
        { it.liveTextCharging }, { s, v -> s.copy(liveTextCharging = v) }, unlessLiveTextIndexOn,
    )

    // App icon (26 Dec): which launcher icon shows. An opt-in: Dark is the icon that ships; once a phone is on it, nothing switches. No look or style pins it
    // (applying one must never change the icon), and the row is never disabled: the phone's launcher cannot be asked.
    val appIcon = ChoiceSetting(
        "appIcon", "App icon",
        "Changes when you leave the app, and the launcher may take a moment. Some launchers remove the icon from the home screen when it changes: " +
            "put it back from the app list. A one-colour themed icon (Android 13 and later) follows the wallpaper instead",
        Page.THEME, true,
        listOf("icon", "launcher", "logo", "home screen", "app list", "dark", "light", "theme", "night", "match", "phone", "system", "themed"),
        listOf(Option(AppIconChoice.DARK, "Dark"), Option(AppIconChoice.LIGHT, "Light"), Option(AppIconChoice.SYSTEM, "Match phone theme")),
        { it.appIcon }, { s, v -> s.copy(appIcon = v) },
    )

    // People and Vault keep their own state (People's consent file, the Vault's config and keys), and turning them
    // on or off has its own screens (consent, delete face data, PIN). These copies are not read: no row.
    val peopleEnabled = ToggleSetting(
        "peopleEnabled", "People", "Group photos by face, on this phone only", Page.PEOPLE, false,
        listOf("people", "faces", "face", "grouping", "persons"),
        { it.peopleEnabled }, { s, v -> s.copy(peopleEnabled = v) }, hidden,
    )
    val vaultLockAfter = ChoiceSetting(
        "vaultLockAfterSec", "Auto-lock", "When the Vault locks again after you leave it", Page.VAULT, false,
        listOf("vault", "lock", "timeout", "private", "pin"),
        listOf(Option(0, "Immediately"), Option(30, "After 30 seconds"), Option(60, "After 1 minute"), Option(300, "After 5 minutes")),
        { it.vaultLockAfterSec }, { s, v -> s.copy(vaultLockAfterSec = v) }, hidden,
    )
    val vaultBiometric = ToggleSetting(
        "vaultBiometric", "Unlock the Vault with fingerprint or face", "Your PIN always works too", Page.VAULT, false,
        listOf("vault", "biometric", "fingerprint", "face unlock", "pin"),
        { it.vaultBiometric }, { s, v -> s.copy(vaultBiometric = v) }, hidden,
    )

    val settings: List<Setting<*>> = listOf(
        settingsAdvanced,
        look, uiStyle, columnsPortrait, columnsLandscape, spacing, tileCorner, gridEdge, tileShape,
        headerStyle, headerSerif, stickyHeaders, videoBadge, favoriteBadge, badgeStyle,
        density, navBarStyle, navLabels, hideBarsOnScroll, memoriesStrip,
        themeMode, amoled, dynamicColor, accent, neutralSurfaces, textScale, motion, haptics,
        grouping, sortKey, sortDescending, gridDirection, hideScreenshots, pinchToZoom, autoGroupingOnZoom, fastScroller, dragSelect, startTab,
        viewerBackground, tapToHideUi, swipeDownToClose, viewerInfoOnSwipeUp, previewStrip, doubleTapZoom, keepScreenOn,
        videoAutoplayMode, videoAutoplay, videoMute, videoLoop, motionPhotoAutoplay, saveEditMode,
        trashRetention, confirmPermanentDelete, stripLocation,
        saveRecentSearches,
        peopleEnabled, vaultLockAfter, vaultBiometric,
        smartSearchEnabled, smartSearchCharging, smartSearchAuto,
        // Private blur (statsblur): additive, at the end.
        hideRecentsPreview, blurInViewer,
        liveTextEnabled, liveTextIndex, liveTextCharging,
        // Backup marks (12-31): additive, at the end.
        backupMarks,
        appIcon,
        keepLogFile,
    )

    object Cards {
        val lookLink = CardEntry(
            "lookLink", "App look controls the tile size, shape and headers", "Open App look", Page.GRID,
            listOf("tile", "size", "look"),
        )
        val trashFirst = CardEntry(
            "trashFirst", "Deleted items go to Trash first. Always.", "There is no setting that skips Trash", Page.DELETE_SHARE,
            listOf("trash", "bin", "recycle", "delete", "restore", "undo"),
        )
        val openTrash = CardEntry(
            "openTrash", "Open Trash", "See and restore deleted items", Page.DELETE_SHARE,
            listOf("trash", "bin", "restore", "deleted"), needsRoutes = true,
        )
        val freeUpSpace = CardEntry(
            "freeUpSpace", "Free up space", "Backed-up photos, duplicates, similar shots and large files", Page.DELETE_SHARE,
            listOf("cleanup", "clean", "storage", "space", "duplicates", "large", "free up", "backed up", "backup", "drive", "remove", "trash"), needsRoutes = true,
        )
        val mediaManagement = CardEntry(
            "mediaManagement", "Media management", "Move to Trash and edit without a prompt for every photo", Page.DELETE_SHARE,
            listOf("manage media", "special access", "prompt", "dialog", "permission"),
        )
        val internetUse = CardEntry(
            "internetUse", "Internet use", "To download model files you choose, and for a cloud backup and share links you set up and allow. Nothing else", Page.PRIVACY,
            listOf("internet", "network", "offline", "online", "analytics", "tracking", "ads", "cloud", "bucket", "connect", "permission"),
        )
        // Model downloads (owner decision 12-25). Their state is the consent file (ml/ModelConsent), not AppSettings, so a
        // restored settings backup can never turn a download on.
        val allowDownloads = CardEntry(
            "allowDownloads", "Allow model downloads", "Off: ${AppInfo.NAME} asks before each download. On: it downloads the models its features need without asking",
            Page.PRIVACY,
            listOf("download", "downloads", "model", "models", "consent", "allow", "internet", "network", "ask", "smart search", "live text", "cutout"),
        )
        val downloadOnMobile = CardEntry(
            "downloadOnMobile", "Download on mobile data", "Off: downloads wait for Wi-Fi", Page.PRIVACY,
            listOf("mobile data", "cellular", "wifi", "wi-fi", "metered", "data plan", "download", "network"),
        )
        val downloadedModels = CardEntry(
            "downloadedModels", "Downloaded models", "Each model, its size, and Delete", Page.PRIVACY,
            listOf("models", "delete models", "storage", "size", "space", "remove", "download", "clip", "ocr", "u2net"),
        )
        val permissions = CardEntry(
            "permissions", "Permissions ${AppInfo.NAME} asks for", "Each one, its state and why", Page.PRIVACY,
            listOf("permission", "access", "photos", "videos", "location", "selected", "allow", "library"),
        )
        val onDevice = CardEntry(
            "onDevice", "On this phone only", "Face data, the Vault and settings, with their sizes", Page.PRIVACY,
            listOf("storage", "data", "face data", "vault", "size", "backup", "stored"),
        )
        val clearRecentSearches = CardEntry(
            "clearRecentSearches", "Clear recent searches", "Removes the searches kept on this phone", Page.PRIVACY,
            listOf("recent", "history", "searches", "clear", "forget"), simple = false,
        )
        // index3: design 5.44, Privacy > Advanced.
        val rebuildIndex = CardEntry(
            "rebuildIndex", "Rebuild library index", "Reads every photo and video again. Photos are not changed", Page.PRIVACY,
            listOf("index", "rebuild", "library", "missing", "refresh", "reload", "cache", "dates"), simple = false,
        )
        val backup = CardEntry(
            "backup", "Save or restore a settings file", "Look, theme, grid, viewer and delete options. Never photos", Page.BACKUP,
            listOf("backup", "back up settings", "settings file", "restore", "export", "import", "file", "json", "save", "load", "transfer", "new phone"),
        )
        val resetAll = CardEntry(
            "resetAll", "Reset all settings", "Back to how the app came", Page.BACKUP,
            listOf("defaults", "factory", "reset", "clear", "start over"),
        )
        val about = CardEntry(
            "about", "About ${AppInfo.NAME}", "Version, licence and the working name", Page.ABOUT,
            listOf("version", "build", "licence", "license", "polyform", "name", "copyright", "about"),
        )
        // The app tour (setupdl): a few tips, replayed from here; the first run only offers it on the Photos grid.
        val takeTour = CardEntry(
            "takeTour", "Take the tour", "A few tips, about 20 seconds", Page.ABOUT,
            listOf("tour", "tips", "walkthrough", "guide", "help", "how to", "intro", "welcome", "lift", "zoom", "vault"), needsRoutes = true,
        )
        val licences = CardEntry(
            "licences", "Licences", "The libraries inside the app", Page.ABOUT,
            listOf("licence", "license", "open source", "libraries", "third party", "credits"),
        )
        val licenceTexts = CardEntry(
            "licenceTexts", "Licence texts", "Each library, who made it, and its licence in full", Page.LICENCES,
            listOf("apache", "mit", "bsd", "bouncy castle", "protobuf", "notice", "licence text", "license text"),
        )
        // Smart search (owner request 12-25): what it is, the model files, the index.
        val smartAbout = CardEntry(
            "smartAbout", "What Smart search does", "Finds photos by what is in them, on this phone, in English", Page.SMART_SEARCH,
            listOf("smart search", "english", "how it works", "privacy", "on device"),
        )
        val smartModels = CardEntry(
            "smartModels", "Model files", "Add or remove the 150 MB of files Smart search needs", Page.SMART_SEARCH,
            listOf("model", "files", "install", "add", "remove", "clip", "onnx", "smart search"),
        )
        val smartIndex = CardEntry(
            "smartIndex", "Index", "Progress, Scan now, Pause and Delete the index", Page.SMART_SEARCH,
            listOf("index", "scan", "scan now", "progress", "pause", "delete", "rebuild", "smart search"),
        )
        // Private blur (statsblur): the marked folders, and showing them for this session.
        val privateFolders = CardEntry(
            "privateFolders", "Blurred folders", "Folders whose thumbnails are blurred: show them for now, or unblur one", Page.PRIVACY,
            listOf("blur", "blurred", "private", "folders", "hide", "reveal", "thumbnails", "unblur"),
        )
        // Live Text (12-25): what it does and does not read, and the text index.
        val liveTextAbout = CardEntry(
            "liveTextAbout", "What Live Text does", "Copy text from a photo and search the text in photos, on this phone, in Chinese and English", Page.LIVE_TEXT,
            listOf("live text", "ocr", "chinese", "english", "handwriting", "hindi", "how it works", "privacy", "on device"),
        )
        val liveTextIndexCard = CardEntry(
            "liveTextIndexCard", "Text index", "Progress, Scan now, Pause and Delete the text index", Page.LIVE_TEXT,
            listOf("index", "scan", "scan now", "progress", "pause", "delete", "rebuild", "live text", "text"),
        )
        val liveTextModel = CardEntry(
            "liveTextModel", "Model files", "Download the 16 MB of model files Live Text reads with", Page.LIVE_TEXT,
            listOf("model", "files", "download", "ocr", "onnx", "live text", "15 mb", "install"),
        )
        // The log file's two buttons (12-29): the switch above them is a setting.
        val logFile = CardEntry(
            "logFile", "Share or clear the log", "Send the log file to someone, or delete it from this phone", Page.PRIVACY,
            listOf("log", "logs", "log file", "share", "send", "clear", "delete", "support", "diagnostics"), simple = false,
        )
        val all = listOf(
            lookLink, trashFirst, openTrash, freeUpSpace, mediaManagement, internetUse, allowDownloads, downloadOnMobile, downloadedModels, permissions, onDevice,
            clearRecentSearches, backup, resetAll, about, takeTour, licences, licenceTexts, rebuildIndex,
            smartAbout, smartModels, smartIndex,
            privateFolders,
            liveTextAbout, liveTextIndexCard, liveTextModel,
            logFile,
        )
    }

    val entries: List<Entry> = settings + Cards.all

    fun byKey(key: String): Setting<*>? = settings.firstOrNull { it.key == key }

    fun entry(key: String): Entry? = entries.firstOrNull { it.key == key }

    fun visible(entry: Entry, s: AppSettings, env: Env): Boolean = when (entry) {
        is Setting<*> -> entry.availability(s, env) != Availability.Hidden
        is CardEntry -> !entry.needsRoutes || env.canOpenRoutes
    }

    /** How many settings on [page] differ from the defaults. */
    fun changedCount(page: Page, s: AppSettings): Int = settings.count { it.page == page && it.isChanged(s) }

    /**
     * Every word of [query] must match somewhere (title, keywords, summary, option names, page). Ignores Simple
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
    @Synchronized
    private fun score(e: Entry, terms: List<String>): Int? {
        val text = searchText.getOrPut(e.key) {
            val extra = (e as? Setting<*>)?.extraSearchText.orEmpty() + e.summary + e.page.title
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
