package com.markfoundry.gallery.icon

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Work that dies with the app's task asks the launcher icon to stay as it is while it runs (docs/ICON.md, "Light and dark").
 *
 * Switching the icon removes the task of the entry that started it, and with it everything that lives in the activity: a save
 * in the editor, a replace of the original, the edit history, the cut-out write, a Vault task, a copy or move to a folder. Work
 * in a process-wide scope or in WorkManager (bulk trash, rotate, backup, convert) survives, because the process stays; this is
 * for the rest. While any hold is taken, [AppIconSwitcher.onActivityStopped] leaves the switch pending, and the next time the app
 * is left without a hold it goes through.
 *
 * Each [take] is its own [Hold] and a hold is released once, however often [Hold.release] is called, so a double release can never
 * free someone else's hold, and a hold nobody releases keeps only its own work waiting.
 */
class IconSwitchHold {
    inner class Hold internal constructor(val why: String) {
        @Volatile
        private var open = true

        fun release() {
            synchronized(this@IconSwitchHold) {
                if (!open) return
                open = false
                holds.remove(this)
            }
        }
    }

    private val holds: MutableSet<Hold> = Collections.newSetFromMap(ConcurrentHashMap())

    /** True while any hold is taken. */
    val isHeld: Boolean get() = holds.isNotEmpty()

    /** The reasons of the holds taken now (for the log and for tests). */
    val reasons: List<String> get() = holds.map { it.why }.sorted()

    fun take(why: String): Hold = Hold(why).also { holds.add(it) }

    /** Holds while [block] runs, however it ends (finished, failed or cancelled). */
    suspend fun <T> during(why: String, block: suspend () -> T): T {
        val hold = take(why)
        try {
            return block()
        } finally {
            hold.release()
        }
    }

    companion object {
        /** The app's one set of holds. */
        val global = IconSwitchHold()

        fun take(why: String): Hold = global.take(why)

        val held: Boolean get() = global.isHeld

        suspend fun <T> during(why: String, block: suspend () -> T): T = global.during(why, block)
    }
}

/**
 * Holds the icon switch for as long as this is in composition with [active] true. A screen whose work lives in its own scope (the
 * editor, the cut-out screen) says so with one line at its top; leaving the screen, or the activity being destroyed, releases it.
 */
@Composable
fun HoldIconSwitch(why: String, active: Boolean = true) {
    DisposableEffect(why, active) {
        val hold = if (active) IconSwitchHold.take(why) else null
        onDispose { hold?.release() }
    }
}
