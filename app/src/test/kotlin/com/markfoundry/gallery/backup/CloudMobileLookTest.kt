package com.markfoundry.gallery.backup

import com.markfoundry.gallery.backup.BackupAutoRule.CloudPhone
import com.markfoundry.gallery.backup.MobileData.Link
import com.markfoundry.gallery.backup.MobileData.No
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.testItem
import com.markfoundry.gallery.ui.models.Connection
import com.markfoundry.sealedbucket.backup.withoutTheEngine
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupRemoved
import com.markfoundry.sealedbucket.domain.BackupSource
import java.time.ZoneId
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The look of "Back up new items on mobile data", run through its real code with the phone replaced by a fake. */
class CloudMobileLookTest {
    @get:Rule val tmp = TemporaryFolder()

    private val target = "cloud:host/bucket/"
    private val now = 1_800_000_000_000L
    private val consent = now - 60 * 60_000L
    private val utc = ZoneId.of("UTC")

    private fun item(id: Long, size: Long, addedMs: Long) = testItem(id, takenMs = addedMs, sizeBytes = size, addedSec = addedMs / 1000).copy(relativePath = "DCIM/Camera/", bucket = "Camera")

    /** Two photos from before the permission, three added after it. */
    private val old = listOf(item(1, 1_000, consent - 86_400_000L), item(2, 1_000, consent - 1_000))
    private val fresh = listOf(item(11, 40_000_000, consent + 1_000), item(12, 30_000_000, consent + 2_000), item(13, 200_000_000, consent + 3_000))
    private val allowed = CloudConfig(host = "h", region = "r", bucket = "b", consentHost = "h", consentBucket = "b", mobileData = true, mobileConsentAtMs = consent, mobileLimitBytes = 100_000_000)

    private inner class Env(var cloud: CloudConfig = allowed, val ledger: BackupLedger = MemoryLedger()) : MobileEnv {
        var config = BackupConfig(cloudTarget = target, destName = "b on h")
        var canRead = true
        var link = Link(Connection.MOBILE, roaming = false, dataSaver = false)

        /** On battery, on a metered network: the Wi-Fi backup would not start here. */
        var phone = CloudPhone(charging = false, unmetered = false, batterySaver = false, memoryShort = false)
        var items: List<MediaItem>? = old + fresh
        var held = false
        var active = false
        var restoring = false
        var foreground = false
        var libraryReads = 0
        val started = ArrayList<String>()
        val wifiStarts = ArrayList<String>()
        val alerts = ArrayList<BackupAlert>()
        val store = BackupWatch.storeAt(tmp.newFile(), Executor { it.run() })

        override fun config() = config
        override fun cloud() = cloud
        override fun canRead() = canRead
        override fun phone() = phone
        override fun link() = link
        override fun items(): List<MediaItem>? {
            libraryReads++
            return items
        }
        override fun sources(config: BackupConfig, items: List<MediaItem>): List<BackupSource>? = if (held) null else BackupSelection.sources(items, config.albums)
        override fun ledger() = ledger
        override fun active() = active
        override fun restoring() = restoring
        override fun watch() = store.flow.value
        override fun foreground() = foreground
        override fun start(forTarget: String, nowMs: Long) {
            wifiStarts += forTarget
        }
        override fun startMobile(forTarget: String, nowMs: Long) {
            started += forTarget
            store.update { it.copy(lastMobileStartMs = nowMs) }
            active = true
        }
        override fun sawPending(pending: Int, big: Int, nowMs: Long) = store.flow.value
        override fun running() = false
        override fun tell(alert: BackupAlert, nowMs: Long) {
            alerts += alert
        }

        fun look(at: Long = now) = CloudMobileLook(this, utc).look(at)
    }

    @Test
    fun newItemsOnMobileDataOnBatteryStartOneMobileRun() {
        val env = Env()
        assertNull(env.look())
        assertEquals(listOf(target), env.started)
        assertTrue("never the Wi-Fi backup's run", env.wifiStarts.isEmpty())
        assertEquals(now, env.store.flow.value.lastMobileStartMs)
        assertEquals("the Wi-Fi backup's own gap is not touched", 0L, env.store.flow.value.lastAutoStartMs)
    }

    @Test
    fun offByDefaultAndOffWithoutTheAutomaticBackupAndNothingIsRead() {
        for (cloud in listOf(allowed.copy(mobileData = false), allowed.copy(mobileConsentAtMs = 0), allowed.copy(autoBackup = false), CloudConfig())) {
            val env = Env(cloud)
            assertEquals(No.OFF, env.look())
            assertEquals(0, env.libraryReads)
            assertTrue(env.started.isEmpty())
        }
        val drive = Env().apply { config = BackupConfig(treeUri = "content://tree/1") }
        assertEquals(No.OFF, drive.look())
    }

    @Test
    fun onWifiItDoesNothingWhateverTheChargerSays() {
        for (charging in listOf(false, true)) {
            val env = Env().apply { link = link.copy(connection = Connection.WIFI); phone = phone.copy(charging = charging, unmetered = true) }
            assertEquals(No.ON_WIFI, env.look())
            assertEquals("the link is asked before the library", 0, env.libraryReads)
            assertTrue(env.started.isEmpty() && env.wifiStarts.isEmpty())
        }
    }

    @Test
    fun roamingDataSaverAndNoNetworkStartNothingAndReadNothing() {
        val cases = mapOf(
            No.ROAMING to Link(Connection.MOBILE, roaming = true, dataSaver = false),
            No.DATA_SAVER to Link(Connection.MOBILE, roaming = false, dataSaver = true),
            No.NO_NETWORK to Link(Connection.NONE, roaming = false, dataSaver = false),
        )
        for ((no, l) in cases) {
            val env = Env().apply { link = l }
            assertEquals(no, env.look())
            assertEquals(0, env.libraryReads)
            assertTrue(env.started.isEmpty())
        }
    }

    @Test
    fun theOldLibraryAloneStartsNothing() {
        val env = Env().apply { items = old }
        assertEquals(No.NOTHING_NEW, env.look())
        assertTrue(env.started.isEmpty() && env.alerts.isEmpty())
        // The new ones are in the bucket already: the old ones still do not go.
        val done = Env()
        for (s in BackupSelection.sources(fresh, done.config.albums)) done.ledger.record(target, BackupRecord(s.key, s.sizeBytes, s.modifiedMs, "o/x${s.mediaId}", now))
        assertEquals(No.NOTHING_NEW, done.look())
    }

    @Test
    fun newItemsDeletedFromTheCloudStartNoMobileRun() {
        val env = Env()
        for (s in BackupSelection.sources(env.items!!, env.config.albums)) env.ledger.recordRemoved(target, BackupRemoved(s.key, s.sizeBytes, s.modifiedMs, "o/x${s.mediaId}", now))
        assertEquals(No.NOTHING_NEW, env.look())
        assertTrue(env.started.isEmpty() && env.alerts.isEmpty())
    }

    @Test
    fun whenTodaysLimitLeavesNoRoomNothingStartsAndItIsSaidWithTheCount() {
        val env = Env()
        env.store.update { MobileData.add(it, MobileData.dayOf(now, utc), 90_000_000) }
        assertEquals("10 MB left, the smallest new item is 30 MB", No.LIMIT, env.look())
        assertTrue(env.started.isEmpty())
        assertEquals(listOf(BackupAlert.Kind.MOBILE_LIMIT), env.alerts.map { it.kind })
        assertEquals("3 new items wait for Wi-Fi", env.alerts.single().title)
        // The next day the count starts again.
        assertNull(env.look(now + 86_400_000L))
        assertEquals(1, env.started.size)
    }

    @Test
    fun aRunStartsWhenSomeFitEvenIfOthersDoNot() {
        // 100 MB a day: 30 and 40 fit, the 200 MB video waits whole.
        val env = Env()
        assertNull(env.look())
        assertTrue("no notice while something goes", env.alerts.isEmpty())
    }

    @Test
    fun whatHoldsTheWifiBackupHoldsThisOneToo() {
        val active = Env().apply { active = true }
        assertEquals(No.HELD, active.look())
        assertEquals("a run that is going is found before the library is read", 0, active.libraryReads)
        assertEquals(No.HELD, Env().apply { restoring = true }.look())
        assertEquals(No.HELD, Env().apply { phone = phone.copy(batterySaver = true) }.look())
        assertEquals(No.HELD, Env().apply { phone = phone.copy(memoryShort = true) }.look())
        assertEquals(No.HELD, Env().apply { canRead = false }.look())
        assertEquals(No.HELD, Env(allowed.withConsent(false)).look())
        assertEquals("a Vault import is unfinished", No.HELD, Env().apply { held = true }.look())
        assertEquals(No.HELD, Env().apply { items = null }.look())
        val stopped = Env()
        BackupStops.user(stopped.store, now - 60_000)
        assertEquals("the user's Stop holds it for a day", No.HELD, stopped.look())
        assertTrue(stopped.started.isEmpty())
    }

    @Test
    fun manyLooksInARowStartOnceAndTheGapIsItsOwn() {
        val env = Env()
        assertNull(env.look())
        env.active = false
        for (i in 1..20) assertEquals(No.HELD, env.look(now + i * 10_000L))
        assertEquals(1, env.started.size)
        assertNull(env.look(now + BackupAutoRule.MIN_GAP_MS))
        // A start of the Wi-Fi backup a moment ago is not this one's gap.
        val other = Env()
        other.store.update { it.copy(lastAutoStartMs = now - 1_000) }
        assertNull(other.look())
    }

    @Test
    fun filesARunInTheBackgroundLeavesOutAreNotAReasonToStart() {
        val cut = fresh.associate { it.id to BigFiles.MAX_CUTS }
        val env = Env()
        env.store.update { it.copy(cuts = cut, cutAtMs = cut.mapValues { now }) }
        assertEquals(No.NOTHING_NEW, env.look())
        env.foreground = true
        assertNull("with the foreground every file is taken", env.look())
    }

    @Test
    fun filesAMobileSliceWasCutInAreNoReasonToStartUntilTheirHoldIsOver() {
        val env = Env()
        env.store.update { it.copy(mobileCutDay = fresh.associate { f -> f.id to MobileData.dayOf(now, utc) }) }
        assertEquals("sent again they would only use up the day's limit", No.NOTHING_NEW, env.look())
        assertTrue(env.started.isEmpty() && env.alerts.isEmpty())
        // One of them was not cut: it goes, the others stay for Wi-Fi.
        env.store.update { it.copy(mobileCutDay = it.mobileCutDay - 12L) }
        assertNull(env.look())
        assertEquals(1, env.started.size)
        val later = Env()
        later.store.update { it.copy(mobileCutDay = fresh.associate { f -> f.id to MobileData.dayOf(now, utc) }) }
        assertNull("tried again after the hold", later.look(now + MobileCuts.HOLD_DAYS * 86_400_000L))
    }

    @Test
    fun aMobileSliceThatCopiedNothingHoldsTheNextMobileRunForSomeHoursBeforeAnythingIsRead() {
        val env = Env()
        env.store.update { MobileCuts.held(it, now - 60_000) }
        assertEquals(No.HELD, env.look())
        assertEquals(0, env.libraryReads)
        assertTrue(env.started.isEmpty())
        assertNull(env.look(now - 60_000 + BackupAutoRule.NO_PROGRESS_HOLD_MS))
        assertEquals(1, env.started.size)
    }

    @Test
    fun withAnEngineThatCannotBeUsedNothingIsKnownSoNothingStartsAndNothingIsSaid() {
        val env = Env()
        assertEquals(No.HELD, withoutTheEngine { env.look() })
        assertTrue(env.started.isEmpty() && env.alerts.isEmpty())
        assertNull("the same look with it starts a run", env.look())
    }
}
