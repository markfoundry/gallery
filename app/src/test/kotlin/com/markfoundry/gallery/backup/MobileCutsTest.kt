package com.markfoundry.gallery.backup

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.sealedbucket.domain.BackupSource
import java.util.concurrent.Executor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.markfoundry.sealedbucket.backup.LedgerFacts

/** What a mobile run remembers of a slice Android cut: the file is left to Wi-Fi, and a slice that copied nothing holds the next mobile run. */
class MobileCutsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val today = 20_000L
    private fun source(id: Long, size: Long) = BackupSource("DCIM/Camera/IMG_$id.mp4", "IMG_$id.mp4", "DCIM/Camera/", size, 0, 0, id, "video/mp4")
    private fun cut(id: Long, seconds: Long) = BigFiles.Cut(id, 80_000_000, seconds)

    @Test
    fun aFileATimeLimitCutInTheBackgroundIsLeftToWifiForAWeek() {
        val after = MobileCuts.afterSlice(BackupWatchState(), listOf(cut(7, 500)), emptySet(), background = true, timeLimit = true, today)
        assertTrue("the next slice is not this one again", after.counted)
        assertEquals(mapOf(7L to today), after.state.mobileCutDay)
        assertTrue(MobileCuts.waits(7, after.state, today))
        assertTrue(MobileCuts.waits(7, after.state, today + MobileCuts.HOLD_DAYS - 1))
        assertFalse("tried again after the hold", MobileCuts.waits(7, after.state, today + MobileCuts.HOLD_DAYS))
        assertFalse("a day far in the past holds nothing either", MobileCuts.waits(7, after.state, today - MobileCuts.HOLD_DAYS))
        assertFalse(MobileCuts.waits(8, after.state, today))
        assertEquals(listOf(8L), MobileCuts.left(listOf(source(7, 80_000_000), source(8, 10)), after.state, today).map { it.mediaId })
        // The Wi-Fi backup's own memory is not touched: a cut on mobile data says nothing of its line.
        assertTrue(after.state.cuts.isEmpty() && after.state.cutAtMs.isEmpty() && after.state.bigFromBytes == 0L)
        assertEquals(2, BigFiles.forRun(listOf(source(7, 80_000_000), source(8, 10)), after.state, background = true, nowMs = 1).size)
    }

    @Test
    fun onlyATimeLimitInTheBackgroundAfterMinutesInFlightCounts() {
        val none = BackupWatchState()
        assertFalse("a Stop or a lost network", MobileCuts.afterSlice(none, listOf(cut(7, 500)), emptySet(), background = true, timeLimit = false, today).counted)
        assertFalse("with the foreground nothing is cut for time", MobileCuts.afterSlice(none, listOf(cut(7, 500)), emptySet(), background = false, timeLimit = true, today).counted)
        val short = MobileCuts.afterSlice(none, listOf(cut(7, MobileCuts.CUT_SECONDS - 1)), emptySet(), background = true, timeLimit = true, today)
        assertFalse("it began in the slice's last minutes", short.counted)
        assertTrue("nothing to remember, nothing written", short.state === none)
        assertTrue(MobileCuts.afterSlice(none, listOf(cut(7, MobileCuts.CUT_SECONDS)), emptySet(), background = true, timeLimit = true, today).counted)
    }

    @Test
    fun aFileThatGotThroughAndAHoldThatIsOverAreForgotten() {
        val held = BackupWatchState(mobileCutDay = mapOf(7L to today, 8L to today, 9L to today - MobileCuts.HOLD_DAYS))
        val after = MobileCuts.afterSlice(held, emptyList(), copied = setOf(8L), background = true, timeLimit = false, today)
        assertEquals(mapOf(7L to today), after.state.mobileCutDay)
        assertFalse(after.counted)
        val many = (1L..MobileCuts.KEPT + 50).map { cut(it, 500) }
        assertEquals(MobileCuts.KEPT, MobileCuts.afterSlice(BackupWatchState(), many, emptySet(), background = true, timeLimit = true, today).state.mobileCutDay.size)
    }

    @Test
    fun theRunsPlanLeavesACutFileOutSoItIsNotSentAgainFromItsFirstByte() {
        val consent = 1_800_000_000_000L
        val cloud = CloudConfig(mobileData = true, mobileConsentAtMs = consent)
        val items = listOf(7L, 8L).map { com.markfoundry.gallery.testItem(it, takenMs = consent + 1_000, addedSec = consent / 1000 + 1) }
        val sources = listOf(source(7, 80_000_000), source(8, 10))
        assertEquals(listOf(8L, 7L), MobileData.plan(sources, LedgerFacts(emptyMap(), emptyMap(), emptyMap()), items, cloud, BackupWatchState(), today)!!.taken.map { it.mediaId })
        val cutOnce = BackupWatchState(mobileCutDay = mapOf(7L to today))
        val plan = MobileData.plan(sources, LedgerFacts(emptyMap(), emptyMap(), emptyMap()), items, cloud, cutOnce, today)!!
        assertEquals(listOf(8L), plan.taken.map { it.mediaId })
        assertEquals("it waits for Wi-Fi, it is not counted as waiting for the limit", 0, plan.waiting)
    }

    @Test
    fun aSliceThatCopiedNothingHoldsTheMobileBackupOnlyAndIsWrittenThroughTheStore() {
        val s = MobileCuts.held(BackupWatchState(noProgressAtMs = 5), 900)
        assertEquals(900L, s.mobileNoProgressAtMs)
        assertEquals("the Wi-Fi backup's own hold is as it was", 5L, s.noProgressAtMs)
        assertEquals(900L, MobileCuts.holdAt(s))
        assertEquals("the Wi-Fi backup's hold holds the mobile one too, as before", 950L, MobileCuts.holdAt(s.copy(noProgressAtMs = 950)))
        val store = BackupWatch.storeAt(tmp.newFile(), Executor { it.run() })
        assertFalse("nothing to count, nothing written", MobileCuts.remember(store, emptyList(), emptySet(), background = true, timeLimit = true, today))
        assertTrue(MobileCuts.remember(store, listOf(cut(7, 500)), emptySet(), background = true, timeLimit = true, today))
        assertEquals(mapOf(7L to today), store.flow.value.mobileCutDay)
        // A new destination starts with nothing learnt.
        assertEquals(BackupWatchState(), BigFiles.forgotten(BackupWatchState(mobileCutDay = mapOf(7L to today), mobileNoProgressAtMs = 9)))
    }

    @Test
    fun whatIsRememberedComesBackAsWrittenAndAFileFromBeforeHasNone() {
        val s = BackupWatchState(mobileCutDay = mapOf(7L to today, 9L to today - 1), mobileNoProgressAtMs = 1_234)
        assertEquals(s, BackupWatchState.fromJsonObject(JSONObject(s.toJson())))
        assertEquals("an older build reads the same version and skips the keys it does not know", 1, JSONObject(s.toJson()).getInt("version"))
        val old = BackupWatchState.fromJsonObject(JSONObject("""{"version":1,"autoAt":3,"noProgressAt":8}"""))
        assertTrue(old.mobileCutDay.isEmpty())
        assertEquals(0L, old.mobileNoProgressAtMs)
        assertEquals(8L, old.noProgressAtMs)
        // A value nobody wrote is not believed: no day, no id.
        val odd = BackupWatchState.fromJsonObject(JSONObject("""{"version":1,"mobileCutDay":{"x":5,"7":0,"8":-2,"9":20000}}"""))
        assertEquals(mapOf(9L to 20_000L), odd.mobileCutDay)
    }

    @Test
    fun theRunWritesItsOwnMemoryAndTheLookReadsIt() {
        fun src(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)
        val run = src("backup/BackupWorker.kt")
        assertTrue(run.contains("val mobileCut = mobile && MobileCuts.remember(watch, runLog.cut, runLog.copiedIds, background, BackupWhy.isTimeLimit(stoppedBy), MobileData.dayOf(System.currentTimeMillis()))"))
        assertTrue("a counted cut is not the same slice again", run.contains("SliceEnd.afterStop(byUser, stoppedBy, background, result.copied, cutCounted || mobileCut)"))
        assertTrue(run.contains("if (mobile) watch.update { MobileCuts.held(it, System.currentTimeMillis()) } else"))
        val look = src("backup/CloudMobile.kt")
        assertTrue(look.contains("val can = MobileCuts.left(BigFiles.forRun(pending, watch, background = !env.foreground(), nowMs), watch, today)"))
        assertTrue(look.contains("nowMs, watch.userStopAtMs, MobileCuts.holdAt(watch)) ?: return false"))
        assertTrue(src("backup/MobileData.kt").contains("val pending = facts.planOnEngine(covered)?.pending ?: return null\n        return take(MobileCuts.left(pending, watch, today), addedOf(items)"))
    }
}
