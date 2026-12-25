package com.markfoundry.gallery.ui.components

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Thumbnail loads of one grid. While [paused] (the fast scroller is being dragged, design 5.5: "the grid may show
 * placeholders") tiles show only pictures already in memory and start no loads. When it rests or lets go, the tiles on
 * screen start loading a few at a time, from the top, over a few frames ([resume]): switching every waiting tile to an
 * image in one frame cost that frame 100 to 190 ms on the emulator. Tiles read [waits].
 */
@Stable
internal class ThumbLoads(private val scope: CoroutineScope) {
    var paused by mutableStateOf(false)
        private set

    /** While resuming: tiles in rows up to this one may load; the rest wait their turn. */
    private var openTo by mutableIntStateOf(Int.MAX_VALUE)
    private var ramp: Job? = null

    /** True while the tile in lazy-grid [row] should not start a load. */
    fun waits(row: Int): Boolean = paused || row > openTo

    fun pause() {
        ramp?.cancel()
        ramp = null
        paused = true
        openTo = -1
    }

    /** Lets the tiles in [visible] rows load, [perFrame] more each frame from the first, once the next frame is laid out. */
    fun resume(perFrame: Int = RESUME_PER_FRAME, visible: () -> IntRange?) {
        if (!paused) return
        paused = false
        ramp = scope.launch {
            try {
                withFrameNanos {} // a landing scroll made with the release is laid out first
                val rows = visible()
                if (rows != null && !rows.isEmpty()) {
                    var to = rows.first - 1
                    while (to < rows.last) {
                        to += perFrame
                        openTo = to
                        withFrameNanos {}
                    }
                }
            } finally {
                if (!paused) openTo = Int.MAX_VALUE
            }
        }
    }

    companion object {
        /** About a row and a half of a phone grid per frame: a screen of tiles in about six frames. */
        const val RESUME_PER_FRAME = 6
    }
}
