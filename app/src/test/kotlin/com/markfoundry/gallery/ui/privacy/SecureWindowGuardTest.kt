package com.markfoundry.gallery.ui.privacy

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

class SecureWindowGuardTest {
    /**
     * "Hide app preview in recent apps" is about the app, not one screen: every activity that draws the library or what
     * another app handed over takes the setting, so Open with and the picker do not leave a card behind.
     */
    @Test
    fun everyActivityThatDrawsContentHonoursHideAppPreview() {
        val activities = SourceScan.files().filter { (_, f) -> SourceScan.code(f).contains("ComponentActivity()") }
        assertTrue("found the activities", activities.size >= 3)
        val missing = activities.filter { (_, f) ->
            val text = SourceScan.code(f)
            !(text.contains("hideRecentsPreview") && (text.contains("VaultSecureWindow()") || text.contains("SecureAppWindow(")))
        }.map { it.first }
        assertTrue("These activities ignore hideRecentsPreview: $missing", missing.isEmpty())
    }
}
