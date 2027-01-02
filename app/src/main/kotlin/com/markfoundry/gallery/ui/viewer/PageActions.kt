package com.markfoundry.gallery.ui.viewer

import androidx.compose.foundation.pager.PagerState
import com.markfoundry.gallery.ui.components.ToolbarAction

/**
 * A viewer's buttons act on the pager's page, which is the picture on screen only while nothing moves: while the preview strip is dragged or
 * flung the big area shows another item over it ([PreviewStripState.preview]) and the pager holds still. Until they are one again no button acts.
 */
internal object PageActions {
    fun steady(preview: Int?, pagerMoving: Boolean, stripMoving: Boolean): Boolean = preview == null && !pagerMoving && !stripMoving

    /** Reads Compose state: ask where only the buttons should be drawn again. */
    fun steady(strip: PreviewStripState?, pager: PagerState): Boolean = steady(strip?.preview, pager.isScrollInProgress, strip?.list?.isScrollInProgress == true)

    /** [actions] off while not [steady], which is asked again at the tap: a finger on the strip and one on a button can land in one frame. */
    fun guard(actions: List<ToolbarAction>, steady: () -> Boolean): List<ToolbarAction> {
        val now = steady()
        return actions.map { a -> a.copy(enabled = a.enabled && now, onClick = { if (steady()) a.onClick() }) }
    }
}
