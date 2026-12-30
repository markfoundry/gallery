package com.markfoundry.gallery.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import com.markfoundry.gallery.settings.GridDirection
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** A flip waits at most this long for the frame it pictures; after that it reorders without the cross-fade. */
private const val SNAPSHOT_WAIT_MS = 250L

/** A photo to bring back into view by id after the order flips; [atStart]: the grid was at its start edge, so it goes to the new one. */
internal data class SavedAnchor(val id: Long, val y: Int, val atStart: Boolean)

/** One scroll the grid asks for in a frame. */
internal sealed interface GridPlan {
    /** The start edge: the top, or the newest end for a bottom-up grid. */
    data object Start : GridPlan

    /** A bottom-up grid's newest end, kept pinned there: its last row, or with end content the line above it. */
    data object End : GridPlan

    data class To(val target: ScrollTarget) : GridPlan
}

/**
 * Where a grid's scroll position stands across directions and visits, saved with the screen: [applied] is the direction
 * the current position belongs to (null until the grid has had items to place), [startKey] the caller's last start key.
 * At save time [capture] records the photo in the middle of the view, so a direction changed in Settings while this
 * grid was off screen keeps that photo in view when it comes back ([saved]). The rest is per visit.
 */
@Stable
internal class GridPlacement(applied: GridDirection?, var startKey: String?, var saved: SavedAnchor?) {
    var applied by mutableStateOf(applied)

    /** The grid has composed (and so measured) at least once in this visit. */
    var live = false
    var lastGeometry: GridGeometry? = null
    var lastViewport = 0
    var capture: () -> SavedAnchor? = { null }

    companion object {
        val Saver = listSaver<GridPlacement, Any?>(
            save = { p ->
                val a = if (p.live) p.capture() else p.saved
                listOf(p.applied?.name, p.startKey, a?.id, a?.y, a?.atStart)
            },
            restore = { l ->
                val direction = (l[0] as String?)?.let { name -> GridDirection.entries.firstOrNull { it.name == name } }
                val id = l[2] as Long?
                GridPlacement(direction, l[1] as String?, if (id == null) null else SavedAnchor(id, l[3] as Int, l[4] as Boolean))
            },
        )
    }
}

@Composable
internal fun rememberGridPlacement(startKey: String?): GridPlacement =
    rememberSaveable(saver = GridPlacement.Saver) { GridPlacement(null, startKey, null) }

/**
 * The cross-fade when the direction flips under the user's eyes (the header menu): the old order is drawn into
 * [layer] once and kept as a picture, the grid reorders beneath it, and the picture fades out. While [active], tiles
 * skip their placement and fade springs, so nothing flies about under the fade.
 */
@Stable
internal class GridFlip {
    var active by mutableStateOf(false)
    var capturing by mutableStateOf(false)
    var picture by mutableStateOf<ImageBitmap?>(null)
    val alpha = Animatable(0f)
    var pending: SavedAnchor? = null
    private var recorded: CompletableDeferred<Unit>? = null

    /** The next frame as a picture, or null when it cannot be taken (not drawn soon, no size, no picture). */
    suspend fun snapshot(layer: GraphicsLayer): ImageBitmap? {
        val done = CompletableDeferred<Unit>()
        recorded = done
        capturing = true
        return try {
            withTimeoutOrNull(SNAPSHOT_WAIT_MS) { done.await() } ?: return null
            if (layer.size.width <= 0 || layer.size.height <= 0) null else layer.toImageBitmap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } finally {
            capturing = false
            recorded = null
        }
    }

    fun onRecorded() {
        recorded?.complete(Unit)
    }

    fun clear() {
        picture = null
        active = false
        capturing = false
    }
}

/** Draws the grid through [layer] while [flip] takes its picture, and the fading picture over the grid after a flip. */
internal fun Modifier.flipCrossfade(flip: GridFlip, layer: GraphicsLayer): Modifier = drawWithContent {
    if (flip.capturing) {
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
        flip.onRecorded()
    } else {
        drawContent()
    }
    flip.picture?.let { drawImage(it, alpha = flip.alpha.value.coerceIn(0f, 1f)) }
}

/**
 * Where a [MediaGrid]'s newest end is, kept current by the grid for [scrollToStart]: a bottom-up grid with end content
 * (the Photos tab's Albums) stops above that content, short of the lazy grid's own end.
 */
@Stable
class GridStart {
    internal var find: () -> ScrollTarget? = { null }

    /** The newest end of a bottom-up grid with end content, or null (no such grid, or not laid out yet). */
    fun newestEnd(): ScrollTarget? = find()
}

/**
 * Scrolls a [MediaGrid]'s [LazyGridState] to where its list starts (design 4.4: the tab tapped again): the top, or for
 * [GridDirection.BOTTOM_UP] the newest end at the bottom, [newestEnd] when the grid has end content below it ([GridStart]).
 * From further than [jumpScreens] screens it jumps that close first and animates the rest; with [reduced] motion it
 * jumps straight there. False when it was already there.
 */
suspend fun LazyGridState.scrollToStart(direction: GridDirection, reduced: Boolean, jumpScreens: Int = 2, newestEnd: ScrollTarget? = null): Boolean {
    val info = layoutInfo
    val count = info.totalItemsCount
    if (count == 0) return false
    val jump = info.visibleItemsInfo.size.coerceAtLeast(1) * jumpScreens
    if (direction == GridDirection.BOTTOM_UP && newestEnd != null) {
        if (firstVisibleItemIndex == newestEnd.row && firstVisibleItemScrollOffset == newestEnd.offset) return false
        if (!reduced && newestEnd.row - (info.visibleItemsInfo.lastOrNull()?.index ?: 0) > jump) scrollToItem(newestEnd.row - jump)
        if (reduced) scrollToItem(newestEnd.row, newestEnd.offset) else animateScrollToItem(newestEnd.row, newestEnd.offset)
    } else if (direction == GridDirection.BOTTOM_UP) {
        if (!canScrollForward) return false
        val last = count - 1
        if (reduced) {
            scrollToItem(last)
            return true
        }
        val shownLast = info.visibleItemsInfo.lastOrNull()?.index ?: 0
        if (last - shownLast > jump) scrollToItem(last - jump)
        animateScrollToItem(last)
    } else {
        if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) return false
        if (reduced) {
            scrollToItem(0)
            return true
        }
        if (firstVisibleItemIndex > jump) scrollToItem(jump)
        animateScrollToItem(0)
    }
    return true
}
