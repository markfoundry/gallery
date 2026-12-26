package com.markfoundry.gallery.ui.tour

/** Every word of the tour, as plain values (unit tested). The app's name is not needed: nothing here says it. */
object TourCopy {
    const val LIFT = "Press and hold a person, pet or object to lift it out of the photo."
    const val ZOOM = "Pinch or double-tap to zoom, and swipe down to close."

    /** The same tip for a person who turned "Swipe down to close" off: it must not promise a gesture that does nothing. */
    const val ZOOM_WITHOUT_SWIPE = "Pinch or double-tap to zoom."
    const val SEARCH = "Search by what is in a photo, like bike or christmas tree."
    const val VAULT = "Lock private photos in the Vault, behind a PIN."

    const val NEXT = "Next"
    const val SKIP = "Skip"
    const val DONE = "Done"

    /** The card on the first Photos grid and its two buttons. */
    const val CARD_TITLE = "Take the tour"
    const val CARD_BODY = "A few tips, about 20 seconds."
    const val CARD_CLOSE = "Close"

    /** The row in Settings > About, and its line until the number of tips is known (the same words as its search entry). */
    const val ABOUT_TITLE = "Take the tour"
    const val ABOUT_SUBTITLE_UNKNOWN = "A few tips, about 20 seconds"

    /** The lift demo's four actions (the same words as the viewer's own). */
    val LIFT_ACTIONS = listOf("Copy", "Share", "Save", "Edit")

    /** The zoom demo's two labels when motion is reduced (they replace the moving photo). */
    const val ZOOM_LABEL_DOUBLE_TAP = "Double-tap: zoom"
    const val ZOOM_LABEL_SWIPE = "Swipe down: close"

    fun sentence(stop: TourStop, swipeDownToClose: Boolean = true): String = when (stop) {
        TourStop.LIFT -> LIFT
        TourStop.ZOOM -> if (swipeDownToClose) ZOOM else ZOOM_WITHOUT_SWIPE
        TourStop.SEARCH -> SEARCH
        TourStop.VAULT -> VAULT
    }

    /** What TalkBack reads when a stop appears: "Tip 1 of 4. Press and hold...". */
    fun spoken(index: Int, count: Int, sentence: String): String = "Tip ${index + 1} of $count. $sentence"

    /** "Next" on every stop but the last, then "Done". */
    fun advance(isLast: Boolean): String = if (isLast) DONE else NEXT

    /** The line under "Take the tour": "Four tips, about 20 seconds". */
    fun aboutSubtitle(count: Int): String = "${number(count)} ${if (count == 1) "tip" else "tips"}, about 20 seconds"

    private fun number(n: Int): String = when (n) {
        1 -> "One"
        2 -> "Two"
        3 -> "Three"
        4 -> "Four"
        else -> n.toString()
    }

    /** The phrase a coach card carries for assistive tech, with the dots (which are not focusable) counted for it. */
    fun position(index: Int, count: Int): String = "Tip ${index + 1} of $count"
}
