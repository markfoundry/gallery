package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.settings.SettingsIndex
import org.junit.Assert.assertEquals
import org.junit.Test

class CardIconsTest {
    @Test
    fun theCardRowsThatDrawAnIconWellAreTheOnesTheLayoutRuleCounts() {
        // CardRow draws an icon for a card exactly when its key is in cardWellIcons, and SettingsIndexTest holds every group to a well
        // on each row or on none from SettingsIndex.iconWellCards: the two must name the same rows or that test checks nothing real.
        assertEquals(SettingsIndex.iconWellCards, cardWellIcons.keys)
    }
}
