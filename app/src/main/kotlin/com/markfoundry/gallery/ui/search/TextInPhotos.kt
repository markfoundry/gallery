package com.markfoundry.gallery.ui.search

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Snippet
import com.markfoundry.gallery.ui.albums.OrganizeSizes
import com.markfoundry.gallery.ui.cleanup.CleanupThumb
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dotSegmentOutline
import com.markfoundry.gallery.ui.components.forDot
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.tabular
import com.markfoundry.gallery.ui.viewer.ViewerText
import java.time.ZoneId

/**
 * "Text in photos": the photos whose text matched, below the name and date results (or alone when there are none). Each row
 * has the photo, the excerpt with the matched words marked, and the date. Tapping opens the photo with the other matches to
 * swipe through. [bottomPadding] clears whatever floats at the bottom of the shell.
 */
@Composable
internal fun TextMatchesPanel(
    matches: List<TextMatch>,
    onOpen: (List<MediaItem>, Int) -> Unit,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val zone = remember { ZoneId.systemDefault() }
    val is24h = DateFormat.is24HourFormat(context)
    val now = remember(matches) { System.currentTimeMillis() }
    val photos = remember(matches) { matches.map { it.item } }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = Spacing.screenMargin + Spacing.xs, end = Spacing.screenMargin, top = Spacing.s, bottom = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(dotCase(LiveTextInSearch.TITLE), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            Text(LiveTextInSearch.count(matches.size), style = MaterialTheme.typography.bodyMedium.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(
            contentPadding = PaddingValues(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
        ) {
            itemsIndexed(matches, key = { _, m -> m.item.id }) { i, m ->
                TextMatchRow(
                    match = m,
                    date = ViewerText.titleDate(m.item.takenMs, m.item.dateSource, zone, locale, now),
                    shape = segmentShape(i, matches.size),
                    onClick = { onOpen(photos, i) },
                )
            }
        }
    }
}

@Composable
private fun TextMatchRow(match: TextMatch, date: String, shape: Shape, onClick: () -> Unit) {
    val dot = LocalUiStyle.current.isDot
    Surface(
        onClick = onClick,
        shape = if (dot) shape.forDot() else shape,
        color = if (dot) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().then(if (dot) Modifier.dotSegmentOutline(shape) else Modifier),
    ) {
        Row(
            Modifier
                .heightIn(min = LocalLookTokens.current.listItemMinHeight)
                .padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            CleanupThumb(match.item, OrganizeSizes.listThumb, GalleryShape.s)
            Column(Modifier.weight(1f)) {
                Text(highlighted(match.snippet, dot), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(date, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

/** The excerpt with its matches bold, on a tinted background (Dot: underlined, it has no fills). */
@Composable
private fun highlighted(snippet: Snippet, dot: Boolean): AnnotatedString {
    val scheme = MaterialTheme.colorScheme
    val mark = if (dot) {
        SpanStyle(fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline)
    } else {
        SpanStyle(fontWeight = FontWeight.Bold, background = scheme.primaryContainer, color = scheme.onPrimaryContainer)
    }
    return remember(snippet, mark) {
        buildAnnotatedString {
            append(snippet.text)
            for (r in snippet.highlights) {
                val start = r.first.coerceIn(0, snippet.text.length)
                val end = (r.last + 1).coerceIn(start, snippet.text.length)
                if (end > start) addStyle(mark, start, end)
            }
        }
    }
}
