package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.BackupWorkState
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.gallery.perf.ScanCondition
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupPageTextTest {
    private val us = Locale.US

    @Test
    fun backUpNowIsOffWhileARestoreFromTheBucketGoesAndSaysWhy() {
        assertEquals("Restoring from the cloud. Back up when it ends.", BackupPageText.RESTORING)
        // Going is queued or running: a backup then would find the restore holding the flag and do nothing.
        assertTrue(BackupPageText.restoring(RestoreState(RestoreStatus.GOING, total = 3)))
        for (status in RestoreStatus.entries - RestoreStatus.GOING) assertFalse(status.name, BackupPageText.restoring(RestoreState(status, total = 3)))
        assertTrue(BackupPageText.backUpNowEnabled(connected = true, heldByVault = false, restoring = false))
        assertFalse(BackupPageText.backUpNowEnabled(connected = true, heldByVault = false, restoring = true))
        assertFalse(BackupPageText.backUpNowEnabled(connected = false, heldByVault = false, restoring = false))
        assertFalse(BackupPageText.backUpNowEnabled(connected = true, heldByVault = true, restoring = false))
    }

    @Test
    fun theStartOfBackUpNowStartsNothingWhileARestoreGoesAndSaysSo() {
        var restoring = true
        var started = 0
        var refused = 0
        val start = StartBackup(restoringNow = { restoring }, start = { started++ }, refuse = { refused++ })
        assertTrue(start.restoring)
        start()
        assertEquals("nothing started under a restore", 0, started)
        assertEquals("and the tap is answered, not dropped", 1, refused)
        // The restore ended: the same handle starts a backup (it reads the restore's state at the tap, not when it was made).
        restoring = false
        assertFalse(start.restoring)
        start()
        assertEquals(1, started)
        assertEquals(1, refused)
    }

    @Test
    fun theCloudLinesSayWhatIsMissingWhatIsAllowedAndWhatTheRunWaitsFor() {
        assertEquals("The key is missing on this phone. Set it up again.", BackupPageText.cloudDestination(hasKey = false, allowed = true, chargingOnly = true))
        assertTrue(BackupPageText.cloudDestination(hasKey = true, allowed = false, chargingOnly = true).startsWith("Not allowed."))
        assertEquals("Encrypted on this phone, then sent on Wi-Fi while charging", BackupPageText.cloudDestination(true, true, true))
        assertEquals("Encrypted on this phone, then sent on Wi-Fi", BackupPageText.cloudDestination(true, true, false))
        assertEquals("Waiting for Wi-Fi and the charger", BackupPageText.cloudQueued(true))
        assertEquals("Waiting for Wi-Fi", BackupPageText.cloudQueued(false))
        assertEquals("Could not reach the cloud. Trying again in about 4 minutes.", BackupPageText.cloudRetry(retryAtMs = 1_000_000 + 4 * 60_000, nowMs = 1_000_000))
        assertEquals("a part of a minute is a minute", "Could not reach the cloud. Trying again in about a minute.", BackupPageText.cloudRetry(1_000_000 + 20_000, 1_000_000))
        assertEquals("part of a minute rounds up, so 'about 1 minute' is never said of 90 seconds", "Could not reach the cloud. Trying again in about 2 minutes.", BackupPageText.cloudRetry(1_000_000 + 90_000, 1_000_000))
        assertEquals("a wait that is over only waits for the network now", null, BackupPageText.cloudRetry(1_000_000, 1_000_000))
        assertEquals(null, BackupPageText.cloudRetry(0, 1_000_000))
    }

    @Test
    fun aRunThatWaitsForATimeOfItsOwnNeverSaysItWaitsForTheNetworkAndTheCharger() {
        val now = 1_000_000L
        assertEquals("Starting again in about 4 minutes.", BackupPageText.cloudStartsAgain(now + 4 * 60_000, now))
        assertEquals("Starting again in about a minute.", BackupPageText.cloudStartsAgain(now + 20_000, now))
        assertEquals("rounded up like the retry's", "Starting again in about 2 minutes.", BackupPageText.cloudStartsAgain(now + 90_000, now))
        assertNull("a time that has come is no wait", BackupPageText.cloudStartsAgain(now, now))
        assertNull(BackupPageText.cloudStartsAgain(now - 5, now))
        assertNull("no time waits", BackupPageText.cloudStartsAgain(0, now))
        // The line of queued work: the bucket's retry first, then a time, then what it waits for.
        assertEquals("Could not reach the cloud. Trying again in about 2 minutes.", BackupPageText.cloudQueuedLine(now + 90_000, now + 20_000, now, true))
        assertEquals("Starting again in about a minute.", BackupPageText.cloudQueuedLine(0, now + 20_000, now, true))
        assertEquals("Starting again in about a minute.", BackupPageText.cloudQueuedLine(now - 1, now + 20_000, now, false))
        assertEquals("only now does it wait for the network and the charger", "Waiting for Wi-Fi and the charger", BackupPageText.cloudQueuedLine(0, now - 1, now, true))
        assertEquals("Waiting for Wi-Fi", BackupPageText.cloudQueuedLine(0, 0, now, false))
    }

    @Test
    fun theCardUsesTheQueuedLineAndIsDrawnAgainFromBothTimes() {
        // The card is a composable: what it calls is read from the source (the lines themselves are pinned above).
        val entry = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        assertTrue(entry.contains("BackupPageText.cloudQueuedLine(retryAt, startsAt, nowMs, BackupScheduler.needsCharger(work.queuedAuto, cloud.chargingOnly))"))
        assertTrue(entry.contains("delay(BackupPageText.cloudQueuedRedrawMs(retryAt, startsAt, value) ?: break)"))
        assertTrue("it is drawn again when either time changes", entry.contains("produceState(System.currentTimeMillis(), retryAt, startsAt)"))
        assertFalse("never the network-and-charger line on its own for queued cloud work", entry.contains("BackupPageText.cloudQueued(cloud.chargingOnly)"))
    }

    @Test
    fun theQueuedLineIsDrawnAgainAtTheSoonestChangeOfEitherTimeAndNeverWhenNoTimeWaits() {
        val now = 1_000_000L
        assertEquals(20_000L, BackupPageText.cloudQueuedRedrawMs(now + 240_000, now + 20_000, now))
        assertEquals(60_000L, BackupPageText.cloudQueuedRedrawMs(now + 240_000, 0, now))
        assertEquals(30_000L, BackupPageText.cloudQueuedRedrawMs(0, now + 90_000, now))
        assertNull(BackupPageText.cloudQueuedRedrawMs(0, 0, now))
        assertNull(BackupPageText.cloudQueuedRedrawMs(now, now - 1, now))
    }

    @Test
    fun theFoldersLine() {
        assertEquals("No folders chosen", BackupPageText.folders(emptyList()))
        assertEquals("Camera", BackupPageText.folders(listOf("Camera")))
        assertEquals("Camera and Screenshots", BackupPageText.folders(listOf("Screenshots", "Camera")))
        assertEquals("Camera and 2 more", BackupPageText.folders(listOf("WhatsApp Images", "Camera", "Screenshots")))
    }

    @Test
    fun theFoldersLineKeepsCameraFirstAndTheRestInOrder() {
        assertEquals("Camera and 2 more", BackupPageText.folders(listOf("Zebra", "Apple", "Camera")))
    }

    @Test
    fun theDestinationLine() {
        assertEquals("Connected, 112 GB free", BackupPageText.destination(DestState.CONNECTED, 112_000_000_000L, us))
        assertEquals("Connected", BackupPageText.destination(DestState.CONNECTED, null, us))
        assertEquals("Not connected. Plug it in to back up.", BackupPageText.destination(DestState.NOT_CONNECTED, null, us))
        assertEquals("${AppInfo.NAME} can no longer write here. Choose it again.", BackupPageText.destination(DestState.NO_ACCESS, null, us))
        assertEquals("Checking", BackupPageText.destination(DestState.CHECKING, null, us))
    }

    @Test
    fun theProgressLine() {
        assertEquals("Getting ready", BackupTop.running(BackupWorkState(queued = true), us))
        assertEquals("Getting ready", BackupTop.running(BackupWorkState(running = true), us))
        val going = BackupWorkState(running = true, done = 12, total = 214, bytesDone = 40_000_000, bytesTotal = 1_200_000_000)
        assertEquals("Backing up 12 of 214", BackupTop.running(going, us))
        assertEquals("40.0 MB of 1.2 GB", BackupTop.runningDetail(going, us))
        assertEquals("Backing up 3 of 3", BackupTop.running(BackupWorkState(running = true, done = 3, total = 3), us))
        assertEquals("no sizes known, no line", "", BackupTop.runningDetail(BackupWorkState(running = true, done = 3, total = 3), us))
    }

    @Test
    fun theProgressFraction() {
        assertEquals(0f, BackupPageText.fraction(BackupWorkState(running = true)), 0f)
        assertEquals(0.5f, BackupPageText.fraction(BackupWorkState(running = true, done = 1, total = 2)), 0f)
        assertEquals(0.25f, BackupPageText.fraction(BackupWorkState(running = true, done = 1, total = 4, bytesDone = 25, bytesTotal = 100)), 0f)
    }

    @Test
    fun aLibraryWithNothingToBackUpIsSaidSo() {
        assertEquals("Everything is backed up", BackupPageText.pending(0, us))
        // With only some photos visible "everything" would be a lie: it speaks of what can be seen.
        assertEquals("The photos ${AppInfo.NAME} can see are backed up", BackupPageText.pending(0, us, partial = true))
        assertEquals("3 items to back up", BackupPageText.pending(3, us, partial = true))
        assertTrue(BackupPageText.PARTIAL_ACCESS.contains("only some of your photos and videos, so only those are backed up"))
        assertEquals("App settings", BackupPageText.PARTIAL_BUTTON)
        assertEquals("1 item to back up", BackupPageText.pending(1, us))
        assertEquals("1,204 items to back up", BackupPageText.pending(1_204, us))
    }

    @Test
    fun theLayoutExample() {
        assertEquals("Files go in folders like 2026/12/IMG_1.jpg", BackupPageText.layout(com.markfoundry.sealedbucket.domain.BackupArrangement.BY_DATE))
        assertEquals("Files go in folders like DCIM/Camera/IMG_1.jpg", BackupPageText.layout(com.markfoundry.sealedbucket.domain.BackupArrangement.MIRROR))
    }

    @Test
    fun thePlacesNoteNamesThePermissionAndTheEffect() {
        assertTrue(BackupPageText.PLACES_HIDDEN.contains("Photo locations"))
        assertTrue(BackupPageText.PLACES_HIDDEN.contains("copies do not keep where a photo was taken"))
        // A bucket gets the banner too, with what is true of it: a copy made without the place is not sent again later.
        assertEquals(BackupPageText.PLACES_HIDDEN, BackupPageText.placesHidden(cloud = false))
        val cloud = BackupPageText.placesHidden(cloud = true)
        assertTrue(cloud.contains("Photo locations"))
        assertTrue(cloud.contains("Copies made without it have no place, and they are not sent again when you allow it later."))
        assertEquals("Allow", BackupPageText.PLACES_BUTTON)
        val page = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        assertFalse("not for a drive alone", page.contains("if (tree != null && placesHidden)"))
        assertTrue(page.contains("if (placesHidden) {"))
        assertTrue(page.contains("text = BackupPageText.placesHidden(isCloud)"))
        assertTrue("the button asks Android, and opens the app's settings when Android will not ask", page.contains("askPlaces.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)"))
        assertTrue(page.contains("if (overview?.partial == true) {"))
        assertTrue(page.contains("BackupTop.headline(kind, overview?.pending ?: 0, overview?.partial == true, removed = overview?.removed ?: 0),"))
    }

    @Test
    fun filesTheDriveRefusedAreCountedInTheirOwnLine() {
        assertEquals("", BackupPageText.tooBig(0))
        assertEquals("1 file is too big for this drive", BackupPageText.tooBig(1))
        assertEquals("1,204 files are too big for this drive", BackupPageText.tooBig(1_204, java.util.Locale.US))
        assertEquals("1 file is too big for the cloud", BackupPageText.tooBig(1, cloud = true))
        assertEquals("1,204 files are too big for the cloud", BackupPageText.tooBig(1_204, java.util.Locale.US, cloud = true))
    }

    @Test
    fun aPauseForHeatOrMemoryGoesByItselfAndOneForTheBatteryNamesWhatToChange() {
        assertEquals("Paused: phone is warm. It will continue on its own.", BackupPageText.pausedLine(ScanCondition.Paused(Reason.THERMAL)))
        assertEquals("Paused: low memory. It will continue on its own.", BackupPageText.pausedLine(ScanCondition.Paused(Reason.LOW_MEMORY)))
        // The retries come after longer and longer waits and run only once these are gone: "on its own" would be false for someone who keeps them.
        assertEquals("Paused: battery saver is on. Turn off battery saver to back up now.", BackupPageText.pausedLine(ScanCondition.Paused(Reason.BATTERY_SAVER)))
        assertEquals("Paused: battery is low. Charge the phone to back up now.", BackupPageText.pausedLine(ScanCondition.Paused(Reason.LOW_BATTERY)))
    }

    @Test
    fun otherLinesAreLeftAloneAndARunningScanHasNothingToSay() {
        assertEquals("Slowed: low memory", BackupPageText.pausedLine(ScanCondition.Slowed(Reason.LOW_MEMORY)))
        assertEquals("Waiting: Smart search is scanning", BackupPageText.pausedLine(ScanCondition.Waiting("Smart search")))
        assertNull(BackupPageText.pausedLine(ScanCondition.Running))
    }

    @Test
    fun theFooterNamesTheBucketAndSaysFreeUpSpaceIsForDriveBackups() {
        val code = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        val at = code.indexOf("\"Backup copies go only to")
        assertTrue("the footer for a drive or no destination is on the page", at > 0)
        val branch = code.substring(at, code.indexOf("},", at))
        val footer = Regex("\"([^\"]*)\"").findAll(branch).joinToString("") { it.groupValues[1] }
        assertTrue("the page offers the cloud, so the copies may go to a bucket: $footer", "folder, drive or cloud you choose" in footer)
        assertFalse("not the old claim that only a folder or drive is used", "only to the folder or drive" in footer)
        assertTrue("Free up space works with a drive backup only: $footer", "separate step for drive backups" in footer)
        assertTrue(footer, "moves them to Trash first" in footer && "Neither backup deletes anything from the phone" in footer)
        assertFalse("no em dash", '\u2014' in footer)
    }

    @Test
    fun theAutomaticSwitchWaitsForADriveToBeTurnedOnButCanAlwaysBeTurnedOff() {
        assertEquals("Back up when the drive is there", BackupPageText.AUTO_TITLE)
        assertEquals("Starts a backup of new photos when you open the app.", BackupPageText.autoSummary(hasDrive = true))
        assertEquals("Choose a folder or drive first.", BackupPageText.autoSummary(hasDrive = false))
        assertFalse("a default is a state, not help", "default" in BackupPageText.autoSummary(true).lowercase())
        // No drive and off: cannot be turned on. No drive and ON ("Stop using" keeps the choice for the next drive): it can be turned off, and says so.
        assertFalse(BackupPageText.autoEnabled(hasDrive = false, on = false))
        assertTrue("a user can always turn it off", BackupPageText.autoEnabled(hasDrive = false, on = true))
        assertTrue(BackupPageText.autoEnabled(hasDrive = true, on = false))
        assertTrue(BackupPageText.autoEnabled(hasDrive = true, on = true))
        assertEquals("On, and it starts with the next drive you choose. Tap to turn it off.", BackupPageText.autoSummary(hasDrive = false, on = true))
        val code = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        val row = code.substring(code.indexOf("val hasDrive = tree != null"), code.indexOf("item(key = \"privacy\")"))
        assertTrue("the enabled state comes from the rule", row.contains("val autoEnabled = BackupPageText.autoEnabled(hasDrive, config.autoOnOpen)"))
        assertTrue("on the row", Regex("""RowSurface\(\s*segmentShape\(0, 1\),\s*enabled = autoEnabled,""").containsMatchIn(row))
        assertTrue("on its switch and its text", row.contains("SettingSwitch(config.autoOnOpen, enabled = autoEnabled") && Regex("""autoSummary\(hasDrive, config\.autoOnOpen\),\s*enabled = autoEnabled,""").containsMatchIn(row))
        // A tap on the row turns it the other way, which is what turns it off with no drive.
        assertTrue(row.contains("val turnOn = !config.autoOnOpen"))
    }

    @Test
    fun aFolderRowIsReadWithItsCountAndItsUnit() {
        assertEquals("Camera, 10 items", BackupPageText.folderSpoken("Camera", 10, us))
        assertEquals("Screenshots, 1 item", BackupPageText.folderSpoken("Screenshots", 1, us))
        assertEquals("Download, 1,204 items", BackupPageText.folderSpoken("Download", 1204, us))
    }

    @Test
    fun theCentredColumnIsSixHundredDpWideOnAWideScreenAndTheSixteenDpMarginsOnAPhone() {
        val spacing = com.markfoundry.gallery.ui.theme.Spacing
        fun contentWidth(screen: Float) = screen - 2 * spacing.centredSide(androidx.compose.ui.unit.Dp(screen)).value
        assertEquals("a phone keeps its margins", 16f, spacing.centredSide(androidx.compose.ui.unit.Dp(400f)).value, 0f)
        assertEquals(368f, contentWidth(400f), 0f)
        assertEquals("a screen of exactly the column keeps its margins", 16f, spacing.centredSide(androidx.compose.ui.unit.Dp(600f)).value, 0f)
        assertEquals("a wide screen centres a column that is the same width as before, margins inside", 173f, spacing.centredSide(androidx.compose.ui.unit.Dp(914f)).value, 0f)
        assertEquals(568f, contentWidth(914f), 0f)
        assertEquals(568f, contentWidth(1280f), 0f)
    }

    @Test
    fun widePagesGetACentredColumnAndTheHeroButtonsKeepCentredLabelsAndASixteenDpGap() {
        val entry = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        val form = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/backup/CloudSetupPage.kt" }.second)
        for ((name, code) in listOf("BackupEntry" to entry, "CloudSetupPage" to form)) {
            assertTrue("$name centres its column with the padding of the screen width", code.contains("Spacing.centredSide(maxWidth)"))
            assertFalse("$name keeps the page the whole width, so a scroll beside the column still moves it", code.contains(".widthIn(max = Spacing.contentMaxWidth)") || code.contains(".wrapContentWidth("))
        }
        assertTrue("the list pads both sides by the centred width", entry.contains("PaddingValues(start = side, end = side,"))
        assertTrue("the form pads both sides by the centred width", form.contains(".padding(horizontal = side, vertical = Spacing.m)"))
        val hero = entry.substring(entry.indexOf("Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {"), entry.indexOf("} else {", entry.indexOf("FilledTonalButton(onClick = onChooseCloud,")))
        // One main button and a tonal one, both the width of the card.
        assertTrue(hero, hero.contains("textAlign = TextAlign.Center") && hero.indexOf("Button(onClick = onChoose,") in 0 until hero.indexOf("FilledTonalButton(onClick = onChooseCloud,"))
        assertEquals(hero, 2, hero.split("Modifier.fillMaxWidth()").size - 1)
        assertEquals("the gap is the 16 dp step", 16f, com.markfoundry.gallery.ui.theme.Spacing.m.value, 0f)
        assertEquals(600f, com.markfoundry.gallery.ui.theme.Spacing.contentMaxWidth.value, 0f)
    }

    @Test
    fun withFilesDeletedFromTheCloudEverythingIsNeverSaidToBeBackedUp() {
        assertEquals("Everything else is backed up", BackupPageText.pending(0, us, removed = 2))
        assertEquals("The other photos ${AppInfo.NAME} can see are backed up", BackupPageText.pending(0, us, partial = true, removed = 2))
        for (removed in listOf(1, 2, 1_204)) for (partial in listOf(false, true)) {
            assertFalse(BackupPageText.pending(0, us, partial, removed).startsWith("Everything is backed up"))
        }
        assertEquals("3 items to back up", BackupPageText.pending(3, us, removed = 2))
        assertEquals("2 files were deleted from your cloud and are left out.", BackupPageText.removedLine(2, us))
        assertEquals("1 file was deleted from your cloud and is left out.", BackupPageText.removedLine(1, us))
        assertEquals("1,204 files were deleted from your cloud and are left out.", BackupPageText.removedLine(1_204, us))
        assertEquals("", BackupPageText.removedLine(0, us))
    }
}
