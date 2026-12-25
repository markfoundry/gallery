package com.markfoundry.gallery.ui.privacy

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.data.PrivateFoldersStore
import com.markfoundry.gallery.domain.PrivateFolders

/**
 * The process's blurred folders for the screens (docs/PRIVATE-BLUR.md). [current] is Compose state: a composable that
 * reads it (through `MediaThumb.of` or the grid) draws again when a folder is marked or the blur is lifted.
 * Marking is saved ([store]; null keeps it in memory only); [reveal] is for this session only and ends when the app
 * leaves the screen ([onBackground]).
 */
class PrivateBlur internal constructor(private val store: JsonFileState<PrivateFolders>? = null) {
    private val state = mutableStateOf(store?.flow?.value ?: PrivateFolders())

    private val away = mutableIntStateOf(0)

    val current: PrivateFolders get() = state.value

    /**
     * How many times the app has left the screen in this process. Compose state: whatever was shown "until the app is
     * left" (a photo tapped open in the viewer) remembers the number it was shown at, and is covered once it changes.
     */
    val backgrounds: Int get() = away.intValue

    fun setBlurred(folderKey: String, on: Boolean) {
        val keys = if (store != null) {
            store.update { it.withBlurred(folderKey, on) }
            store.flow.value
        } else {
            state.value.withBlurred(folderKey, on)
        }
        // With no folder left there is nothing to reveal: the next folder marked starts blurred.
        state.value = keys.reveal(state.value.revealed && keys.any)
    }

    fun reveal(on: Boolean) {
        state.value = state.value.reveal(on && state.value.any)
    }

    /** The app left the screen: whatever was revealed is blurred again. */
    fun onBackground() {
        away.intValue++
        reveal(false)
    }

    companion object {
        /** Nothing is blurred until [init] reads the file (previews, tests, a start before the app is up). */
        @Volatile
        var global: PrivateBlur = PrivateBlur()
            private set

        private var started = false

        /** Reads the saved folders once, before the first screen draws. */
        @Synchronized
        fun init(context: Context) {
            if (started) return
            started = true
            global = PrivateBlur(PrivateFoldersStore.of(context))
        }

        /** [global]'s folders; reading it in composition subscribes to changes. */
        val current: PrivateFolders get() = global.current
    }
}
