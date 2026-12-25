package com.markfoundry.gallery.ui.search

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.SearchOrder
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ml.smart.SmartHit
import com.markfoundry.gallery.ml.smart.SmartProgress
import com.markfoundry.gallery.ml.smart.SmartQuery
import com.markfoundry.gallery.settings.Page
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing

/** What a search showed: [items], and whether Smart search found them (by what they show, not by name). */
internal data class Found(val items: List<MediaItem>, val smart: Boolean = false)

/** The Search start's one-line Smart search hint: what it says and its button. */
internal data class SmartHint(val text: String, val action: String)

/** Smart search inside the Search tab (ml/smart): when it is offered, how its results are ordered, what the screen says. Pure. */
internal object SmartInSearch {
    val ROUTE = "settings/${Page.SMART_SEARCH.key}"
    const val SCOPE_TEXT = "Smart search finds what photos show, in English. It does not read text in photos or know people's names."
    const val ENGLISH_ONLY = "Smart search understands English only. Search in English, like bike or birthday cake."

    /** The no-results sentence of the normal search once Smart search can also run. */
    const val SEARCH_SCOPE_WITH_SMART = "Search looks at file names, folders, places, dates and people's names, and Smart search at what is in a photo."

    /** The row while typing, under People's names. */
    fun rowLabel(text: String) = "Photos that look like “${text.trim()}”"

    /** Whether Smart search can take [text]: it is on with its model files in, and the text describes a photo. */
    fun offered(usable: Boolean, text: String): Boolean = usable && SmartQuery.looksLikeContent(text)

    /**
     * Whether a run shows Smart search's results: when the row was chosen, or when the normal search found nothing for
     * text that describes a photo (typing "bike" and pressing search finds bikes, not only files named bike).
     */
    fun runsSmart(offered: Boolean, chosen: Boolean, normalFound: Int): Boolean = offered && (chosen || normalFound == 0)

    /** [hits] (best first) as the visible items, in [order], or best first when [order] is null. */
    fun arrange(hits: List<SmartHit>, visible: Map<Long, MediaItem>, order: SearchOrder?): List<MediaItem> {
        val best = hits.mapNotNull { visible[it.id] }
        return when (order) {
            null -> best
            SearchOrder.NEWEST -> best.sortedWith(compareByDescending<MediaItem> { it.takenMs }.thenByDescending { it.id })
            SearchOrder.OLDEST -> best.filter { it.takenMs > 0 }.sortedWith(compareBy<MediaItem> { it.takenMs }.thenBy { it.id }) + best.filter { it.takenMs <= 0 }
            SearchOrder.LARGEST -> best.sortedByDescending { it.sizeBytes }
        }
    }

    fun noResultsTitle(text: String) = "No photos look like “${text.trim()}”"

    fun noResultsBody(text: String) = if (SmartQuery.nonLatin(text)) ENGLISH_ONLY else SCOPE_TEXT

    /**
     * The start screen's hint, or null when there is nothing worth saying: while Smart search is off, while its model
     * files are missing, and while the first index is not finished. Closed once, it stays closed.
     */
    fun hint(enabled: Boolean, ready: Boolean, progress: SmartProgress, dismissed: Boolean): SmartHint? = when {
        dismissed -> null
        !enabled -> SmartHint("Find photos by what is in them", "Set up")
        !ready -> SmartHint("Smart search needs its model files", "Get files")
        progress.total > 0 && !progress.complete ->
            SmartHint("Smart search: indexed ${SizeFormat.count(progress.done.coerceIn(0, progress.total))} of ${SizeFormat.count(progress.total)}", "Details")
        else -> null
    }
}

/** The one-line hint on the Search start (like People's card, but one row): its button opens Smart search's page. */
@Composable
internal fun SmartHintRow(hint: SmartHint, onAction: () -> Unit, onClose: () -> Unit) {
    Surface(
        color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
        shape = containerShape(GalleryShape.l),
        modifier = Modifier.padding(horizontal = Spacing.screenMargin).fillMaxWidth().dotOutlined(),
    ) {
        Row(Modifier.padding(start = Spacing.m), verticalAlignment = Alignment.CenterVertically) {
            IconWell(Icons.Outlined.ImageSearch)
            Text(
                hint.text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(start = Spacing.sm, top = Spacing.s, bottom = Spacing.s),
            )
            TextButton(onClick = onAction, contentPadding = PaddingValues(horizontal = Spacing.sm)) { Text(dotCase(hint.action)) }
            ToolbarIconButton(ToolbarAction("Close", Icons.Outlined.Close, onClose))
        }
    }
}
