package com.markfoundry.gallery.ui.search

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.Snippet
import com.markfoundry.gallery.ml.ocr.TextHit
import com.markfoundry.gallery.settings.AppSettings

/** A photo whose text matched the search, with the excerpt to show (the matched parts marked in [snippet]). */
internal class TextMatch(val item: MediaItem, val snippet: Snippet)

/** Live Text inside the Search tab: when it searches, what its hits become, what the screen says. Pure. */
internal object LiveTextInSearch {
    const val TITLE = "Text in photos"

    /** The index is searched while Live Text and its index are both on. */
    fun on(settings: AppSettings): Boolean = settings.liveTextEnabled && settings.liveTextIndex

    /**
     * [hits] (best first) as the library's photos. A photo already in the name and date results ([inGrid]) is not listed
     * again, and one that is no longer in [visible] (hidden, trashed, deleted since it was read) is dropped.
     */
    fun matches(hits: List<TextHit>, visible: Map<Long, MediaItem>, inGrid: Set<Long>): List<TextMatch> =
        hits.mapNotNull { h -> if (h.id in inGrid) null else visible[h.id]?.let { TextMatch(it, h.snippet) } }

    /**
     * Text hits leave out a photo of a blurred folder: the excerpt is the photo's own words, which the blur is there to
     * hide (docs/PRIVATE-BLUR.md). With the blur lifted for the session ([PrivateFolders.revealed]) they are listed again.
     */
    fun unblurred(matches: List<TextMatch>, folders: PrivateFolders): List<TextMatch> =
        if (folders.keys.isEmpty()) matches else matches.filterNot { folders.isBlurred(it.item) }

    fun count(n: Int): String = if (n == 1) "1 photo" else "${SizeFormat.count(n)} photos"

    /** The no-results sentence (design 5.22) once text in photos is searched, and Smart search when it can also run. */
    fun scope(textSearch: Boolean, smartUsable: Boolean): String = when {
        textSearch && smartUsable -> "Search looks at file names, folders, places, dates, people's names and text in photos, and Smart search at what is in a photo."
        textSearch -> "Search looks at file names, folders, places, dates, people's names and text in photos. It does not recognise what is in a photo."
        smartUsable -> SmartInSearch.SEARCH_SCOPE_WITH_SMART
        else -> SEARCH_SCOPE_TEXT
    }
}
