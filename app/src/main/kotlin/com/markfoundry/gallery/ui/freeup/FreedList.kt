package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.freeup.FreeUpCounts
import com.markfoundry.gallery.freeup.FreeUpDestination
import com.markfoundry.gallery.freeup.FreeUpMover
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.ReadLevel
import com.markfoundry.gallery.freeup.RefusedBucket
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Where the copy of a freed photo can be opened: the backup [tree] and the [folder] of the copy below its root. [label] is the button's
 * words ("Open Backup SSD").
 */
data class FreedOpen(val tree: String, val folder: String, val label: String)

/**
 * One row of the Freed up list: the file's name, what is known of it, [copy] the copy's folder and name on the drive (shown on this
 * screen only, never logged or put in a notification) and [open] to see it there; null when the drive cannot be opened from here.
 */
data class FreedRow(val name: String, val detail: String, val copy: String = "", val open: FreedOpen? = null)

/** The items freed in one month, newest month first. */
data class FreedMonth(val title: String, val line: String, val rows: List<FreedRow>)

/**
 * The items freed against one drive: [current] is the backup drive now, whose name the screen knows. Any other drive has no name in its
 * records (a record keeps the backup's target and volume, not what the Back up page called it), so [title] and the lines under it say
 * "the drive they were backed up to" and never put the current drive's name on photos whose only copy is somewhere else.
 */
data class FreedSection(
    val current: Boolean,
    val title: String,
    val line: String,
    val onlyCopy: String,
    val howToGetBack: String,
    val months: List<FreedMonth>,
)

/**
 * What Freed up draws: the total, and one section for each drive (or bucket) the freed photos were backed up to. [hasDrive]: some were
 * freed against a drive, so the way to the Drives browser is shown.
 */
data class FreedPage(val headline: String, val whatIsLost: String, val sections: List<FreedSection>, val hasDrive: Boolean = true)

/** The Freed up list (design 2.3, screen 6): what left this phone, by drive and month, from the free-up store's own record. */
object FreedList {
    /** The first and the last time a copy of these was checked (a record with no check says nothing), or null. */
    fun checked(freed: List<FreeUpRecord>): LongRange? {
        val times = freed.map { it.verifiedAt }.filter { it > 0 }
        return if (times.isEmpty()) null else times.min()..times.max()
    }

    /** How many of [items] went on a Quick check: their copies were not read back, and their section says so. */
    fun quick(items: List<FreeUpRecord>): Int = items.count { it.readLevel == ReadLevel.QUICK }

    /** The name the latest of [items] with a name carries, or null when none does (older records have none). */
    private fun nameOf(items: List<FreeUpRecord>): String? = items.filter { it.destName.isNotBlank() }.maxByOrNull { it.freedAt }?.destName

    /** Whether [r] was freed against [destination], the backup drive now: the same target and the same volume. */
    fun isCurrent(r: FreeUpRecord, destination: FreeUpDestination?): Boolean =
        destination != null && r.target == destination.target && r.stamp == destination.stamp

    /**
     * The page: records are grouped by the drive they were freed against ([FreeUpRecord.target] and [FreeUpRecord.stamp]), the current
     * drive first, the others by their latest freeing. [driveName] is the current drive's name and is used for its records only.
     * [refused]: the backup's bucket when it cannot be used now, whose photos are still "your bucket"'s (and first).
     */
    fun page(
        freed: List<FreeUpRecord>,
        destination: FreeUpDestination?,
        driveName: String,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        refused: RefusedBucket? = null,
    ): FreedPage {
        // A bucket's photos whose copy was not found after their move are a section of their own: never "in your bucket".
        val groups = freed.groupBy { Triple(it.target, it.stamp, isBucket(it) && FreeUpMover.isGoneBatch(it.batch)) }.values.sortedWith(
            compareByDescending<List<FreeUpRecord>> { !FreeUpCounts.elsewhere(it.first(), destination, refused) }.thenByDescending { g -> g.maxOf { it.freedAt } },
        )
        val sections = groups.map { items ->
            val current = isCurrent(items.first(), destination)
            if (isBucket(items.first())) {
                if (FreeUpMover.isGoneBatch(items.first().batch)) return@map goneSection(items, zone, locale)
                val refusedNow = refused?.refusal?.takeIf { !current && !FreeUpCounts.elsewhere(items.first(), destination, refused) }
                return@map bucketSection(items, current, refusedNow, zone, locale)
            }
            // The drive's name as the backup showed it when these were checked (their own record); a record from before names none, and
            // then only the drive that is the backup drive now is named, by its name now, and any other is "the drive they were backed up to".
            val name = nameOf(items) ?: driveName.takeIf { current }
            FreedSection(
                current = current,
                title = FreeUpText.freedSectionTitle(name),
                line = FreeUpText.monthLine(items.size, items.sumOf { it.sizeBytes }, locale),
                onlyCopy = FreeUpText.freedOnlyCopy(name, checked(items), zone, locale),
                howToGetBack = FreeUpText.freedHowToGetBack(name),
                months = months(items, zone, locale, name),
            )
        }
        // What a copy brought back is not, said for the kind of the first section (the one it is drawn under).
        val lost = if (groups.firstOrNull()?.first()?.let(::isBucket) == true) BucketText.FREED_WHAT_IS_LOST else FreeUpText.FREED_WHAT_IS_LOST
        return FreedPage(FreeUpText.freedHeadline(freed.size, freed.sumOf { it.sizeBytes }, locale), lost, sections, hasDrive = groups.any { !isBucket(it.first()) })
    }

    /** Whether [r] was freed against a bucket (its target is a cloud one). */
    fun isBucket(r: FreeUpRecord): Boolean = r.target.startsWith(FreeUpDestination.BUCKET_PREFIX)

    /**
     * A bucket's part of Freed up: where they are and how to get one back (the Cloud library's Restore). Its rows name no copy: an object's
     * name in the bucket says nothing to a person, and no drive opens it.
     */
    private fun bucketSection(items: List<FreeUpRecord>, current: Boolean, refusedNow: FreeUpRefusal?, zone: ZoneId, locale: Locale): FreedSection = FreedSection(
        current = current,
        // A bucket or key the backup no longer uses: named as the one they were backed up to, with no way through the Cloud library.
        // The backup's own that cannot be used now ([refusedNow], why): still "your bucket", and the Cloud library once it can be.
        title = if (current || refusedNow != null) BucketText.FREED_SECTION else BucketText.FREED_OTHER_SECTION,
        line = FreeUpText.monthLine(items.size, items.sumOf { it.sizeBytes }, locale),
        onlyCopy = when {
            current -> BucketText.freedOnlyCopy(checked(items), zone, locale, notLookedAfter = items.count { !it.lookedAfter }, quick = quick(items))
            refusedNow != null -> BucketText.freedRefused(checked(items), refusedNow, zone, locale, notLookedAfter = items.count { !it.lookedAfter }, quick = quick(items))
            else -> BucketText.freedElsewhere(checked(items), zone, locale, quick = quick(items))
        },
        howToGetBack = when {
            current -> BucketText.FREED_HOW_TO_GET_BACK
            refusedNow != null -> BucketText.FREED_REFUSED_HOW
            else -> BucketText.FREED_OTHER_HOW
        },
        months = months(items, zone, locale).map { m -> m.copy(rows = m.rows.map { it.copy(copy = "", open = null) }) },
    )

    /**
     * The bucket's photos emptied from Trash after the look after their move found their copy gone or changed (an erase on another
     * device in between): not in the bucket, and no Restore brings them back. Never the current section: nothing vouches for them.
     */
    private fun goneSection(items: List<FreeUpRecord>, zone: ZoneId, locale: Locale): FreedSection = FreedSection(
        current = false,
        title = BucketText.FREED_GONE_SECTION,
        line = FreeUpText.monthLine(items.size, items.sumOf { it.sizeBytes }, locale),
        onlyCopy = BucketText.freedGone(items.size),
        howToGetBack = BucketText.FREED_GONE_HOW,
        months = months(items, zone, locale).map { m -> m.copy(rows = m.rows.map { it.copy(copy = "", open = null) }) },
    )

    /** The backup tree a record's target names (`saf:<tree>`), or null for a target this screen cannot open. */
    fun treeOf(r: FreeUpRecord): String? = r.target.removePrefix(SAF).takeIf { r.target.startsWith(SAF) && it.isNotEmpty() }

    private const val SAF = "saf:"

    /** [drive] is the drive's name when it is the backup drive now (for "Open <drive>"), else null. */
    fun months(freed: List<FreeUpRecord>, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault(), drive: String? = null): List<FreedMonth> {
        fun monthOf(r: FreeUpRecord) = Instant.ofEpochMilli(r.freedAt).atZone(zone).let { it.year * 12 + it.monthValue }
        return freed.sortedByDescending { it.freedAt }.groupBy(::monthOf).entries.sortedByDescending { it.key }.map { (_, items) ->
            FreedMonth(
                title = FreeUpText.month(items.first().freedAt, zone, locale),
                line = FreeUpText.monthLine(items.size, items.sumOf { it.sizeBytes }, locale),
                rows = items.map { r ->
                    FreedRow(
                        r.name,
                        FreeUpText.freedRow(r.sizeBytes, r.freedAt, zone, locale),
                        copy = r.destPath.takeIf { it.isNotBlank() }?.let(FreeUpText::freedCopyAt).orEmpty(),
                        open = treeOf(r)?.let { FreedOpen(it, r.destPath.substringBeforeLast('/', ""), FreeUpText.openDrive(drive)) },
                    )
                },
            )
        }
    }
}
