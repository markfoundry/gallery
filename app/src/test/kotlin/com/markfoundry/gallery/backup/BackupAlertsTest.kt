package com.markfoundry.gallery.backup

import androidx.work.WorkInfo
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the backup tells the user when its page is not on screen: the words, and that it never becomes a stream of notices. */
class BackupAlertsTest {
    private val hour = 60 * 60_000L

    @Test
    fun theDailyLimitIsSaidInTheWordsTheOwnerChose() {
        val a = BackupAlerts.timeLimit()
        assertEquals(BackupAlert.Kind.TIME_LIMIT, a.kind)
        assertEquals("Backup paused by Android after 6 hours", a.title)
        assertEquals("It continues on its own.", a.text)
    }

    @Test
    fun theSameKindIsSaidOnceADay() {
        val t0 = 1_000_000_000L
        var state = BackupWatchState()
        assertTrue("never said before", BackupAlerts.mayPost(BackupAlert.Kind.TIME_LIMIT, state, t0))
        state = BackupAlerts.posted(BackupAlert.Kind.TIME_LIMIT, state, t0)
        assertFalse("an hour later", BackupAlerts.mayPost(BackupAlert.Kind.TIME_LIMIT, state, t0 + hour))
        assertFalse("just under a day", BackupAlerts.mayPost(BackupAlert.Kind.TIME_LIMIT, state, t0 + 24 * hour - 1))
        assertTrue("a day later", BackupAlerts.mayPost(BackupAlert.Kind.TIME_LIMIT, state, t0 + 24 * hour))
        // A clock that was set back does not silence it for good.
        assertTrue(BackupAlerts.mayPost(BackupAlert.Kind.TIME_LIMIT, state, t0 - hour))
    }

    @Test
    fun everyNoticeUsesTheOneIdSoANewOneReplacesTheOld() {
        // One id for all kinds: two notices never stack (NotificationIdsTest holds it apart from every other notice).
        assertEquals(4130, BackupAlerts.NOTIFICATION_ID)
        assertTrue(BackupAlerts.CHANNEL_ID != BackupNotices.CHANNEL_ID)
    }

    private fun result(end: BackupEnd, copied: Int = 0, failed: Int = 0, remaining: Int = 0, lost: Int = 0, duplicates: Int = 0) =
        BackupResult(end, copied, 0, failed, 0, remaining, lost = lost, duplicates = duplicates)

    @Test
    fun aRunThatEndedBadlyIsToldAndOneThatEndedWellOrWasStoppedByTheUserIsNot() {
        assertNull("all copied", BackupAlerts.ending(result(BackupEnd.Complete, copied = 9), cloud = true))
        assertNull("Stopped is the user's own doing", BackupAlerts.ending(result(BackupEnd.Stopped, copied = 2), cloud = true))
        assertNull("skipped duplicates are not a failure", BackupAlerts.ending(result(BackupEnd.Complete, copied = 1, duplicates = 4), cloud = true))
        val failed = BackupAlerts.ending(result(BackupEnd.Complete, copied = 5, failed = 3), cloud = true)!!
        assertEquals(BackupAlert.Kind.FAILED, failed.kind)
        assertEquals("3 files could not be copied", failed.title)
        assertEquals("Open Backup to see what to do.", failed.text)
        assertEquals("Your cloud refused the key", BackupAlerts.ending(result(BackupEnd.Cloud(CloudWhy.WRONG_KEY)), cloud = true)!!.title)
        assertEquals("Could not reach the cloud", BackupAlerts.ending(result(BackupEnd.Cloud(CloudWhy.NO_CONNECTION)), cloud = true)!!.title)
        assertEquals("Not enough room on this phone", BackupAlerts.ending(result(BackupEnd.PhoneFull), cloud = true)!!.title)
        assertEquals("2 files in the cloud are missing or unreadable", BackupAlerts.ending(result(BackupEnd.Complete, lost = 2), cloud = true)!!.title)
        // A drive's name is the user's own text: the notice says "the drive".
        assertEquals("The drive is full", BackupAlerts.ending(result(BackupEnd.DriveFull), cloud = false)!!.title)
    }

    @Test
    fun aPauseIsToldForBatterySaverALowBatteryNoNetworkAndMemoryAndForNothingElse() {
        assertEquals(BackupAlert.Kind.PAUSED_BATTERY_SAVER, BackupAlerts.pausedKind(Reason.BATTERY_SAVER, null))
        assertEquals(BackupAlert.Kind.PAUSED_LOW_BATTERY, BackupAlerts.pausedKind(Reason.LOW_BATTERY, null))
        assertEquals(BackupAlert.Kind.PAUSED_MEMORY, BackupAlerts.pausedKind(Reason.LOW_MEMORY, null))
        assertEquals("the network went and WorkManager stopped the run", BackupAlert.Kind.PAUSED_NO_NETWORK, BackupAlerts.pausedKind(null, WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY))
        assertEquals(BackupAlert.Kind.PAUSED_LOW_BATTERY, BackupAlerts.pausedKind(null, WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW))
        // The pacer's reason comes first: it is why the run ended.
        assertEquals(BackupAlert.Kind.PAUSED_BATTERY_SAVER, BackupAlerts.pausedKind(Reason.BATTERY_SAVER, WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY))
        // Heat passes in minutes, unplugging is the user's own act, a Stop is a Stop, and the time limit has its own notice.
        for (r in listOf(Reason.THERMAL, Reason.NOT_CHARGING, Reason.USING_APP)) assertNull(r.name, BackupAlerts.pausedKind(r, null))
        for (c in listOf(null, WorkInfo.STOP_REASON_CONSTRAINT_CHARGING, WorkInfo.STOP_REASON_CANCELLED_BY_APP, WorkInfo.STOP_REASON_TIMEOUT, WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT)) assertNull("$c", BackupAlerts.pausedKind(null, c))
    }

    @Test
    fun eachPauseSaysWhyAndWhatEndsIt() {
        fun words(k: BackupAlert.Kind) = BackupAlerts.paused(k).let { it.title to it.text }
        assertEquals("Backup paused: battery saver is on" to "It continues when battery saver is off.", words(BackupAlert.Kind.PAUSED_BATTERY_SAVER))
        assertEquals("Backup paused: the battery is low" to "It continues when the phone is charging.", words(BackupAlert.Kind.PAUSED_LOW_BATTERY))
        assertEquals("Backup paused: no Wi-Fi" to "It continues when the phone is on Wi-Fi or another unmetered network.", words(BackupAlert.Kind.PAUSED_NO_NETWORK))
        assertEquals("Backup paused: the phone is short of memory" to "It continues on its own.", words(BackupAlert.Kind.PAUSED_MEMORY))
    }

    @Test
    fun filesThatWaitedMoreThanADayAreToldWithTheirCountAndNoGuessedReason() {
        val one = BackupAlerts.stale(1, Locale.UK)
        assertEquals(BackupAlert.Kind.STALE, one.kind)
        assertEquals("1 file has waited more than a day for backup", one.title)
        assertEquals("Open Backup to see why.", one.text)
        val many = BackupAlerts.stale(1234, Locale.UK)
        assertEquals("1,234 files have waited more than a day for backup", many.title)
        assertEquals("Open Backup to see why.", many.text)
    }

    @Test
    fun aPhoneSetUpBeforeTheAutomaticBackupIsToldOnceThatItIsOn() {
        val a = BackupAlerts.autoOn()
        assertEquals(BackupAlert.Kind.AUTO_ON, a.kind)
        assertEquals("Automatic backup is on", a.title)
        assertTrue(a.text, a.text.contains("by itself while the phone charges on Wi-Fi") && a.text.contains("turn this off in Backup"))
        assertTrue(BackupAlerts.tellsAutoOn(BackupWatchState(), appVisible = false))
        assertFalse("with the page up, its switch says it", BackupAlerts.tellsAutoOn(BackupWatchState(), appVisible = true))
        assertFalse("once", BackupAlerts.tellsAutoOn(BackupWatchState(autoToldAtMs = 5), appVisible = false))
        // A setup made with this version says it on its last step, and marks it as told; the first automatic start tells the others.
        val stores = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/CloudStores.kt" }.second)
        assertTrue(stores.substringAfter("fun keepNewDestination(").contains("if (s.autoToldAtMs == 0L && auto) s.copy(autoToldAtMs = System.currentTimeMillis()) else s"))
        val auto = SourceScan.code(SourceScan.files().first { it.first == "backup/CloudAuto.kt" }.second)
        val start = auto.substringAfter("override fun start(forTarget: String, nowMs: Long) {").substringBefore("override fun sawPending")
        assertTrue(start.contains("if (tells) BackupAlertPoster.post(app, BackupAlerts.autoOn(), nowMs)"))
    }

    @Test
    fun largeFilesThatWaitedADayHaveANoticeOfTheirOwnAndTheOneTimeNoticeAnIdOfItsOwn() {
        val one = BackupAlerts.largeWaiting(1, Locale.UK)
        assertEquals(BackupAlert.Kind.LARGE_WAITING, one.kind)
        assertEquals("1 large file is waiting for Back up now", one.title)
        assertEquals("They are too big for a backup in the background. Open Backup and tap Back up now.", one.text)
        assertEquals("1,234 large files are waiting for Back up now", BackupAlerts.largeWaiting(1234, Locale.UK).title)
        // Every status notice shares one id; "Automatic backup is on" must not take the place of a failure nobody has seen.
        for (kind in BackupAlert.Kind.entries) {
            val own = when (kind) {
                BackupAlert.Kind.AUTO_ON -> BackupAlerts.AUTO_NOTIFICATION_ID
                // Neither may replace a failure nobody has seen.
                BackupAlert.Kind.LARGE_WAITING -> BackupAlerts.LARGE_NOTIFICATION_ID
                BackupAlert.Kind.SELECTED_WAITING -> BackupAlerts.SELECTED_NOTIFICATION_ID
                BackupAlert.Kind.MOBILE_LIMIT -> BackupAlerts.MOBILE_NOTIFICATION_ID
                else -> BackupAlerts.NOTIFICATION_ID
            }
            assertEquals("$kind", own, BackupAlerts.idOf(kind))
        }
        assertEquals(4, setOf(BackupAlerts.NOTIFICATION_ID, BackupAlerts.AUTO_NOTIFICATION_ID, BackupAlerts.LARGE_NOTIFICATION_ID, BackupAlerts.SELECTED_NOTIFICATION_ID).size)
        val poster = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupAlertPoster.kt" }.second)
        assertTrue(poster.contains("manager.notify(BackupAlerts.idOf(alert.kind), notification)"))
        assertFalse("the channel may be made louder by the user: its description promises no silence", "Silent" in BackupAlerts.CHANNEL_DESCRIPTION)
        // Told only when a notice can be shown: with notifications off the page's banner says it.
        val auto = SourceScan.code(SourceScan.files().first { it.first == "backup/CloudAuto.kt" }.second)
        assertTrue(auto.contains("val tells = BackupAlerts.tellsAutoOn(store.flow.value, Perf.appVisible) && BackupAlertPoster.canShow(app)"))
        val canShow = poster.substringAfter("fun canShow(context: Context): Boolean {").substringBefore("fun clear(")
        assertTrue(canShow.contains("return allowed && manager.areNotificationsEnabled() && channelOn"))
        // The "Backup status" channel alone can be turned off: a notice posted to it is shown to nobody.
        assertTrue(canShow.contains("val channelOn = manager.getNotificationChannel(BackupAlerts.CHANNEL_ID)?.importance != NotificationManagerCompat.IMPORTANCE_NONE"))
        // A good run of the whole library takes the large-files notice down with the others.
        assertTrue(poster.substringAfter("fun clear(context: Context) {").substringBefore("fun clearSelected").contains("manager.cancel(BackupAlerts.LARGE_NOTIFICATION_ID)"))
    }

    @Test
    fun aRunThatCopiesTakesDownANoticeThatSaysTheBackupIsPausedAndNoOther() {
        fun said(vararg kinds: Pair<BackupAlert.Kind, Long>) = BackupWatchState(said = kinds.associate { it.first.name to it.second })
        val pauses = listOf(BackupAlert.Kind.PAUSED_NO_NETWORK, BackupAlert.Kind.PAUSED_BATTERY_SAVER, BackupAlert.Kind.PAUSED_LOW_BATTERY, BackupAlert.Kind.PAUSED_MEMORY)
        for (k in pauses) {
            assertEquals(k, BackupAlerts.pauseEndedBy(1, wholePlan = true, said(k to 100)))
            assertNull("$k: nothing sent yet (the run may pause again before it copies)", BackupAlerts.pauseEndedBy(0, wholePlan = true, said(k to 100)))
            assertNull("$k: a few chosen files or a mobile run say nothing of the library", BackupAlerts.pauseEndedBy(1, wholePlan = false, said(k to 100)))
        }
        assertNull("nothing was said", BackupAlerts.pauseEndedBy(1, wholePlan = true, BackupWatchState()))
        // One id: the last one said is the one on screen. An error, files that failed or waited a day, Android's limit: each stays.
        for (k in listOf(BackupAlert.Kind.ERROR, BackupAlert.Kind.FAILED, BackupAlert.Kind.STALE, BackupAlert.Kind.TIME_LIMIT)) {
            assertNull(k.name, BackupAlerts.pauseEndedBy(1, wholePlan = true, said(k to 100)))
            assertNull("$k replaced the pause", BackupAlerts.pauseEndedBy(1, wholePlan = true, said(BackupAlert.Kind.PAUSED_NO_NETWORK to 100, k to 200)))
            assertEquals("the pause replaced $k", BackupAlert.Kind.PAUSED_NO_NETWORK, BackupAlerts.pauseEndedBy(1, wholePlan = true, said(k to 100, BackupAlert.Kind.PAUSED_NO_NETWORK to 200)))
        }
        // Notices with an id of their own are not in its place, whenever they were said.
        for (k in listOf(BackupAlert.Kind.LARGE_WAITING, BackupAlert.Kind.SELECTED_WAITING, BackupAlert.Kind.MOBILE_LIMIT, BackupAlert.Kind.AUTO_ON)) {
            assertEquals(k.name, BackupAlert.Kind.PAUSED_MEMORY, BackupAlerts.pauseEndedBy(1, wholePlan = true, said(BackupAlert.Kind.PAUSED_MEMORY to 100, k to 200)))
            assertNull(k.name, BackupAlerts.pauseEndedBy(1, wholePlan = true, said(k to 200)))
        }
        // The worker asks once a run, at the first bytes it sends (a file the bucket already held sends none), and only the one id goes.
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val progress = worker.substringAfter("progress = { p ->").substringBefore("hold = vaultOpen")
        assertTrue(progress.contains("val sent = p.bytesDone - p.bytesSkipped"))
        assertTrue(progress.indexOf("if (sent > 0 && saidCopying.compareAndSet(false, true)) BackupTell.copying(app, sent, wholePlan)") in 0 until progress.indexOf("if (updates.due()) {"))
        val poster = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupAlertPoster.kt" }.second)
        // Decided and forgotten in one step of the store, then the notice goes.
        assertTrue(poster.contains("BackupAlerts.pauseEndedBy(sentBytes, wholePlan, s)?.let { kind -> BackupAlerts.forgotten(kind, s).also { cleared = true } } ?: s"))
        assertTrue(poster.contains("if (cleared) BackupAlertPoster.clearStatus(context)"))
        assertEquals(
            "the large files', a selection's and mobile data's notices stay",
            "= NotificationManagerCompat.from(context.applicationContext).cancel(BackupAlerts.NOTIFICATION_ID)",
            poster.substringAfter("fun clearStatus(context: Context) ").substringBefore("\n"),
        )
    }

    @Test
    fun aPauseThatComesBackTheSameDayAfterARunCopiedIsSaidAgain() {
        // 20:00 Wi-Fi drops and "Backup paused" is said; 20:10 a run copies and takes it down; 20:20 Wi-Fi drops again.
        val min = 60_000L
        val k = BackupAlert.Kind.PAUSED_NO_NETWORK
        var s = BackupAlerts.posted(k, BackupWatchState(), 0)
        assertFalse("the same pause is held back for a day while its notice is up", BackupAlerts.mayPost(k, s, 20 * min))
        s = BackupAlerts.forgotten(BackupAlerts.pauseEndedBy(1, wholePlan = true, s)!!, s)
        assertTrue("its notice went, so the pause that comes back is said", BackupAlerts.mayPost(k, s, 20 * min))
        s = BackupAlerts.posted(k, s, 20 * min)
        assertFalse("and held back again while that one is up", BackupAlerts.mayPost(k, s, 30 * min))
        // Only that kind is forgotten.
        val both = BackupAlerts.posted(BackupAlert.Kind.FAILED, BackupAlerts.posted(k, BackupWatchState(), 5), 1)
        assertEquals(mapOf(BackupAlert.Kind.FAILED.name to 1L), BackupAlerts.forgotten(k, both).said)
    }

    @Test
    fun anErrorsNoticeStaysWhileTheRetryCopiesSoARunThatGivesUpIsNeverSilent() {
        // Run 1 crashes: "stopped by an error" is said. The retry copies a little: the notice stays, and stays said.
        val s = BackupAlerts.posted(BackupAlert.Kind.ERROR, BackupWatchState(), 0)
        assertNull(BackupAlerts.pauseEndedBy(1_000_000, wholePlan = true, s))
        // It crashes again and then gives up: both are held back by the day's rule, and the first notice is still there to say it.
        assertFalse(BackupAlerts.mayPost(BackupAlert.Kind.ERROR, s, 10 * 60_000L))
        // A pause said before the error is not what is on screen: nothing is taken down and nothing forgotten.
        val after = BackupAlerts.posted(BackupAlert.Kind.ERROR, BackupAlerts.posted(BackupAlert.Kind.PAUSED_MEMORY, BackupWatchState(), 0), 50)
        assertNull(BackupAlerts.pauseEndedBy(1, wholePlan = true, after))
    }

    @Test
    fun onlyARunOfTheWholeLibraryThatEndedWithNothingLeftTakesANoticeDown() {
        assertTrue(BackupAlerts.clearsNotice(result(BackupEnd.Complete), wholePlan = true))
        assertFalse("a few chosen files say nothing of the library", BackupAlerts.clearsNotice(result(BackupEnd.Complete), wholePlan = false))
        assertFalse(BackupAlerts.clearsNotice(result(BackupEnd.Stopped), wholePlan = true))
        // A run that left large files out ended "complete" with nothing remaining of what it took: the notice about them stays.
        assertFalse(BackupAlerts.clearsNotice(result(BackupEnd.Complete), wholePlan = true, leftOut = 2))
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        assertTrue(worker.contains("BackupTell.ended(app, result, cloud != null, wholePlan, leftOut)") && worker.contains("leftOut = sources.size - taken.size"))
        assertEquals("quiet: a notice at night must not sound", true, SourceScan.code(SourceScan.files().first { it.first == "backup/BackupAlertPoster.kt" }.second).contains("NotificationChannelCompat.Builder(BackupAlerts.CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)"))
    }

    @Test
    fun anUnexpectedErrorIsToldToo() {
        val e = BackupAlerts.error()
        assertEquals(BackupAlert.Kind.ERROR, e.kind)
        assertEquals("Backup stopped by an error", e.title)
        assertEquals("It tries again on its own.", e.text)
        val gaveUp = BackupAlerts.error(gaveUp = true)
        assertEquals(BackupAlert.Kind.ERROR, gaveUp.kind)
        assertEquals("Backup stopped by an error", gaveUp.title)
        assertEquals("three in a row: it does not say it tries again", "Open Backup to see what to do.", gaveUp.text)
    }

    @Test
    fun aNoticeIsPostedOnlyWhenNoScreenOfTheAppShows() {
        assertTrue(BackupAlerts.tells(appVisible = false))
        assertFalse("the page says it already", BackupAlerts.tells(appVisible = true))
    }

    @Test
    fun theWordsHaveNoDashAndNameNoFile() {
        val pauses = listOf(BackupAlert.Kind.PAUSED_BATTERY_SAVER, BackupAlert.Kind.PAUSED_LOW_BATTERY, BackupAlert.Kind.PAUSED_NO_NETWORK, BackupAlert.Kind.PAUSED_MEMORY).map(BackupAlerts::paused)
        val all = pauses + BackupAlerts.timeLimit() + BackupAlerts.error() + BackupAlerts.autoOn() + BackupAlerts.largeWaiting(3, Locale.UK) + BackupAlerts.selectedWaiting(3, Locale.UK) + BackupAlerts.mobileLimit(3, Locale.UK) + BackupAlerts.stale(3, Locale.UK) +
            listOfNotNull(BackupAlerts.ending(result(BackupEnd.Complete, failed = 2), cloud = true), BackupAlerts.ending(result(BackupEnd.Cloud(CloudWhy.FULL)), cloud = true))
        assertEquals("every kind has words", BackupAlert.Kind.entries.toSet(), all.map { it.kind }.toSet())
        val words = all.flatMap { listOf(it.title, it.text) } + BackupAlerts.CHANNEL_NAME + BackupAlerts.CHANNEL_DESCRIPTION
        for (w in words) {
            assertFalse(w, '\u2014' in w || '\u2013' in w)
            assertFalse(w, Regex("""\.(jpg|jpeg|heic|mp4|png)\b""", RegexOption.IGNORE_CASE).containsMatchIn(w))
        }
    }
}
