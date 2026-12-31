package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.ui.backup.KeepGoing.Blocker
import com.markfoundry.gallery.ui.backup.KeepGoing.Phone
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "Keep backups going" card: what on this phone holds a backup back right now, in words, with the system screen that changes it. */
class KeepGoingTest {
    private val fine = Phone(batterySaver = false, unrestricted = true, notifications = true, mobileDataOnly = false, samsung = false)

    @Test
    fun nothingInTheWaySaysSo() {
        assertEquals(emptyList<Blocker>(), KeepGoing.blockers(fine))
        // Then the page shows no group at all: a card that says "nothing is wrong" is one more thing to read.
        val card = File("src/main/kotlin/com/markfoundry/gallery/ui/backup/KeepGoingCard.kt").readText()
        assertTrue(card.substringAfter("val blockers = KeepGoing.blockers(phone)").trimStart().startsWith("if (blockers.isEmpty()) return"))
    }

    @Test
    fun eachThingInTheWayIsOneRowInAFixedOrder() {
        assertEquals(listOf(Blocker.BATTERY_SAVER), KeepGoing.blockers(fine.copy(batterySaver = true)))
        assertEquals(listOf(Blocker.NOT_UNRESTRICTED), KeepGoing.blockers(fine.copy(unrestricted = false)))
        assertEquals(listOf(Blocker.NOTIFICATIONS_OFF), KeepGoing.blockers(fine.copy(notifications = false)))
        assertEquals(listOf(Blocker.MOBILE_DATA), KeepGoing.blockers(fine.copy(mobileDataOnly = true)))
        val all = KeepGoing.blockers(Phone(batterySaver = true, unrestricted = false, notifications = false, mobileDataOnly = true, samsung = true))
        assertEquals("what stops a run now comes first", listOf(Blocker.BATTERY_SAVER, Blocker.MOBILE_DATA, Blocker.NOT_UNRESTRICTED, Blocker.NOTIFICATIONS_OFF), all)
    }

    @Test
    fun everyRowSaysWhatItIsWhatItDoesAndWhereToChangeIt() {
        for (b in Blocker.entries) {
            assertTrue(b.name, b.title.isNotBlank() && b.body.isNotBlank() && b.button.isNotBlank())
            for (w in listOf(b.title, b.body, b.button)) assertFalse(w, '—' in w || '–' in w)
        }
        assertEquals("Battery saver is on", Blocker.BATTERY_SAVER.title)
        assertEquals("Battery use is not Unrestricted", Blocker.NOT_UNRESTRICTED.title)
        assertEquals("Notifications are off", Blocker.NOTIFICATIONS_OFF.title)
        assertEquals("The phone is on mobile data", Blocker.MOBILE_DATA.title)
    }

    @Test
    fun aSamsungPhoneGetsItsOwnStepsInWords() {
        assertEquals(null, KeepGoing.makerSteps(fine))
        assertEquals(
            "On a Samsung phone, also open Settings > Battery > Background usage limits > Never sleeping apps and add this app.",
            KeepGoing.makerSteps(fine.copy(samsung = true)),
        )
        assertTrue(KeepGoing.isSamsung("samsung") && KeepGoing.isSamsung("Samsung") && !KeepGoing.isSamsung("Google") && !KeepGoing.isSamsung(null))
    }

    @Test
    fun theCardOnlyOpensSystemScreensAndNeverAsksForTheExemptionItself() {
        val card = File("src/main/kotlin/com/markfoundry/gallery/ui/backup/KeepGoingCard.kt").readText()
        assertTrue("it reads the state", card.contains("isIgnoringBatteryOptimizations(") && card.contains("areNotificationsEnabled()") && card.contains("isPowerSaveMode"))
        // Asking Android for the exemption in a dialog needs a permission Play restricts: the card only opens the settings page.
        val all = SourceScan.files().joinToString("\n") { SourceScan.code(it.second) } + File("src/main/AndroidManifest.xml").readText()
        assertFalse(all.contains("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertTrue(card.contains("Settings.ACTION_APPLICATION_DETAILS_SETTINGS") && card.contains("Settings.ACTION_BATTERY_SAVER_SETTINGS") && card.contains("Settings.ACTION_APP_NOTIFICATION_SETTINGS") && card.contains("Settings.ACTION_WIFI_SETTINGS"))
        val page = File("src/main/kotlin/com/markfoundry/gallery/ui/backup/BackupEntry.kt").readText()
        assertTrue("on the Back up page, for a bucket", page.contains("keepGoing?.let { phone -> keepGoingItems(phone) { KeepGoingPhone.open(context, it) } }"))
        assertTrue(page.contains("value = if (isCloud) withContext(Dispatchers.IO) { KeepGoingPhone.read(context) } else null"))
        assertEquals(1, Regex("""item\(key = "keep-going"\)""").findAll(card).count())
    }
}
