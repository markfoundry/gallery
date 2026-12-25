package com.markfoundry.gallery.domain

import org.json.JSONObject

/** What kind of item a keyword or a type chip asks for. */
enum class MediaKind(val label: String) {
    PHOTO("Photos"),
    VIDEO("Videos"),
    SCREENSHOT("Screenshots"),
    FAVORITE("Favorites"),
    LARGE("Large files"),
}

/** The filter sheet's size row (design 5.22). Decimal units, like the sizes the app shows. */
enum class SizeFilter(val label: String, val minBytes: Long) {
    ANY("Any", 0),
    OVER_10_MB("> 10 MB", 10_000_000),
    OVER_100_MB("> 100 MB", 100_000_000),
}

/** One active filter, as an input chip under the search bar: tapping its close icon leaves [without]. */
data class ActiveFilter(val key: String, val label: String, val description: String, val without: SearchFilters)

/**
 * Everything chosen with chips and the filter sheet. Type chips are a multi-select: Photos and Videos together mean
 * both, while Screenshots and Favorites narrow whatever else is chosen.
 */
data class SearchFilters(
    val kinds: Set<MediaKind> = emptySet(),
    val date: DateFilter? = null,
    /** An album key, or null for every folder. */
    val folder: String? = null,
    val fileSize: SizeFilter = SizeFilter.ANY,
) {
    val active: Boolean get() = kinds.isNotEmpty() || date != null || folder != null || fileSize != SizeFilter.ANY

    fun toggle(kind: MediaKind): SearchFilters = copy(kinds = if (kind in kinds) kinds - kind else kinds + kind)

    /** Picking the chosen date again clears it. */
    fun toggle(filter: DateFilter): SearchFilters = copy(date = if (date == filter) null else filter)

    /** [folderName] gives the label for the folder term. */
    fun terms(folderName: (String) -> String = { it }): List<Term> = buildList {
        MediaKind.entries.filter { it in kinds }.forEach { add(Term.Kind(it)) }
        date?.let { add(Term.Date(it)) }
        folder?.let { add(Term.Folder(it, folderName(it))) }
        if (fileSize != SizeFilter.ANY) add(Term.MinSize(fileSize.minBytes))
    }

    /** The input chips, in a stable order: types, date, folder, size. */
    fun chips(folderName: (String) -> String = { it }): List<ActiveFilter> = buildList {
        for (k in MediaKind.entries.filter { it in kinds }) add(ActiveFilter("k:${k.name}", k.label, "${k.label}, type", copy(kinds = kinds - k)))
        date?.let { add(ActiveFilter("date", it.label, "${it.label}, date", copy(date = null))) }
        folder?.let {
            val name = folderName(it)
            val kind = if (VirtualAlbums.isKey(it)) "album" else "folder"
            add(ActiveFilter("folder", name, "$name, $kind", copy(folder = null)))
        }
        if (fileSize != SizeFilter.ANY) add(ActiveFilter("size", fileSize.label, "Larger than ${fileSize.label.removePrefix("> ")}", copy(fileSize = SizeFilter.ANY)))
    }

    /** One line for saved state; [decode] reads it back. */
    fun encode(): String = listOf(
        kinds.sortedBy { it.ordinal }.joinToString(",") { it.name },
        date?.let(DateQuery::encode).orEmpty(),
        folder.orEmpty(),
        fileSize.name,
    ).joinToString(SEP)

    companion object {
        private const val SEP = "\u001f"

        /** Type chips, in the order the design lists them. Motion and Edited are left out: nothing marks them yet. */
        val typeChips = listOf(MediaKind.PHOTO, MediaKind.VIDEO, MediaKind.SCREENSHOT, MediaKind.FAVORITE)

        /** Never throws: unreadable parts are left unset. */
        fun decode(text: String?): SearchFilters {
            val parts = text?.split(SEP) ?: return SearchFilters()
            return SearchFilters(
                kinds = parts.getOrNull(0).orEmpty().split(',').mapNotNull { n -> MediaKind.entries.firstOrNull { it.name == n } }.toSet(),
                date = DateQuery.decode(parts.getOrNull(1)?.ifEmpty { null }),
                folder = parts.getOrNull(2)?.ifEmpty { null },
                fileSize = SizeFilter.entries.firstOrNull { it.name == parts.getOrNull(3) } ?: SizeFilter.ANY,
            )
        }
    }
}

/**
 * The Search screen's own small state on disk: whether the "Set up People" card (design 5.21) and the Smart search hint
 * were closed for good. The Smart search key was added later without a version bump: a file without it reads false.
 */
data class SearchPrefs(val peopleCardDismissed: Boolean = false, val smartHintDismissed: Boolean = false) {
    fun toJson(): String = JSONObject().put("version", 1)
        .put("peopleCardDismissed", peopleCardDismissed)
        .put("smartHintDismissed", smartHintDismissed)
        .toString()

    companion object {
        /** Never throws: a missing or broken file is the defaults. */
        fun fromJson(text: String?): SearchPrefs = try {
            val o = JSONObject(text ?: return SearchPrefs())
            SearchPrefs(peopleCardDismissed = o.optBoolean("peopleCardDismissed", false), smartHintDismissed = o.optBoolean("smartHintDismissed", false))
        } catch (_: Exception) {
            SearchPrefs()
        }
    }
}
