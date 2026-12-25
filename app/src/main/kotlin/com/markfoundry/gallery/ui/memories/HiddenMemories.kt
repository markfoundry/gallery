package com.markfoundry.gallery.ui.memories

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.domain.Memory
import com.markfoundry.gallery.ui.albums.CoverThumb
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.ThumbRow
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.albums.fadeThrough
import com.markfoundry.gallery.ui.albums.itemMotion
import com.markfoundry.gallery.ui.albums.thumbPx
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.WellSize
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing

/**
 * Hidden memories (design 5.37: "the hidden list is restorable"): every hidden memory that still has photos, with
 * "Show" to bring it back to the strip and the Memories screen. Rows leave with the list's item motion.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HiddenMemoriesScreen(hidden: List<Memory>, onShow: (Memory) -> Unit, onBack: () -> Unit) {
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val motion = LocalMotion.current
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { PushedTopBar(title = "Hidden memories", onBack = onBack, scroll = scroll) },
    ) { pad ->
        AnimatedContent(hidden.isEmpty(), transitionSpec = { motion.fadeThrough() }, label = "hiddenMemories") { empty ->
            if (empty) {
                EmptyState(
                    Icons.Outlined.VisibilityOff,
                    "No hidden memories",
                    Modifier.padding(pad).appear(),
                    body = "Memories you hide are listed here, so you can bring them back.",
                )
            } else {
                val thumb = thumbPx(WellSize.SMALL.box)
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = Spacing.screenMargin,
                        end = Spacing.screenMargin,
                        top = pad.calculateTopPadding() + Spacing.s,
                        bottom = barClearance() + Spacing.m,
                    ),
                    verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
                ) {
                    itemsIndexed(hidden, key = { _, m -> m.id }) { i, m ->
                        ThumbRow(
                            headline = m.title,
                            supporting = m.subtitle,
                            shape = segmentShape(i, hidden.size),
                            onClick = { onShow(m) },
                            modifier = itemMotion().semantics { contentDescription = "${m.spoken}. Hidden" },
                            leading = { CoverThumb(m.cover, thumb, RoundedCornerShape(Corners.thumb), Modifier.size(WellSize.SMALL.box)) },
                            trailing = { TextButton(onClick = { onShow(m) }) { Text(dotCase("Show")) } },
                        )
                    }
                }
            }
        }
    }
}
