package com.markfoundry.gallery.ui.cleanup

import androidx.compose.runtime.Immutable
import com.markfoundry.gallery.data.CleanupReport
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.ScanPhase
import com.markfoundry.gallery.data.ScanProgress
import com.markfoundry.gallery.data.drive.TreeIds
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BlurScore
import com.markfoundry.gallery.domain.BlurryItem
import com.markfoundry.gallery.domain.CleanupFormat
import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.domain.CleanupLists
import com.markfoundry.gallery.domain.DatePatterns
import com.markfoundry.gallery.domain.DateSkeleton
import com.markfoundry.gallery.domain.DuplicateSet
import com.markfoundry.gallery.domain.Duplicates
import com.markfoundry.gallery.domain.LargeSort
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.domain.ScreenshotAge
import com.markfoundry.gallery.domain.SimilarSet
import com.markfoundry.gallery.domain.Trash
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

// The Cleanup screens' logic (design 5.34 to 5.36), kept free of Compose so it is unit-tested on the JVM.

/** Where an overview row is: still being checked, finished with nothing, or finished with something to review. */
enum class RowStatus { CHECKING, EMPTY, READY }

/**
 * One overview row (5.34). [count] is "214 items" / "96 sets" / "38 videos"; [bytes] what removing the suggestions
 * frees; [preview] up to two items for the thumbnails; [progress] 0 to 1 while checking, null when not known yet.
 */
@Immutable
data class OverviewRow(
    val kind: CleanupKind,
    val status: RowStatus,
    val count: String,
    val bytes: Long,
    val preview: List<MediaItem>,
    val progress: Float?,
) {
    /** "214 items, 1.1 GB", "Checking…", "Nothing found". */
    fun supporting(locale: Locale = Locale.getDefault()): String = when (status) {
        RowStatus.CHECKING -> "Checking…"
        RowStatus.EMPTY -> "Nothing found"
        RowStatus.READY -> "$count, ${CleanupFormat.size(bytes, locale)}"
    }

    /** TalkBack: "Duplicates, 214 items, 1.1 gigabytes". */
    fun spoken(locale: Locale = Locale.getDefault()): String = when (status) {
        RowStatus.READY -> "${kind.title}, $count, ${CleanupFormat.spokenSize(bytes, locale)}"
        else -> "${kind.title}, ${supporting(locale)}"
    }
}

object CleanupOverview {
    fun rows(report: CleanupReport?, progress: ScanProgress?, locale: Locale = Locale.getDefault()): List<OverviewRow> =
        CleanupKind.entries.map { kind ->
            if (report == null || kind !in report.ready) {
                OverviewRow(kind, RowStatus.CHECKING, "", 0, emptyList(), progressOf(kind, progress))
            } else {
                val (count, n) = countOf(kind, report, locale)
                OverviewRow(kind, if (n == 0) RowStatus.EMPTY else RowStatus.READY, count, bytesOf(kind, report), previewOf(kind, report), 1f)
            }
        }

    /** How far the work a [kind] waits for has gone: duplicates finish with the exact pass, similar and blurry with the second. */
    fun progressOf(kind: CleanupKind, progress: ScanProgress?): Float? {
        val p = progress ?: return null
        val waitsFor = if (kind == CleanupKind.DUPLICATES) ScanPhase.EXACT else ScanPhase.SIMILAR
        return when {
            p.phase.ordinal > waitsFor.ordinal -> 1f
            p.phase.ordinal < waitsFor.ordinal -> 0f
            p.total <= 0 -> null
            else -> (p.done.toFloat() / p.total).coerceIn(0f, 1f)
        }
    }

    /** What removing the suggestions in [kind] frees: the copies and the non-best shots of sets, whole lists otherwise. */
    fun bytesOf(kind: CleanupKind, report: CleanupReport): Long = when (kind) {
        CleanupKind.DUPLICATES -> report.duplicates.sumOf { it.reclaimBytes }
        CleanupKind.SIMILAR -> report.similar.sumOf { it.reclaimBytes }
        CleanupKind.SCREENSHOTS -> report.screenshots.sumOf { it.sizeBytes }
        CleanupKind.LARGE -> report.large.sumOf { it.sizeBytes }
        CleanupKind.BLURRY -> report.blurry.sumOf { it.item.sizeBytes }
    }

    /** The row's count text and the number behind it. */
    private fun countOf(kind: CleanupKind, report: CleanupReport, locale: Locale): Pair<String, Int> = when (kind) {
        // The copies that would go, not every item of every set: the size beside it is what those copies free ("2 extra copies, 108 KB").
        CleanupKind.DUPLICATES -> report.duplicates.sumOf { it.others.size }.let { CleanupFormat.count(it, "extra copy", "extra copies", locale) to it }
        CleanupKind.SIMILAR -> report.similar.size.let { CleanupFormat.count(it, "set", "sets", locale) to it }
        // The same words as the list's own subtitle ("2 photos, 33 KB").
        CleanupKind.SCREENSHOTS -> CleanupText.mediaCount(report.screenshots, locale) to report.screenshots.size
        CleanupKind.LARGE -> CleanupText.mediaCount(report.large, locale) to report.large.size
        CleanupKind.BLURRY -> report.blurry.size.let { CleanupFormat.count(it, "item", "items", locale) to it }
    }

    private fun previewOf(kind: CleanupKind, report: CleanupReport): List<MediaItem> = when (kind) {
        CleanupKind.DUPLICATES -> report.duplicates.firstOrNull()?.items.orEmpty()
        CleanupKind.SIMILAR -> report.similar.firstOrNull()?.items.orEmpty()
        CleanupKind.SCREENSHOTS -> report.screenshots
        CleanupKind.LARGE -> report.large
        CleanupKind.BLURRY -> report.blurry.map { it.item }
    }.take(PREVIEW_COUNT)

    /** The segments of the summary bar: one per finished category with something in it, in row order. */
    fun segments(report: CleanupReport?): List<Pair<CleanupKind, Long>> =
        if (report == null) emptyList() else CleanupKind.entries.filter { it in report.ready }.map { it to bytesOf(it, report) }.filter { it.second > 0 }

    /**
     * The summary card above the rows (design 5.34). The big number is [CleanupReport.total] (what the pre-selected duplicate copies free, or
     * everything found when nothing is pre-selected). [Hero.moreBytes] is what else could go, **each item once**: [CleanupReport.upToBytes] less
     * the number. The lists overlap (Blurry and Large files hold duplicate copies, keepers, screenshots and similar shots too), so the sum of the
     * lists' own totals, which the bar draws, is not it: a 300 MB video saved twice is 300 MB to free, not 900.
     */
    fun hero(report: CleanupReport?): Hero {
        if (report == null || !report.complete) return Hero(checking = true, preselected = true, bytes = 0, moreBytes = 0)
        val total = report.total
        val more = if (total.preselected) (report.upToBytes - report.defaultBytes).coerceAtLeast(0L) else 0L
        return Hero(checking = false, preselected = total.preselected, bytes = total.bytes, moreBytes = more)
    }

    /**
     * The line of the Free up space card: its own [status] when it has one; otherwise, when no backup is chosen or it goes to a folder on
     * this phone, where things stand. [backup] null means the backup is not read yet, and then the
     * card says nothing rather than something that may be wrong a moment later.
     */
    fun freeUpLine(status: String?, backup: BackupConfig?): String? = status ?: when {
        backup == null -> null
        // A bucket has Free up space of its own: the card says nothing until it has numbers.
        backup.isCloud -> null
        backup.treeUri == null -> NEEDS_DRIVE
        TreeIds.isPhoneStorage(backup.treeUri) -> NEEDS_DRIVE_NOT_PHONE
        else -> null
    }

    /** Free up space only moves photos that have a checked copy, on a drive or in the cloud. */
    const val NEEDS_DRIVE = "Needs a backup first"

    /** A folder on this phone's own storage is refused (a copy there does not free space), so the card says why it cannot start. */
    const val NEEDS_DRIVE_NOT_PHONE = "Needs a drive or card, not this phone"

    /** Everything finished and nothing found anywhere: the "Nothing to clean up" state. */
    fun nothingAtAll(report: CleanupReport?): Boolean =
        report != null && report.complete && report.duplicates.isEmpty() && report.similar.isEmpty() &&
            report.screenshots.isEmpty() && report.large.isEmpty() && report.blurry.isEmpty()

    private const val PREVIEW_COUNT = 2
}

/** The Dot legend of the summary card: one name per dot row. Whole pixels, so it is unit tested. */
object DotLegend {
    /**
     * True when the names must sit above their dot rows: the column of the longest name ([widestPx], measured on one line) and the gap
     * would leave the dots less than half the card ([rowPx]). A name is never wrapped or cut, which is what a column of fixed share did at font 2.0.
     */
    fun stacked(widestPx: Int, rowPx: Int, gapPx: Int): Boolean = widestPx + gapPx > rowPx / 2
}

/** The summary card's numbers (see [CleanupOverview.hero]). */
data class Hero(val checking: Boolean, val preselected: Boolean, val bytes: Long, val moreBytes: Long) {
    /** The small line above the number. While checking there is no number yet, so it does not promise one. */
    val lead: String get() = when {
        checking -> "Looking for space to free"
        preselected -> "You could free up to"
        else -> "Found to review"
    }

    /** The line under the number that says how much more is found beyond it, each item counted once (the bar's lists can hold an item twice), or null when the number counts it all. */
    fun moreLine(locale: Locale = Locale.getDefault()): String? =
        if (checking || moreBytes <= 0) null else "Plus ${CleanupFormat.size(moreBytes, locale)} more to review in the lists below"

    /** What a screen reader says for the whole card: the number, the line under it and both sentences of the promise. */
    fun spoken(locale: Locale = Locale.getDefault()): String = buildString {
        append(
            when {
                checking -> "Checking your library."
                preselected -> "You could free up to ${CleanupFormat.spokenSize(bytes, locale)}."
                else -> "Found ${CleanupFormat.spokenSize(bytes, locale)} to review."
            },
        )
        if (!checking && moreBytes > 0) append(" Plus ${CleanupFormat.spokenSize(moreBytes, locale)} more to review in the lists below.")
        append(' ').append(PROMISE)
    }

    companion object {
        /** The promise under the bar, which the card is also read with. */
        val PROMISE = "Nothing is removed until you review it. Removed items stay in Trash for ${Trash.RETENTION_DAYS} days."
    }
}

/** Words shared by the review screens. */
object CleanupText {
    /** Under the title of the Screenshots, Blurry and Large files lists: a tap selects, a long press opens the photo to compare. */
    const val SELECT_HINT = "Tap to select. Press and hold to look closer."

    /** "38 videos", "3 photos", "41 items" when mixed. */
    fun mediaCount(items: List<MediaItem>, locale: Locale = Locale.getDefault()): String = when {
        items.isNotEmpty() && items.all { it.isVideo } -> CleanupFormat.count(items.size, "video", "videos", locale)
        items.isNotEmpty() && items.none { it.isVideo } -> CleanupFormat.count(items.size, "photo", "photos", locale)
        else -> CleanupFormat.count(items.size, "item", "items", locale)
    }

    /** The list screens' subtitle: "38 videos, 1.9 GB". */
    fun listSubtitle(items: List<MediaItem>, locale: Locale = Locale.getDefault()): String =
        "${mediaCount(items, locale)}, ${CleanupFormat.size(items.sumOf { it.sizeBytes }, locale)}"

    /** The set screens' subtitle: "214 items in 97 sets". */
    fun setsSubtitle(sets: List<ReviewSet>, locale: Locale = Locale.getDefault()): String =
        "${CleanupFormat.count(sets.sumOf { it.items.size }, "item", "items", locale)} in ${CleanupFormat.count(sets.size, "set", "sets", locale)}"

    /** The floating button: "Move 117 to Trash, 1.1 GB" (5.35: the label always states count and size). */
    fun moveLabel(count: Int, bytes: Long, locale: Locale = Locale.getDefault()): String =
        "Move ${CleanupFormat.count(count, locale)} to Trash, ${CleanupFormat.size(bytes, locale)}"

    fun moveSpoken(count: Int, bytes: Long, locale: Locale = Locale.getDefault()): String =
        "Move ${CleanupFormat.count(count, "item", "items", locale)} to Trash, ${CleanupFormat.spokenSize(bytes, locale)}"

    /** The folder an item is in, as people know it: "Camera", "WhatsApp Images", "Download". */
    fun folder(item: MediaItem): String =
        item.bucket.ifBlank { item.relativePath.trimEnd('/').substringAfterLast('/') }.ifBlank { "Internal storage" }

    /** A set tile's second caption line: "4080 × 3060", or the size when the dimensions are unknown. */
    fun dimensions(item: MediaItem, locale: Locale = Locale.getDefault()): String =
        MediaFormat.resolution(item.width, item.height) ?: CleanupFormat.size(item.sizeBytes, locale)

    private fun spokenDimensions(item: MediaItem, locale: Locale): String =
        if (item.width > 0 && item.height > 0) "${item.width} by ${item.height}" else CleanupFormat.spokenSize(item.sizeBytes, locale)

    /**
     * TalkBack for a set tile (5.35): "Copy 2 of 3, WhatsApp Images, 1600 by 1200, selected for Trash"; the
     * unselected keeper says "Kept. Camera, 4080 by 3060" ("Best shot." in similar sets).
     */
    fun setTile(kind: CleanupKind, item: MediaItem, index: Int, count: Int, keeper: Boolean, selected: Boolean, locale: Locale = Locale.getDefault()): String {
        val where = "${folder(item)}, ${spokenDimensions(item, locale)}"
        if (keeper && !selected) return if (kind == CleanupKind.DUPLICATES) "Kept. $where" else "Best shot. $where"
        val noun = if (kind == CleanupKind.DUPLICATES) "Copy" else "Shot"
        return "$noun ${index + 1} of $count, $where" + if (selected) ", selected for Trash" else ""
    }

    /** "3 copies, 9 MB" / "4 shots, 12 MB". */
    fun setLine(kind: CleanupKind, set: ReviewSet, locale: Locale = Locale.getDefault()): String {
        val n = set.items.size
        val what = if (kind == CleanupKind.DUPLICATES) CleanupFormat.count(n, "copy", "copies", locale) else CleanupFormat.count(n, "shot", "shots", locale)
        return "$what, ${CleanupFormat.size(set.bytes, locale)}"
    }

    /** "3:41", "1:02:07". */
    fun duration(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(Locale.US, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(Locale.US, s / 60, s % 60)
    }

    /** A video's resolution the way people say it ("4K", "1080p", "720p"); anything else as width × height. */
    fun quality(width: Int, height: Int): String? {
        if (width <= 0 || height <= 0) return null
        val long = maxOf(width, height)
        val short = minOf(width, height)
        return when {
            long >= 3840 && short >= 2160 -> "4K"
            short == 1080 || (long == 1920 && short >= 1080) -> "1080p"
            short == 720 || (long == 1280 && short >= 720) -> "720p"
            else -> MediaFormat.resolution(width, height)
        }
    }

    /** A Large files row's second line (5.36): "412 MB, 3:41, 4K", or "41 MB, 15872 × 3744" for a photo; [spoken] says the units. */
    fun largeDetails(item: MediaItem, locale: Locale = Locale.getDefault(), spoken: Boolean = false): String = listOfNotNull(
        if (spoken) CleanupFormat.spokenSize(item.sizeBytes, locale) else CleanupFormat.size(item.sizeBytes, locale),
        if (item.isVideo && item.durationMs > 0) duration(item.durationMs) else null,
        when {
            item.isVideo -> quality(item.width, item.height)
            spoken && item.width > 0 && item.height > 0 -> "${item.width} by ${item.height}"
            else -> MediaFormat.resolution(item.width, item.height)
        },
    ).joinToString(", ")

    /** A Large files row's third line: "11 Aug 2026, Camera". */
    fun largeWhere(item: MediaItem, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val date = if (item.takenMs > 0) DatePatterns.formatter(DateSkeleton.DAY_MONTH_YEAR, locale).format(Instant.ofEpochMilli(item.takenMs).atZone(zone)) else null
        return listOfNotNull(date, folder(item)).joinToString(", ")
    }

    /** TalkBack for a Large files row: everything on it, then whether it is chosen. */
    fun largeRow(item: MediaItem, selected: Boolean, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "${item.name}, ${largeDetails(item, locale, spoken = true)}, ${largeWhere(item, zone, locale)}" + if (selected) ", selected for Trash" else ""
}

/** One set on a review screen: [items] in display order with the suggested keeper ([suggested]) first. */
@Immutable
data class ReviewSet(val key: String, val items: List<MediaItem>, val suggested: Long) {
    val bytes: Long get() = items.sumOf { it.sizeBytes }

    companion object {
        fun of(set: DuplicateSet) = ReviewSet(set.key, set.items, set.keeper.id)

        fun of(set: SimilarSet) = ReviewSet(set.key, listOf(set.best) + set.others, set.best.id)
    }
}

/** What a tap on a set tile did. [REFUSED]: it would have left nothing of the set, so the warning shows instead. */
enum class Toggle { SELECTED, UNSELECTED, REFUSED, SELECTED_ALL }

/**
 * The selection on a Duplicates or Similar screen (5.35). Duplicates start with every copy but the keeper selected,
 * Similar with nothing ([prepare] seeds each set once, so rotation or a rescan never re-selects what the user cleared).
 * Selecting the last unselected item of a set is refused once with the warning "Nothing will be kept from this set";
 * choosing it again ([warned]) selects it and the set may then go whole ([insisted]). "Keep this one" makes another
 * item the set's keeper ([keepers]) and selects the rest. Immutable: every change returns a new value.
 */
@Immutable
data class SetReview(
    val selected: Set<Long> = emptySet(),
    val keepers: Map<String, Long> = emptyMap(),
    val warned: Set<String> = emptySet(),
    val insisted: Set<String> = emptySet(),
    val seen: Set<String> = emptySet(),
) {
    fun keeperOf(set: ReviewSet): Long = keepers[set.key]?.takeIf { id -> set.items.any { it.id == id } } ?: set.suggested

    /**
     * Seeds the sets not seen before ([preselect]: every item but the keeper) and forgets ids and keys that are no
     * longer in [sets] (trashed elsewhere, or by this screen once the library confirms).
     */
    fun prepare(sets: List<ReviewSet>, preselect: Boolean): SetReview {
        val live = HashSet<Long>()
        val keys = HashSet<String>(sets.size)
        val add = HashSet<Long>()
        for (set in sets) {
            keys += set.key
            set.items.forEach { live += it.id }
            if (preselect && set.key !in seen) {
                val keep = keeperOf(set)
                set.items.forEach { if (it.id != keep) add += it.id }
            }
        }
        val next = copy(
            selected = (selected + add).filterTo(HashSet()) { it in live },
            keepers = keepers.filterKeys { it in keys },
            warned = warned.filterTo(HashSet()) { it in keys },
            insisted = insisted.filterTo(HashSet()) { it in keys },
            seen = seen + keys,
        )
        return if (next == this) this else next
    }

    fun toggle(set: ReviewSet, id: Long): Pair<SetReview, Toggle> {
        if (id in selected) return copy(selected = selected - id, warned = warned - set.key, insisted = insisted - set.key) to Toggle.UNSELECTED
        val wouldEmpty = set.items.all { it.id == id || it.id in selected }
        return when {
            !wouldEmpty -> copy(selected = selected + id) to Toggle.SELECTED
            set.key in warned -> copy(selected = selected + id, insisted = insisted + set.key) to Toggle.SELECTED_ALL
            else -> copy(warned = warned + set.key) to Toggle.REFUSED
        }
    }

    /** "Keep this one": [id] becomes the keeper of [set] and every other item in it is selected. */
    fun keep(set: ReviewSet, id: Long): SetReview = copy(
        selected = selected - id + set.items.filter { it.id != id }.map { it.id },
        keepers = keepers + (set.key to id),
        warned = warned - set.key,
        insisted = insisted - set.key,
    )

    /** "Select all suggested": every item but each set's keeper. */
    fun selectSuggested(sets: List<ReviewSet>): SetReview {
        val out = HashSet(selected)
        for (set in sets) {
            val keep = keeperOf(set)
            set.items.forEach { if (it.id == keep) out -= it.id else out += it.id }
        }
        return copy(selected = out, warned = emptySet(), insisted = emptySet())
    }

    fun clear(): SetReview = copy(selected = emptySet(), warned = emptySet(), insisted = emptySet())

    /** The warning line shows while the set was refused once or is wholly selected. */
    fun warns(set: ReviewSet): Boolean = set.key in warned || set.items.all { it.id in selected }

    /** Everything but the keeper of [set], for its "Move the rest to Trash". */
    fun rest(set: ReviewSet): List<MediaItem> = keeperOf(set).let { keep -> set.items.filter { it.id != keep } }

    /** Exactly what the floating button moves, in set order; its label counts this same list. */
    fun trashable(sets: List<ReviewSet>): List<MediaItem> =
        sets.flatMap { set -> Duplicates.trashable(set.items, keeperOf(set), selected, insisted = set.key in insisted) }

    /**
     * Undo of a trash or an ignore: the [sets] as they were get back exactly the choices they had in [before]; every
     * other set keeps the choices made since.
     */
    fun undo(before: SetReview, sets: List<ReviewSet>): SetReview {
        val keys = sets.mapTo(HashSet()) { it.key }
        val ids = sets.flatMapTo(HashSet()) { set -> set.items.map { it.id } }
        return copy(
            selected = selected.filterTo(HashSet()) { it !in ids }.also { out -> before.selected.filterTo(out) { it in ids } },
            keepers = keepers.filterKeys { it !in keys } + before.keepers.filterKeys { it in keys },
            warned = warned - keys + before.warned.intersect(keys),
            insisted = insisted - keys + before.insisted.intersect(keys),
        )
    }

    /**
     * A flat form for saved instance state. [selected] and [seen] grow with the library (every copy, every set ever shown),
     * and saved state shares one transaction of about 1 MB with the whole app: past [MAX_SAVED_BYTES] they are left out
     * rather than crash the app when it goes to the background. A screen restored without them starts from the suggested
     * selection again; the choices made by hand ([keepers], [warned], [insisted]) are always kept.
     */
    fun save(): List<Any> {
        val fits = savedBytes(selected, seen) <= MAX_SAVED_BYTES
        return listOf(
            if (fits) selected.toLongArray() else LongArray(0),
            keepers.keys.toTypedArray(),
            keepers.values.toLongArray(),
            warned.toTypedArray(),
            insisted.toTypedArray(),
            if (fits) seen.toTypedArray() else emptyArray(),
        )
    }

    companion object {
        /** The most [selected] and [seen] may take in saved state. */
        const val MAX_SAVED_BYTES = 200_000

        /** About what a Parcel takes: 8 bytes an id; a string is two bytes a character plus its length and padding. */
        fun savedBytes(selected: Set<Long>, seen: Set<String>): Long = selected.size * 8L + seen.sumOf { it.length * 2L + 8 }

        @Suppress("UNCHECKED_CAST")
        fun restore(saved: List<Any>): SetReview {
            val keys = saved[1] as Array<String>
            val values = saved[2] as LongArray
            return SetReview(
                selected = (saved[0] as LongArray).toHashSet(),
                keepers = keys.indices.associate { keys[it] to values[it] },
                warned = (saved[3] as Array<String>).toHashSet(),
                insisted = (saved[4] as Array<String>).toHashSet(),
                seen = (saved[5] as Array<String>).toHashSet(),
            )
        }
    }
}

/**
 * An undone trash or ignore. The library reload that brings [ids] back comes later, and until then [SetReview.prepare]
 * would forget the restored choices, so they are applied ([SetReview.undo]) only once [isBackIn] holds.
 */
class PendingUndo(val before: SetReview, val sets: List<ReviewSet>, private val ids: Set<Long>) {
    fun isBackIn(shown: List<ReviewSet>): Boolean {
        val present = shown.flatMapTo(HashSet()) { set -> set.items.map { it.id } }
        return present.containsAll(ids)
    }
}

/** A grid in sections the date grouping cannot make: the items in display order and the matching rows for `MediaGrid`. */
@Immutable
data class Sections(val items: List<MediaItem>, val rows: List<Row>)

object CleanupSections {
    /** Groups in the order given, empty ones left out; header keys are unique, header ranges index [Sections.items]. */
    fun of(groups: List<Pair<String, List<MediaItem>>>): Sections {
        val items = ArrayList<MediaItem>()
        val rows = ArrayList<Row>()
        for ((label, members) in groups) {
            if (members.isEmpty()) continue
            rows += Row.Header("cleanup-$label", label, first = items.size, count = members.size)
            members.forEach { rows += Row.Tile(it) }
            items += members
        }
        return Sections(items, rows)
    }

    /** 5.36: "Older than a year", "This year", "This month", in that order; newest first inside each. */
    fun screenshots(items: List<MediaItem>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Sections {
        val groups = CleanupLists.screenshotGroups(items, nowMs, zone)
        return of(listOf(ScreenshotAge.OLDER, ScreenshotAge.THIS_YEAR, ScreenshotAge.THIS_MONTH).map { it.label to groups[it].orEmpty() })
    }

    /** 5.36: worst first, under the captions "Very blurry" and "Slightly blurry". */
    fun blurry(items: List<BlurryItem>): Sections {
        val sorted = CleanupLists.blurry(items)
        return of(
            listOf(BlurScore.Level.VERY, BlurScore.Level.SLIGHTLY).map { level -> level.label to sorted.filter { it.level == level }.map { it.item } },
        )
    }
}

/** Large files' sort chip and type chips (5.36); no type chip chosen, or both, shows everything. */
@Immutable
data class LargeFilter(val sort: LargeSort = LargeSort.LARGEST, val videos: Boolean = false, val photos: Boolean = false) {
    fun apply(items: List<MediaItem>): List<MediaItem> {
        val typed = when {
            videos == photos -> items
            videos -> items.filter { it.isVideo }
            else -> items.filter { !it.isVideo }
        }
        return CleanupLists.large(typed, sort)
    }
}
