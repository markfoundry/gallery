package com.markfoundry.gallery.ui.tags

import com.markfoundry.gallery.domain.ColourLabels
import com.markfoundry.gallery.domain.Holds
import com.markfoundry.gallery.domain.SizeFormat
import java.util.Locale

/** What the Tags screens say, in one place (pure, so it is tested). */
object TagText {
    const val MIXED = "Mixed"
    const val EMPTY_TITLE = "No tags yet"
    const val EMPTY_BODY = "Tag a photo from its details, or select photos and choose Tag. Find them again with #tag in Search."
    const val NO_PHOTOS_TITLE = "No photos with this tag"
    const val NO_PHOTOS_BODY = "Photos you tag appear here. Deleting a tag never deletes a photo."
    const val UNREADABLE_TITLE = "Your tags could not be read"
    const val UNREADABLE_BODY = "Nothing was changed and nothing will be saved until they can be. They are still on this phone."
    const val TRY_AGAIN = "Try again"
    const val KEPT_COPY_TITLE = "Tags could not be read"
    const val KEPT_COPY_BODY = "The damaged file was not deleted: a copy was kept on this phone. Your tags start again from none."
    const val KEPT_COPY_OK = "OK"

    /** The Undo snackbar after the x on a tag chip in Details. */
    fun removedFromPhoto(name: String): String = "Tag “$name” removed"

    /** TalkBack for the two targets of a tag chip in Details: what each is, and what a double tap on it does. */
    fun tagLabel(name: String): String = "Tag $name"

    const val OPEN_PHOTOS = "Open photos"

    fun removeLabel(name: String): String = "Remove tag $name"

    const val REMOVE = "Remove"

    fun photos(count: Int, locale: Locale = Locale.getDefault()): String = when (count) {
        0 -> "No photos"
        1 -> "1 photo"
        else -> "${SizeFormat.count(count, locale)} photos"
    }

    fun libraryStatus(tags: Int, locale: Locale = Locale.getDefault()): String = when (tags) {
        0 -> "No tags yet"
        1 -> "1 tag"
        else -> "${SizeFormat.count(tags, locale)} tags"
    }

    fun sheetCount(items: Int, locale: Locale = Locale.getDefault()): String = SizeFormat.items(items, locale)

    /** The line under a tag in the sheet for many photos; one photo needs none (its check says it). */
    fun holdsLine(holds: Holds, many: Boolean): String? = when {
        !many -> null
        holds == Holds.ALL -> "On all of these photos"
        holds == Holds.SOME -> "On some of these photos"
        else -> null
    }

    fun holdsState(holds: Holds): String = when (holds) {
        Holds.ALL -> "on all"
        Holds.SOME -> "on some"
        Holds.NONE -> "off"
    }

    fun starLabel(n: Int): String = if (n == 1) "1 star" else "$n stars"

    fun ratingSpoken(stars: Int): String = if (stars <= 0) "Not rated" else "Rated ${starLabel(stars)}"

    fun labelSpoken(label: Int): String = if (label <= 0) "No label" else "Label: ${ColourLabels.name(label)}"

    fun deleteTitle(name: String) = "Delete “$name”?"

    fun deleteBody(count: Int, locale: Locale = Locale.getDefault()) =
        "The tag goes from ${photos(count, locale)}. The photos stay exactly as they are."

    fun mergeTitle(from: String, into: String) = "Merge “$from” into “$into”?"

    fun mergeBody(from: String, into: String) = "Photos tagged “$from” get “$into” instead, and “$from” goes. The photos stay as they are."

    fun createRow(name: String) = "Create “$name”"
}
