package com.markfoundry.gallery.ui

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController

/**
 * The one way a screen leaves. A second tap on a back arrow, or a late effect of a screen already left, asks for a pop while another
 * entry is on top: popping then took the start destination too and left the window empty.
 */
internal object NavPop {
    /** Runs [before] and then [pop] only while the caller's entry [from] is still the [current] one and another lies under it. */
    fun once(from: String?, current: String?, hasPrevious: Boolean, before: () -> Unit, pop: () -> Unit): Boolean {
        if (from == null || from != current || !hasPrevious) return false
        before()
        pop()
        return true
    }
}

/** Leaves [from], the calling screen's own entry; [before] is what goes with leaving and is skipped when nothing is popped. */
internal fun NavController.popFrom(from: NavBackStackEntry?, before: () -> Unit = {}): Boolean =
    NavPop.once(from?.id, currentBackStackEntry?.id, previousBackStackEntry != null, before) { popBackStack() }
