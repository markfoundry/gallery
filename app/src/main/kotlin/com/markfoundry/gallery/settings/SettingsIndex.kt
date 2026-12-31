package com.markfoundry.gallery.settings

import com.markfoundry.gallery.AppInfo

/**
 * How the settings pages are laid out (design 5.38 to 5.45): each page is groups of entries, an optional label above
 * each group. The registry says what a setting is; this says where it sits. Pure Kotlin so the layout, the search
 * breadcrumbs, the summaries and the Custom rule are unit tested.
 */
object SettingsIndex {
    /** One segmented group on a page. [label] is the small heading above it, and the second part of a breadcrumb. */
    data class Group(val label: String?, val keys: List<String>)

    /** A visible group, with the entries left after Simple mode and availability are applied. */
    data class Shown(val group: Group, val entries: List<Entry>)

    private val r = SettingsRegistry
    private val c = SettingsRegistry.Cards

    private fun g(label: String?, vararg entries: Entry) = Group(label, entries.map { it.key })

    /** The pages that list entries. HOME, PEOPLE and VAULT have none: home is drawn on its own, the others are links. */
    val layout: Map<Page, List<Group>> = linkedMapOf(
        Page.LOOK to listOf(
            g(null, r.look),
            // Its own group: the look picker draws its group alone (DESIGN-DOT 5, "Style: Standard / Dot" under it).
            g(null, r.uiStyle),
            g("Tiles", r.columnsPortrait, r.columnsLandscape, r.spacing, r.tileCorner, r.gridEdge, r.tileShape),
            g("Headers", r.headerStyle, r.headerSerif, r.stickyHeaders),
            g("Badges", r.videoBadge, r.favoriteBadge, r.badgeStyle),
            g("Bar and layout", r.density, r.navBarStyle, r.navLabels, r.hideBarsOnScroll, r.memoriesStrip),
        ),
        Page.THEME to listOf(
            g(null, r.themeMode, r.amoled),
            g("Colour", r.dynamicColor, r.accent, r.neutralSurfaces),
            g("Text and motion", r.textScale, r.motion, r.haptics),
            g(null, r.appIcon),
        ),
        Page.GRID to listOf(
            g(null, r.grouping, r.sortKey, r.sortDescending, r.gridDirection, r.hideScreenshots),
            g(null, r.pinchToZoom, r.autoGroupingOnZoom, r.fastScroller, r.dragSelect, r.startTab),
            g(null, r.backupMarks),
            g(null, c.lookLink),
        ),
        Page.VIEWER to listOf(
            g(null, r.viewerBackground, r.tapToHideUi, r.swipeDownToClose, r.viewerInfoOnSwipeUp, r.previewStrip, r.doubleTapZoom, r.keepScreenOn),
            // The legacy videoAutoplay and videoMute switches have no row: this one replaced both.
            g("Video", r.videoAutoplayMode, r.videoLoop),
            g("Motion Photos", r.motionPhotoAutoplay),
            g("Editing", r.saveEditMode),
        ),
        Page.DELETE_SHARE to listOf(
            g(null, c.trashFirst),
            g(null, r.trashRetention, r.confirmPermanentDelete),
            // Links with an icon well are a group of their own: one text start per group (see [iconWellCards]).
            g(null, c.openTrash, c.freeUpSpace),
            g("Sharing", r.stripLocation),
            g(null, c.mediaManagement),
        ),
        Page.PRIVACY to listOf(
            g(null, c.internetUse),
            g("Model downloads", c.allowDownloads, c.downloadOnMobile),
            g("Downloaded models", c.downloadedModels),
            g("Permissions ${AppInfo.NAME} asks for", c.permissions),
            g("On this phone only", c.onDevice),
            g("Search", r.saveRecentSearches, c.clearRecentSearches),
            g("Library index", c.rebuildIndex),
            // Private blur (statsblur): additive, at the end.
            g("Blurred folders", c.privateFolders),
            g(null, r.blurInViewer),
            g("App switcher", r.hideRecentsPreview),
            g("Log file", r.keepLogFile, c.logFile),
        ),
        Page.SMART_SEARCH to listOf(
            g(null, c.smartAbout),
            g(null, r.smartSearchEnabled),
            g(null, c.smartModels),
            g(null, c.smartIndex),
            g("Indexing", r.smartSearchCharging, r.smartSearchAuto),
        ),
        Page.LIVE_TEXT to listOf(
            g(null, c.liveTextAbout),
            g(null, c.liveTextModel),
            g(null, r.liveTextEnabled),
            g("Search", r.liveTextIndex, r.liveTextCharging),
            g(null, c.liveTextIndexCard),
        ),
        Page.BACKUP to listOf(g(null, c.backup), g(null, c.resetAll)),
        Page.ABOUT to listOf(g(null, c.about), g(null, c.takeTour), g(null, c.licences)),
        Page.LICENCES to listOf(g(null, c.licenceTexts)),
    )

    /**
     * The cards whose row draws an icon well (SettingsPages.CardRow). One text start per group: the rows of a group either
     * all have a well or none does, so a switch never sits above a link whose title starts further in. A page that needs
     * both puts them in two groups; SettingsIndexTest holds the layout to this.
     */
    val iconWellCards: Set<String> = setOf(c.trashFirst, c.openTrash, c.freeUpSpace, c.mediaManagement, c.allowDownloads, c.downloadOnMobile).map { it.key }.toSet()

    private val groupOf: Map<String, Pair<Page, Group>> = buildMap {
        for ((page, groups) in layout) for (group in groups) for (key in group.keys) put(key, page to group)
    }

    /** The page an entry is shown on (its registry page; the layout test keeps the two in step). */
    fun pageOf(key: String): Page? = groupOf[key]?.first ?: SettingsRegistry.entry(key)?.page

    /** "Viewer > Video" for a search result, or just the page. */
    fun breadcrumb(key: String): String {
        val (page, group) = groupOf[key] ?: return SettingsRegistry.entry(key)?.page?.title.orEmpty()
        return if (group.label != null) "${page.title} > ${group.label}" else page.title
    }

    /**
     * The groups [page] shows: Simple mode drops the advanced entries, unless one of them is [reveal] (the row a search
     * result opened, shown without switching the mode). Empty groups are left out.
     */
    fun shown(page: Page, s: AppSettings, env: Env, advanced: Boolean, reveal: String? = null): List<Shown> =
        layout[page].orEmpty().mapNotNull { group ->
            val entries = group.keys
                .mapNotNull { SettingsRegistry.entry(it) }
                .filter { (advanced || it.simple || it.key == reveal) && SettingsRegistry.visible(it, s, env) }
            if (entries.isEmpty()) null else Shown(group, entries)
        }

    /** Keys a Look pins: editing one by hand in Settings makes the look Custom (design 3 and 5.39). */
    val lookKeys: Set<String> = LookPresets.of(Look.CLASSIC)!!.keys

    /**
     * The change a Settings control makes: [setting] set to [value], and the look marked Custom when the setting is
     * one a Look pins (columns included, unlike a pinch on the grid). The store's normalize then names a preset again
     * if the values match one exactly.
     */
    fun <T> change(setting: Setting<T>, value: T): (AppSettings) -> AppSettings = { s ->
        val next = setting.set(s, value)
        if (next != s && setting.key in lookKeys) LookPresets.customized(next) else next
    }

    /** Long press, "Reset to default": the same rule as [change]. */
    fun <T> resetChange(setting: Setting<T>): (AppSettings) -> AppSettings = { s ->
        val next = setting.reset(s)
        if (next != s && setting.key in lookKeys && setting !is LookSetting) LookPresets.customized(next) else next
    }

    /** "Custom (based on Classic)", or the look's name. */
    fun lookName(s: AppSettings): String = when (s.look) {
        Look.CUSTOM -> "Custom (based on ${LookPresets.of(s.lookBase)?.title ?: "Classic"})"
        else -> LookPresets.of(s.look)?.title ?: "Custom"
    }

    /** The accent's name, "Wallpaper colours" while those are on, or "Dot style" while Dot overrides both. */
    fun colourName(s: AppSettings, env: Env): String = when {
        s.uiStyle == UiStyle.DOT -> "Dot style"
        env.sdk >= 31 && s.dynamicColor -> "Wallpaper colours"
        else -> r.accent.format(s.accent)
    }

    /** What a feature that is switched on says on the home screen while its model files are not on the phone. */
    const val NEEDS_DOWNLOAD = "Needs a download"
    const val DOWNLOADING_MODEL = "Downloading model files"
    const val COPYING_MODEL = "Copying model files"

    /** [ready] while the files are in place or not read yet; else what is missing or under way. */
    private fun withModel(model: ModelHome, ready: String): String = when (model) {
        ModelHome.MISSING -> NEEDS_DOWNLOAD
        ModelHome.DOWNLOADING -> DOWNLOADING_MODEL
        ModelHome.COPYING -> COPYING_MODEL
        ModelHome.UNKNOWN, ModelHome.READY -> ready
    }

    /** "Newest first", "Z to A" or "Largest first": the descending switch names what it does for the sort key. */
    fun descendingTitle(key: SortKey): String = when (key) {
        SortKey.TAKEN, SortKey.ADDED, SortKey.MODIFIED -> "Newest first"
        SortKey.NAME -> "Z to A"
        SortKey.SIZE -> "Largest first"
    }

    /**
     * The line under each scroll direction choice (Settings > Grid and the header menu). It follows the sort, so it
     * stays true with "Newest first" off or a name or size sort: the list's first item sits at the grid's start edge.
     */
    fun directionLine(direction: GridDirection, key: SortKey, descending: Boolean): String {
        val bottomUp = direction == GridDirection.BOTTOM_UP
        val edge = if (bottomUp) "bottom" else "top"
        val way = if (bottomUp) "up" else "down"
        return when (key) {
            SortKey.TAKEN, SortKey.ADDED, SortKey.MODIFIED -> when {
                !descending -> "Oldest at the $edge. Scroll $way for newer photos."
                bottomUp -> "Newest at the bottom. Scroll up to go back in time."
                else -> "Newest at the top. Scroll down to go back in time."
            }
            SortKey.NAME -> "${if (descending) "Z" else "A"} at the $edge. Scroll $way for the rest."
            SortKey.SIZE -> "${if (descending) "Largest" else "Smallest"} at the $edge. Scroll $way for the rest."
        }
    }

    /**
     * The live summary under a page's row on the home screen (design 5.38: generated from values, never static).
     * [privacy] is the Privacy line, which follows the installed app's permissions and the download consent
     * ([PrivacyReport.summary]); it is "Model downloads off" until the user allows one. [smart] and [liveText]: where the model
     * files of those two features stand; a switch that is on without them says what is missing or under way, not "On".
     */
    fun summary(
        page: Page,
        s: AppSettings,
        env: Env,
        privacy: String = "Model downloads off",
        smart: ModelHome = ModelHome.READY,
        liveText: ModelHome = ModelHome.READY,
    ): String = when (page) {
        Page.LOOK -> lookName(s)
        Page.THEME -> buildString {
            append(r.themeMode.label(s)).append(", ").append(colourName(s, env))
            if (s.amoled && r.amoled.availability(s, env) == Availability.Enabled) append(", pure black")
        }
        Page.GRID -> buildString {
            append("${s.columnsPortrait} columns, ")
            if (s.sortKey == SortKey.TAKEN) append("by ${r.grouping.label(s).lowercase()}") else append("sorted by ${r.sortKey.label(s).lowercase()}")
            if (s.hideScreenshots) append(", no screenshots")
            if (s.gridDirection == GridDirection.BOTTOM_UP) append(", bottom to top")
        }
        Page.VIEWER -> "${r.viewerBackground.label(s)} background" + when (s.videoAutoplayMode) {
            VideoAutoplay.OFF -> ""
            VideoAutoplay.MUTED -> ", videos play muted"
            VideoAutoplay.WITH_SOUND -> ", videos play with sound"
        }
        Page.DELETE_SHARE -> "Trash first, location " + if (s.stripLocationOnShare) "removed when sharing" else "kept when sharing"
        Page.PRIVACY -> privacy
        Page.BACKUP -> "Save or restore a settings file"
        Page.SMART_SEARCH -> if (!s.smartSearchEnabled) "Off" else withModel(smart, "On, finds photos by what is in them")
        Page.LIVE_TEXT -> if (!s.liveTextEnabled) "Off" else withModel(liveText, if (s.liveTextIndex) "On, copy text and search it" else "On, copy text from a photo")
        Page.HOME, Page.PEOPLE, Page.VAULT, Page.ABOUT, Page.LICENCES -> ""
    }
}
