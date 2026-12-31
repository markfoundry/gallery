package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.MobileData
import com.markfoundry.gallery.backup.MobileData.Link
import com.markfoundry.gallery.ui.backup.KeepGoing.Blocker
import com.markfoundry.gallery.ui.models.Connection
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words of "Back up new items on mobile data", and that the page uses them where it should. */
class MobileTextTest {
    private val uk = Locale.UK
    private val mobile = Link(Connection.MOBILE, roaming = false, dataSaver = false)
    private val mb = 1_000_000L

    @Test
    fun theSwitchSaysWhatItDoesAndWhyItIsNotAvailable() {
        assertEquals("Back up new items on mobile data", MobileText.TITLE)
        assertEquals("Off. The automatic backup waits for Wi-Fi.", MobileText.summary(autoOn = true, allowed = false, limitBytes = 0, locale = uk))
        val on = MobileText.summary(autoOn = true, allowed = true, limitBytes = 0, locale = uk)
        assertEquals("On. Photos and videos you add from now on are also sent over mobile data when there is no Wi-Fi, up to 300 MB a day, on battery too, never while roaming. Everything else waits for Wi-Fi.", on)
        assertTrue(MobileText.summary(true, true, 1_000 * mb, uk).contains("up to 1.0 GB a day"))
        val unavailable = MobileText.summary(autoOn = false, allowed = false, limitBytes = 0, locale = uk)
        assertEquals("Not available while \"Back up automatically while charging on Wi-Fi\" is off: this only adds to the automatic backup.", unavailable)
        assertEquals("with the automatic backup off it says so even if it was allowed before", unavailable, MobileText.summary(false, true, 0, uk))
        assertTrue(MobileText.enabled(autoOn = true, allowed = false))
        assertFalse("nothing to turn on without the automatic backup", MobileText.enabled(autoOn = false, allowed = false))
        assertTrue("turning it off is always possible", MobileText.enabled(autoOn = false, allowed = true))
    }

    @Test
    fun theQuestionSaysEverythingThePermissionCovers() {
        assertEquals("Use mobile data for new items?", MobileText.ASK_TITLE)
        val body = MobileText.askBody(0, uk)
        assertEquals(
            "Photos and videos you add from now on are encrypted on this phone and sent over mobile data when there is no Wi-Fi, up to 300 MB a day and never while roaming. " +
                "Your existing library, and anything bigger than what is left of the day's limit, wait for Wi-Fi. This uses your data plan.",
            body,
        )
        assertTrue(MobileText.askBody(100 * mb, uk).contains("up to 100 MB a day"))
        assertEquals("Allow mobile data", MobileText.ALLOW)
        assertEquals("Not now", MobileText.NOT_NOW)
    }

    @Test
    fun theLimitHasThreeChoicesAndTheDefaultIsTheMiddleOne() {
        assertEquals(listOf("100 MB", "300 MB", "1.0 GB"), MobileText.limitLabels(uk))
        assertEquals(1, MobileText.limitIndex(0))
        assertEquals(0, MobileText.limitIndex(100 * mb))
        assertEquals(2, MobileText.limitIndex(1_000 * mb))
        assertEquals("a value nobody could choose is the default", 1, MobileText.limitIndex(5))
        assertTrue(MobileText.LIMIT_SUMMARY.contains("waits whole for Wi-Fi"))
    }

    @Test
    fun thePageSaysWhatNewItemsWaitFor() {
        fun line(link: Link? = mobile, fresh: Int = 3, waiting: Int = 0, spent: Long = 0, on: Boolean = true) = MobileText.line(on, link, fresh, waiting, spent, 300 * mb, uk)
        assertNull("off: nothing", line(on = false))
        assertNull("nothing new and nothing sent: nothing", line(fresh = 0))
        assertEquals("Mobile data: 120 MB of 300 MB used today.", line(fresh = 0, spent = 120 * mb))
        assertEquals("Mobile data is allowed for new items: 3 new items wait to be sent when there is no Wi-Fi (0 B of 300 MB used today).", line())
        assertEquals("Mobile data is allowed for new items: 1 new item waits to be sent when there is no Wi-Fi (0 B of 300 MB used today).", line(fresh = 1))
        assertEquals("Waiting for Wi-Fi: 3 items are bigger than what is left of today's limit for mobile data (250 MB of 300 MB used today).", line(waiting = 3, spent = 250 * mb))
        assertEquals("Waiting for Wi-Fi: 1 item is bigger than what is left of today's limit for mobile data (250 MB of 300 MB used today).", line(fresh = 1, waiting = 1, spent = 250 * mb))
        assertEquals(
            "Mobile data is allowed for new items: 2 can go without Wi-Fi. Waiting for Wi-Fi: 1 item is bigger than what is left of today's limit (250 MB of 300 MB used today).",
            line(waiting = 1, spent = 250 * mb),
        )
        assertEquals("Today's limit for mobile data is used (300 MB of 300 MB used today): 3 new items wait for Wi-Fi, or for tomorrow.", line(waiting = 3, spent = 300 * mb))
        assertTrue(line(waiting = 3, spent = 301 * mb)!!.startsWith("Today's limit for mobile data is used"))
        assertEquals("The phone is roaming, so 3 new items wait for Wi-Fi.", line(link = mobile.copy(roaming = true)))
        assertEquals(
            "Data Saver is on, so 3 new items wait for Wi-Fi. Android's Data Saver settings decide whether this app may use mobile data in the background.",
            line(link = mobile.copy(dataSaver = true)),
        )
        assertEquals("the link not read yet: the limit's own line", "Mobile data is allowed for new items: 3 new items wait to be sent when there is no Wi-Fi (0 B of 300 MB used today).", line(link = null))
        // On Wi-Fi nothing here is wrong: the items go with the Wi-Fi backup, and the line says only that mobile data is allowed.
        assertTrue(line(link = mobile.copy(connection = Connection.WIFI))!!.startsWith("Mobile data is allowed for new items"))
    }

    @Test
    fun theSentencesThatSaidUnmeteredOnlySayWhatIsTrueWhileItIsOn() {
        assertEquals(CloudText.CHARGING_SUMMARY, MobileText.chargingSummary(false))
        assertEquals(CloudText.CHARGING_SUMMARY + " New items you allowed on mobile data wait for neither.", MobileText.chargingSummary(true))
        val base = BackupPageText.cloudDestination(hasKey = true, allowed = true, chargingOnly = true)
        assertEquals(base, MobileText.destination(base, mobileOn = false, allowed = true))
        assertEquals("$base. New items also go on mobile data.", MobileText.destination(base, mobileOn = true, allowed = true))
        val refused = BackupPageText.cloudDestination(hasKey = true, allowed = false, chargingOnly = true)
        assertEquals("a bucket that is not allowed sends nothing, on any network", refused, MobileText.destination(refused, mobileOn = true, allowed = false))
        assertEquals(
            "Photos and videos are encrypted on this phone, then sent on an unmetered network (usually Wi-Fi) to the cloud you chose, and only while you allow it. ",
            MobileText.privacyLead(false),
        )
        assertEquals("Photos and videos are encrypted on this phone, then sent on Wi-Fi or another connection that is not mobile data, or on mobile data for the new items you allowed, to your cloud, and only while you allow it. ", MobileText.privacyLead(true))
        val phone = KeepGoing.Phone(batterySaver = false, unrestricted = true, notifications = true, mobileDataOnly = true, samsung = false)
        assertEquals(listOf(Blocker.MOBILE_DATA), KeepGoing.blockers(phone))
        assertEquals(listOf(Blocker.MOBILE_DATA_NEW_ONLY), KeepGoing.blockers(phone.copy(mobileAllowed = true)))
        assertEquals("New items go on mobile data, up to the limit a day. Everything else waits for Wi-Fi.", Blocker.MOBILE_DATA_NEW_ONLY.body)
        assertEquals(emptyList<Blocker>(), KeepGoing.blockers(phone.copy(mobileDataOnly = false, mobileAllowed = true)))
    }

    @Test
    fun aQueuedMobileRunSaysWhatItWaitsFor() {
        val now = 1_800_000_000_000L
        assertNull("the Wi-Fi backup's own line is shown", MobileText.queuedLine(mobile = false, retryAtMs = 0, startsAtMs = 0, nowMs = now))
        assertEquals("Waiting for mobile data or Wi-Fi, not roaming", MobileText.queuedLine(true, 0, 0, now))
        assertEquals("Could not reach the cloud. Trying again in about 2 minutes.", MobileText.queuedLine(true, now + 90_000, 0, now))
        assertEquals("Starting again in about a minute.", MobileText.queuedLine(true, 0, now + 20_000, now))
    }

    @Test
    fun noDashAndUkSpellingInAnyOfIt() {
        val words = listOf(
            MobileText.TITLE, MobileText.OFF, MobileText.NEEDS_AUTO, MobileText.ASK_TITLE, MobileText.askBody(0, uk), MobileText.ALLOW, MobileText.NOT_NOW, MobileText.LIMIT_TITLE,
            MobileText.LIMIT_SUMMARY, MobileText.QUEUED, MobileText.summary(true, true, 0, uk), MobileText.chargingSummary(true), MobileText.privacyLead(true),
            Blocker.MOBILE_DATA_NEW_ONLY.body,
        ) + listOf(0 to 0, 3 to 0, 3 to 1, 3 to 3).flatMap { (f, w) -> listOf(mobile, mobile.copy(roaming = true), mobile.copy(dataSaver = true)).mapNotNull { MobileText.line(true, it, f, w, 250 * mb, 300 * mb, uk) } }
        for (w in words) {
            assertFalse(w, '—' in w || '–' in w)
            assertFalse(w, Regex("""\b(4G|5G|LTE|cellular)\b""").containsMatchIn(w))
            // The owner's words (31 Dec): "cloud", never the storage word; and no network jargon in anything new.
            if (w != MobileText.chargingSummary(true)) assertFalse(w, Regex("""(?i)\b(bucket|unmetered|ledger)\b""").containsMatchIn(w))
        }
    }

    // ---- the page

    private val page by lazy { SourceScan.code(SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second) }

    @Test
    fun thePageHasOneSwitchForItThatTurnsOnOnlyThroughTheQuestion() {
        assertEquals(1, Regex("""item\(key = "cloud-mobile"\)""").findAll(page).count())
        val row = page.substringAfter("item(key = \"cloud-mobile\")").substringBefore("item(key = \"cloud-mobile-limit\")")
        assertTrue("next to the automatic backup's switch", page.indexOf("item(key = \"cloud-auto\")") < page.indexOf("item(key = \"cloud-mobile\")") && page.indexOf("item(key = \"cloud-mobile\")") < page.indexOf("item(key = \"cloud-duplicates\")"))
        // The row itself never turns it on: it only opens the question.
        assertFalse(row.contains("withMobileData(true"))
        assertTrue(row.contains("mobileAsk = true"))
        // Off needs no question, takes the looks away and stops a mobile run that is going.
        val off = row.substringAfter("if (cloud.mobileAllowed) {").substringBefore("} else {")
        assertTrue(off.indexOf("cloudState?.update { it.withMobileData(false, 0) }") in 0 until off.indexOf("CloudAuto.ensure(context)"))
        assertTrue(off.indexOf("CloudAuto.ensure(context)") < off.indexOf("BackupScheduler.cancelMobile(context)"))
        assertFalse(off.contains("mobileAsk"))
        assertTrue(row.contains("val usable = MobileText.enabled(cloud.autoBackup, cloud.mobileAllowed)") && row.contains("enabled = usable,"))
        assertTrue(row.contains("RowContent(title = MobileText.TITLE, supporting = MobileText.rowLine(cloud.autoBackup, cloud.mobileAllowed, cloud.mobileLimitBytes), enabled = usable)"))
        assertTrue(row.contains("semantics = { toggleableState = ToggleableState(cloud.mobileAllowed) }"))
        assertTrue(row.contains("Modifier.testTag(\"backup-mobile-data-switch\")"))
    }

    @Test
    fun theQuestionIsTheOnlyPlaceThatTurnsItOnAndItKeepsTheMoment() {
        val all = SourceScan.appFiles().joinToString("\n") { SourceScan.code(it.second) }
        assertEquals(1, Regex("""withMobileData\(true""").findAll(all).count())
        val ask = page.substringAfter("if (mobileAsk) {").substringBefore("if (showCode)")
        assertTrue(ask.contains("title = { Text(MobileText.ASK_TITLE) }") && ask.contains("text = { Text(MobileText.askBody(cloud.mobileLimitBytes)) }"))
        val allow = ask.substringAfter("confirmButton = {").substringBefore("dismissButton = {")
        assertTrue(allow.indexOf("cloudState?.update { it.withMobileData(true, System.currentTimeMillis()) }") in 0 until allow.indexOf("CloudAuto.ensure(context)"))
        assertTrue(allow.contains("Text(MobileText.ALLOW)"))
        val notNow = ask.substringAfter("dismissButton = {")
        assertTrue(notNow.contains("Text(MobileText.NOT_NOW)"))
        assertFalse("Not now changes nothing", notNow.contains("withMobileData") || notNow.contains("CloudAuto"))
        assertFalse("closing it another way changes nothing", ask.substringBefore("title = {").contains("withMobileData"))
        assertTrue(ask.contains("testTag(\"backup-mobile-data-allow-btn\")") && ask.contains("testTag(\"backup-mobile-data-not-now-btn\")"))
    }

    @Test
    fun theLimitRowOffersTheThreeChoicesAndIsOffWhileMobileDataIs() {
        val row = page.substringAfter("item(key = \"cloud-mobile-limit\")").substringBefore("item(key = \"cloud-duplicates\")")
        assertTrue(row.contains("labels = MobileText.limitLabels(),") && row.contains("selected = MobileText.limitIndex(cloud.mobileLimitBytes),"))
        assertTrue(row.contains("onSelect = { i -> cloudState?.update { it.copy(mobileLimitBytes = MobileData.LIMITS[i]) } },"))
        assertTrue(row.contains("enabled = mobileOn,"))
        assertTrue(page.contains("val mobileOn = isCloud && cloud.autoBackup && cloud.mobileAllowed"))
    }

    @Test
    fun thePageUsesTheLinesAndReadsTheLinkOnlyWhileItIsOn() {
        assertTrue(page.contains("MobileText.line(mobileOn && !work.running, mobileLink, overview?.mobileNew ?: 0, overview?.mobileWaiting ?: 0, MobileData.spent(watch, MobileData.dayOf(System.currentTimeMillis())), cloud.mobileLimitBytes)"))
        assertTrue(page.contains("value = if (mobileOn) withContext(Dispatchers.IO) { MobileRun.link(context) } else null"))
        assertTrue(page.contains("MobileText.queuedLine(work.queuedMobile, retryAt, startsAt, nowMs) ?: BackupPageText.cloudQueuedLine(retryAt, startsAt, nowMs, BackupScheduler.needsCharger(work.queuedAuto, cloud.chargingOnly))"))
        // The charger rule's whole sentence, and the switch's, are in the page's sheet; the rows say one line each.
        val sheet = BackupPageText.how(chosen = true, isCloud = true, autoOn = true, mobileOn = true, mobileAllowed = true, mobileLimitBytes = 0, makerSteps = null, locale = uk)
        assertTrue(sheet.any { MobileText.chargingSummary(true) in it.second })
        assertTrue(sheet.any { it.second == MobileText.summary(true, true, 0, uk) })
        assertTrue(page.contains("BackupPageText.how(config.hasDestination, isCloud, cloud.autoBackup, mobileOn, cloud.mobileAllowed, cloud.mobileLimitBytes, keepGoing?.let(KeepGoing::makerSteps))"))
        assertEquals("On, up to 300 MB a day. Never while roaming.", MobileText.rowLine(autoOn = true, allowed = true, limitBytes = 0, locale = uk))
        assertEquals(MobileText.OFF, MobileText.rowLine(true, false, 0, uk))
        assertEquals(MobileText.NEEDS_AUTO, MobileText.rowLine(false, true, 0, uk))
        assertTrue(page.contains("MobileText.privacyLead(mobileOn) +"))
        assertEquals("under the cloud's own row: the top card says the state", 1, Regex("""MobileText\.destination\(BackupPageText\.cloudDestination\(hasKey, cloud\.allowed, cloud\.chargingOnly\)""").findAll(page).count())
        assertTrue("the card is told by the page, which has the stores open", page.contains("val keepGoing = keepGoingRead?.copy(mobileAllowed = mobileOn)"))
        assertTrue("the count is taken again when the switch or the limit changes", page.contains("produceState<BackupOverview?>(null, items, config, work.active, cloud.mobileAllowed, cloud.mobileLimitBytes)"))
    }
}
