package com.markfoundry.gallery.backup

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.testItem
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.TargetFull
import com.markfoundry.sealedbucket.backup.TargetUnavailable
import com.markfoundry.sealedbucket.backup.cloud.engine.planOnEngine
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupRemoved
import com.markfoundry.sealedbucket.domain.BackupRun
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupStatusTest {
    private val configured = BackupConfig(treeUri = "content://x/tree/y", destName = "Backup drive")
    private val camera = (1L..5L).map { testItem(it, sizeBytes = 1_000).copy(relativePath = "DCIM/Camera/", bucket = "Camera") }
    private val trips = listOf(testItem(9, sizeBytes = 5_000).copy(relativePath = "Pictures/Trips/", bucket = "Trips"))

    private fun record(i: com.markfoundry.gallery.data.MediaItem) = BackupRecord(i.relativePath + i.name, i.sizeBytes, i.modifiedSec * 1000, "2026/12/${i.name}", 1)

    /** A plan that asks [isThere] of each copy the ledger knows, as a look at the drive does. */
    private fun looking(isThere: (BackupRecord) -> Boolean): BackupPlanOf = { facts, sources ->
        facts.planOnEngine(sources, facts.records.values.filterNot(isThere).mapTo(HashSet()) { it.destPath })
    }

    @Test
    fun aDriveThatCannotAnswerIsCountedByTheLedgerAloneAndAnEngineThatCannotBeUsedCountsNothing() {
        val ledger = MemoryLedger()
        for (i in camera) ledger.record(BackupTargetIds.saf(configured.treeUri!!), record(i))
        assertEquals(0, BackupStatus.readFrom(ledger, configured, camera, held = false, plan = looking { throw java.io.IOException("no answer") })!!.pending)
        val unusable = BackupStatus.overview(configured, camera, emptyMap(), null, plan = { _, _ -> null })
        assertEquals("not known is never up to date", NotKnown.LIBRARY, unusable.notKnown)
        assertEquals("Could not check", BackupStatus.toolLine(unusable, Locale.US))
    }

    @Test
    fun noDestinationIsNotConfigured() {
        val o = BackupStatus.overview(BackupConfig(), camera, emptyMap(), null)
        assertFalse(o.configured)
        assertEquals(0, o.pending)
    }

    @Test
    fun everythingInTheChosenFoldersIsPendingWithAnEmptyLedger() {
        val o = BackupStatus.overview(configured, camera + trips, emptyMap(), null)
        assertTrue(o.configured)
        assertEquals("Backup drive", o.destName)
        assertEquals(5, o.pending)
        assertEquals(5_000L, o.pendingBytes)
    }

    @Test
    fun copiedFilesAreNotPending() {
        val ledger = camera.take(3).associate { it.relativePath + it.name to record(it) }
        val o = BackupStatus.overview(configured, camera, ledger, null)
        assertEquals(2, o.pending)
    }

    @Test
    fun otherFoldersCountWhenChosen() {
        val both = configured.copy(albums = setOf("DCIM/Camera/", "Pictures/Trips/"))
        assertEquals(6, BackupStatus.overview(both, camera + trips, emptyMap(), null).pending)
    }

    @Test
    fun aCopyDeletedOnTheDriveIsNotBackedUpAnyMore() {
        val ledger = camera.associate { it.relativePath + it.name to record(it) }
        val gone = setOf(camera[1].relativePath + camera[1].name)
        val o = BackupStatus.overview(configured, camera, ledger, null, plan = looking { it.key !in gone })
        assertEquals(1, o.pending)
        assertEquals(1_000L, o.pendingBytes)
        assertEquals("1 item to back up", com.markfoundry.gallery.domain.BackupText.notBackedUp(o.pending, Locale.US))
    }

    @Test
    fun filesRecordedAsHeldByOneObjectAreBackedUpWhileItIsAndNotOnceTheCheckFindsItLost() {
        // sealed-bucket/spec/DEDUP.md: two copies of one photo, the second recorded as held by the first's object (no upload of its own).
        val ledger = camera.take(2).associate { it.relativePath + it.name to record(it).copy(destPath = "o/id-shared") }
        assertEquals(3, BackupStatus.overview(configured, camera, ledger, null).pending)
        assertEquals(3, BackupStatus.overview(configured, camera, ledger, null, plan = BackupStatus.withoutLost(setOf("id-other"))).pending)
        assertEquals("both go back in the queue", 5, BackupStatus.overview(configured, camera, ledger, null, plan = BackupStatus.withoutLost(setOf("id-shared"))).pending)
    }

    @Test
    fun aBucketsKnownLossesCountAsNotBackedUpWhileTheFileIsStillOnThePhone() {
        // The ledger believes every copy; the bucket's last check found two objects missing (ids are the object names without "o/").
        val ledger = camera.associate { it.relativePath + it.name to record(it).copy(destPath = "o/id-" + it.id) }
        val lost = setOf("id-" + camera[0].id, "id-" + camera[3].id)
        val o = BackupStatus.overview(configured, camera, ledger, null, plan = BackupStatus.withoutLost(lost))
        assertEquals("the two the bucket lacks are to be copied again", 2, o.pending)
        assertEquals(2_000L, o.pendingBytes)
        assertNull("nothing known missing: the ledger alone", BackupStatus.cloudPresence(emptySet()))
    }

    @Test
    fun aLedgerThatCannotBeReadGivesNoOverviewAndNoCrash() {
        val full = object : BackupLedger by MemoryLedger() {
            override fun records(target: String): Map<String, BackupRecord> = throw LedgerFull()
        }
        assertNull(BackupStatus.readFrom(full, configured, camera, held = false))
        val broken = object : BackupLedger by MemoryLedger() {
            override fun skipped(target: String) = throw android.database.sqlite.SQLiteException("malformed")
        }
        assertNull(BackupStatus.readFrom(broken, configured, camera, held = false))
        assertNull(BackupStatus.lastRunFrom(object : BackupLedger by MemoryLedger() {
            override fun lastRun(target: String) = throw LedgerFull()
        }, configured))
    }

    @Test
    fun aFileDeletedFromTheCloudDoesNotWaitInTheOverviewReadFromTheLedger() {
        val ledger = MemoryLedger()
        val id = BackupTargetIds.saf(configured.treeUri!!)
        for (i in camera.take(2)) record(i).let { ledger.recordRemoved(id, BackupRemoved(it.key, it.sizeBytes, it.modifiedMs, it.destPath, 1)) }
        assertEquals(camera.size - 2, BackupStatus.readFrom(ledger, configured, camera, held = false)!!.pending)
        assertEquals("and with a look at the drive", camera.size - 2, BackupStatus.readFrom(ledger, configured, camera, held = false, plan = looking { true })!!.pending)
    }

    /** One helper reads the ledger's whole word: no plan in the app is made from the copied and refused rows alone. */
    @Test
    fun noPlanInTheAppIsMadeWithoutTheRemovedRows() {
        val root = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.first { java.io.File(it, "app/src/main/kotlin").isDirectory }
        val direct = java.io.File(root, "app/src/main/kotlin").walkTopDown().filter { it.extension == "kt" && "BackupPlanner.plan(" in it.readText() }.map { it.name }.toList()
        assertEquals("these plan past LedgerFacts", emptyList<String>(), direct)
    }

    @Test
    fun theOverviewIsReadFromTheLedgerAndCountsWhatTheDriveStillHolds() {
        val ledger = MemoryLedger()
        val id = BackupTargetIds.saf(configured.treeUri!!)
        for (i in camera) ledger.record(id, record(i))
        assertEquals(0, BackupStatus.readFrom(ledger, configured, camera, held = false)!!.pending)
        assertEquals(5, BackupStatus.readFrom(ledger, configured, camera, held = false, plan = looking { false })!!.pending)
    }

    @Test
    fun aDriveThatCannotBeLookedAtIsCountedByTheLedgerAlone() {
        val ledger = MemoryLedger()
        val id = BackupTargetIds.saf(configured.treeUri!!)
        for (i in camera) ledger.record(id, record(i))
        val gone = BackupStatus.readFrom(ledger, configured, camera, held = false, plan = looking { throw TargetUnavailable("unplugged") })
        assertEquals(0, gone!!.pending)
    }

    @Test
    fun aDriveThatIsFullWhileItIsLookedAtIsCountedByTheLedgerAloneToo() {
        // A look at a drive tells a full one on (a copy is never made on a doubt); the page must not fail on it.
        val ledger = MemoryLedger()
        val id = BackupTargetIds.saf(configured.treeUri!!)
        for (i in camera) ledger.record(id, record(i))
        val full = BackupStatus.readFrom(ledger, configured, camera, held = false, plan = looking { throw TargetFull("the drive is full") })
        assertEquals(0, full!!.pending)
    }

    @Test
    fun theLastRunIsPassedThrough() {
        val run = BackupRun(1, 3, 4, 0, true)
        assertEquals(run, BackupStatus.overview(configured, camera, emptyMap(), run).lastRun)
    }

    @Test
    fun theLibraryToolCardLeadsWithTheCountLeft() {
        val o = BackupStatus.overview(configured, camera, emptyMap(), null)
        assertEquals("5 to back up", BackupStatus.toolLine(o, Locale.US))
        assertEquals("Not set up", BackupStatus.toolLine(BackupOverview(configured = false), Locale.US))
        val unknown = BackupStatus.uncounted(o.copy(mobileNew = 2, mobileWaiting = 1, bigWaiting = 1), NotKnown.LOST_LIST)
        assertEquals(listOf(0, 0, 0, 0), listOf(unknown.pending, unknown.mobileNew, unknown.mobileWaiting, unknown.bigWaiting))
        assertEquals("never up to date", "Could not check", BackupStatus.toolLine(unknown, Locale.US))
    }

    @Test
    fun whenEverythingIsDoneTheToolCardSaysSo() {
        val ledger = camera.associate { it.relativePath + it.name to record(it) }
        assertEquals("Up to date", BackupStatus.toolLine(BackupStatus.overview(configured, camera, ledger, null), Locale.US))
    }

    @Test
    fun withOnlySomePhotosVisibleTheToolCardNeverSaysUpToDate() {
        val ledger = camera.associate { it.relativePath + it.name to record(it) }
        val done = BackupStatus.overview(configured, camera, ledger, null)
        assertEquals("Sees only some photos", BackupStatus.toolLine(done.copy(partial = true), Locale.US))
        // What is left to copy still leads: the count is true of what can be seen.
        val left = BackupStatus.overview(configured, camera, emptyMap(), null)
        assertEquals("5 to back up", BackupStatus.toolLine(left.copy(partial = true), Locale.US))
        assertEquals("Not set up", BackupStatus.toolLine(BackupOverview(configured = false, partial = true), Locale.US))
    }

    @Test
    fun theOverviewCarriesWhetherOnlySomePhotosCanBeSeen() {
        val status = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupStatus.kt" }.second)
        val read = status.substringAfter("fun read(context: Context").substringBefore("fun readFrom(")
        assertTrue(read.contains("?.copy(partial = MediaAccess.current(context) == Access.PARTIAL)"))
    }

    @Test
    fun aHeldBackupSaysItIsWaitingForTheVault() {
        assertEquals("Waiting for the Vault", BackupStatus.toolLine(BackupStatus.overview(configured, camera, emptyMap(), null, held = true), Locale.US))
    }

    @Test
    fun theSettingsRowIsOneShortLine() {
        val run = BackupRun(1_798_106_400_000L, 312, 1_400_000_000, 0, true)
        assertEquals("Last backup: 24 Dec 2026, 312 files, 1.4 GB", BackupStatus.settingsLine(true, run, java.time.ZoneId.of("UTC"), Locale.US))
        assertEquals("No backup yet", BackupStatus.settingsLine(true, null, java.time.ZoneId.of("UTC"), Locale.US))
        assertEquals("Copy new photos to a drive, a folder or the cloud", BackupStatus.settingsLine(false, null, java.time.ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun theArrangementIsNotPartOfTheOverview() {
        // The overview depends on what is chosen and what was copied, not on how copies are arranged.
        val a = BackupStatus.overview(configured.copy(arrangement = BackupArrangement.MIRROR), camera, emptyMap(), null)
        val b = BackupStatus.overview(configured, camera, emptyMap(), null)
        assertEquals(a, b)
    }

    @Test
    fun filesDeletedFromTheCloudAreCountedApartSoThePageCanSayThem() {
        val ledger = camera.take(3).associate { it.relativePath + it.name to record(it) }
        val gone = camera.drop(3).associate { item -> record(item).let { r -> r.key to com.markfoundry.sealedbucket.domain.BackupRemoved(r.key, r.sizeBytes, r.modifiedMs, r.destPath, atMs = 1) } }
        val o = BackupStatus.overview(configured, camera, ledger, null, removed = gone)
        assertEquals("they do not wait", 0, o.pending)
        assertEquals("and they are not backed up: the page says how many", 2, o.removed)
        assertEquals(0, BackupStatus.overview(configured, camera, ledger, null).removed)
    }
}
