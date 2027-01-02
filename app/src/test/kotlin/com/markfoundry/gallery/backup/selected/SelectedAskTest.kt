package com.markfoundry.gallery.backup.selected

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.testItem
import com.markfoundry.sealedbucket.backup.withoutTheEngine
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupRemoved
import com.markfoundry.sealedbucket.domain.BackupSkip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a "Back up" of a selection does before anything is queued ([SelectedAsk]): what is taken, what is left out and why, and what is asked. */
class SelectedAskTest {
    private val library = (1L..12L).map { testItem(it, isVideo = it == 12L) }
    private val drive = BackupConfig(treeUri = "content://drive/tree/1", destName = "Card")
    private val bucket = BackupConfig(cloudTarget = "cloud:host/bucket/", destName = "bucket")

    private fun rowOf(item: MediaItem) = BackupSelection.explicit(library, setOf(item.id)).single().let { BackupRecord(it.key, it.sizeBytes, it.modifiedMs, "o/x", 1) }

    private fun facts(
        config: BackupConfig = drive,
        backedUp: List<Long> = emptyList(),
        tooBig: List<Long> = emptyList(),
        covered: Set<Long> = emptySet(),
        link: Link = Link.UNMETERED,
        restoring: Boolean = false,
        vaultImport: Boolean = false,
        runGoing: Boolean = false,
        library: List<MediaItem> = this.library,
        isThere: (BackupRecord) -> Boolean = { true },
    ) = AskFacts(
        config = config,
        library = library,
        covered = { it.id in covered },
        records = backedUp.map { id -> rowOf(library.first { it.id == id }) }.associateBy { it.key },
        skipped = tooBig.map { id -> rowOf(library.first { it.id == id }).let { BackupSkip(it.key, it.sizeBytes, it.modifiedMs, BackupSkip.TOO_BIG, 1) } }.associateBy { it.key },
        isThere = isThere,
        link = link,
        restoring = restoring,
        vaultImport = vaultImport,
        runGoing = runGoing,
    )

    private fun chosen(vararg ids: Long) = ids.map { id -> library.first { it.id == id } }

    private fun go(plan: AskPlan) = plan as AskPlan.Go

    @Test
    fun exactlyTheChosenItemsAreTakenAndCounted() {
        val plan = go(SelectedAsk.plan(chosen(1, 2, 12), facts(), mobileData = null))
        assertEquals(listOf(1L, 2L, 12L), plan.sorted.items.map { it.mediaId })
        assertEquals(2, plan.sorted.photos)
        assertEquals(1, plan.sorted.videos)
        assertEquals(1_000L + 2_000 + 12_000, plan.sorted.bytes)
        assertFalse(plan.queued)
        assertFalse(plan.mobileData)
    }

    @Test
    fun itemsTheLedgerHasAreNotTakenAgainAndAreCounted() {
        val plan = go(SelectedAsk.plan(chosen(1, 2, 3, 4), facts(backedUp = listOf(2, 4)), mobileData = null))
        assertEquals(listOf(1L, 3L), plan.sorted.items.map { it.mediaId })
        assertEquals(listOf(2L, 4L), plan.sorted.already)
    }

    @Test
    fun whenEveryChosenItemIsBackedUpNothingIsQueued() {
        val plan = SelectedAsk.plan(chosen(2, 4), facts(backedUp = listOf(2, 4)), mobileData = null)
        assertEquals(listOf(2L, 4L), (plan as AskPlan.NothingToDo).sorted.already)
    }

    @Test
    fun aCopyTheBucketLostIsTakenAgain() {
        val plan = go(SelectedAsk.plan(chosen(2, 4), facts(config = bucket, backedUp = listOf(2, 4), isThere = { false }), mobileData = null))
        assertEquals(listOf(2L, 4L), plan.sorted.items.map { it.mediaId })
    }

    @Test
    fun anEditedPhotoIsNotCalledBackedUp() {
        val edited = library.map { if (it.id == 2L) it.copy(sizeBytes = 2_222) else it }
        val f = facts(backedUp = listOf(2)).let { AskFacts(it.config, edited, it.covered, it.records, it.skipped, it.isThere, it.link, it.restoring, it.vaultImport, it.runGoing) }
        val plan = go(SelectedAsk.plan(listOf(edited[1]), f, mobileData = null))
        assertEquals(listOf(2L), plan.sorted.items.map { it.mediaId })
    }

    @Test
    fun coveredItemsAreRefusedAndTheRestGoes() {
        val plan = go(SelectedAsk.plan(chosen(1, 2, 3), facts(covered = setOf(2L)), mobileData = null))
        assertEquals(listOf(1L, 3L), plan.sorted.items.map { it.mediaId })
        assertEquals(mapOf(2L to SelectedRefusal.COVERED), plan.sorted.refused)
    }

    @Test
    fun anItemDeletedFromTheCloudIsLeftOutAndSaidUnlessItChangedOrIsToBeBackedUpAgain() {
        fun gone(id: Long, again: Boolean = false, size: Long? = null) = rowOf(library.first { it.id == id }).let { BackupRemoved(it.key, size ?: it.sizeBytes, it.modifiedMs, "o/x", 1, again) }
        val f = facts().let { AskFacts(it.config, it.library, it.covered, it.records, it.skipped, it.isThere, it.link, it.restoring, it.vaultImport, it.runGoing, listOf(gone(1), gone(2, again = true), gone(3, size = 1)).associateBy { r -> r.key }) }
        val plan = go(SelectedAsk.plan(chosen(1, 2, 3), f, mobileData = null))
        assertEquals("2 is to be backed up again, 3 was edited since", listOf(2L, 3L), plan.sorted.items.map { it.mediaId }.sorted())
        assertEquals(mapOf(1L to SelectedRefusal.DELETED_FROM_CLOUD), plan.sorted.refused)
        assertTrue("not called too big", plan.sorted.tooBig.isEmpty() && plan.sorted.already.isEmpty())
    }

    @Test
    fun aSelectionOfOnlyCoveredItemsQueuesNothing() {
        val plan = SelectedAsk.plan(chosen(1, 2), facts(covered = setOf(1L, 2L)), mobileData = null)
        assertEquals(setOf(1L, 2L), (plan as AskPlan.NothingToDo).sorted.refused.keys)
    }

    @Test
    fun everyChosenItemThatWasLeftOutIsNotInTheRequestAndNeverDone() {
        val trashed = testItem(20).copy(expiresSec = 1_900_000_000)
        val handed = testItem(21).copy(id = -21)
        val copy = testItem(22).copy(relativePath = "Download/Photos backup/2026/")
        val onPhone = BackupConfig(treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload", destName = "Download")
        val all = library + listOf(trashed, handed, copy)
        // Chosen: 1 and 6 go; 2 is blurred, 3 backed up already, 4 too big for the drive, and three that are refused outright.
        val picked = listOf(library[0], library[1], library[2], library[3], library[5], trashed, handed, copy)
        val plan = go(SelectedAsk.plan(picked, facts(config = onPhone, library = all, covered = setOf(2), backedUp = listOf(3), tooBig = listOf(4)), mobileData = null))
        assertEquals(listOf(1L, 6L), plan.sorted.items.map { it.mediaId })
        val leftOut = mapOf(2L to "blurred", 3L to "already backed up", 4L to "too big", 20L to "in the Trash", -21L to "not in the library", 22L to "in the backup's folder", 999L to "never chosen")
        assertEquals("every chosen item is either taken or left out", picked.map { it.id }.toSet(), plan.sorted.items.map { it.mediaId }.toSet() + (leftOut.keys - 999L))

        val store = MemorySelectedStore()
        assertTrue(store.add(SelectedRequest("r1", "saf:drive", plan.sorted.items.size, plan.sorted.already.size, plan.mobileData, 1), plan.sorted.items))
        fun check(state: String) {
            val p = store.set.value.progress("r1")!!
            for ((id, why) in leftOut) assertEquals("$state: $why", SelectedOutcome.NotInRequest, p.outcomeOf(id))
        }
        check("while the two wait")
        assertEquals(SelectedOutcome.Pending, store.set.value.progress("r1")!!.outcomeOf(1))
        store.done("saf:drive", listOf(1L, 6L))
        val p = store.set.value.progress("r1")!!
        assertTrue(p.finished)
        assertEquals(2, p.done)
        check("when the request has finished")
        assertEquals(SelectedOutcome.Done(null), p.outcomeOf(1))
    }

    @Test
    fun theTrashAFileOfAnotherAppAndTheBackupsOwnFolderAreRefusedWithTheirReason() {
        val trashed = testItem(20).copy(expiresSec = 1_900_000_000)
        val handed = testItem(21).copy(id = -21)
        val copy = testItem(22).copy(relativePath = "Download/Photos backup/2026/")
        val onPhone = BackupConfig(treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload", destName = "Download")
        assertEquals("Download/Photos backup", onPhone.folderOnThisPhone)
        val all = library + listOf(trashed, handed, copy)
        val plan = go(SelectedAsk.plan(listOf(library[0], trashed, handed, copy), facts(config = onPhone, library = all), mobileData = null))
        assertEquals(listOf(1L), plan.sorted.items.map { it.mediaId })
        assertEquals(mapOf(20L to SelectedRefusal.IN_TRASH, -21L to SelectedRefusal.NOT_IN_LIBRARY, 22L to SelectedRefusal.BACKUP_FOLDER), plan.sorted.refused)
    }

    @Test
    fun aFileTheDriveRefusedForItsSizeIsNotQueuedAgain() {
        val plan = go(SelectedAsk.plan(chosen(1, 2), facts(tooBig = listOf(2)), mobileData = null))
        assertEquals(listOf(1L), plan.sorted.items.map { it.mediaId })
        assertEquals(listOf(2L), plan.sorted.tooBig)
    }

    @Test
    fun aSelectionMadeWhileARunGoesIsQueuedBehindIt() {
        assertTrue(go(SelectedAsk.plan(chosen(1), facts(runGoing = true), mobileData = null)).queued)
    }

    @Test
    fun aBucketOnMobileDataAsksOnceAndGoesWithTheAnswer() {
        val f = facts(config = bucket, link = Link.METERED)
        val asked = SelectedAsk.plan(chosen(1, 2), f, mobileData = null)
        assertEquals(3_000L, (asked as AskPlan.MobileData).sorted.bytes)
        val yes = go(SelectedAsk.plan(chosen(1, 2), f, mobileData = true))
        assertTrue(yes.mobileData)
        assertFalse(yes.waitsForWifi)
        val no = go(SelectedAsk.plan(chosen(1, 2), f, mobileData = false))
        assertFalse(no.mobileData)
        assertTrue(no.waitsForWifi)
    }

    @Test
    fun onWifiABucketIsNotAskedAndMobileDataIsNotAllowed() {
        val plan = go(SelectedAsk.plan(chosen(1), facts(config = bucket), mobileData = null))
        assertFalse(plan.mobileData)
        assertFalse(plan.waitsForWifi)
    }

    @Test
    fun withNoNetworkABucketWaitsForWifiWithoutAsking() {
        val plan = go(SelectedAsk.plan(chosen(1), facts(config = bucket, link = Link.NONE), mobileData = null))
        assertFalse(plan.mobileData)
        assertTrue(plan.waitsForWifi)
    }

    @Test
    fun aDriveNeverAsksAboutMobileData() {
        val plan = go(SelectedAsk.plan(chosen(1), facts(link = Link.METERED), mobileData = null))
        assertFalse(plan.mobileData)
        assertFalse(plan.waitsForWifi)
    }

    @Test
    fun nothingIsAskedAboutMobileDataWhenNothingWouldBeSent() {
        val plan = SelectedAsk.plan(chosen(2), facts(config = bucket, link = Link.METERED, backedUp = listOf(2)), mobileData = null)
        assertTrue(plan is AskPlan.NothingToDo)
    }

    @Test
    fun withoutADestinationDuringARestoreOrAVaultImportNothingIsQueued() {
        assertEquals(AskPlan.NoDestination, SelectedAsk.plan(chosen(1), facts(config = BackupConfig()), mobileData = null))
        assertEquals(AskPlan.Restoring, SelectedAsk.plan(chosen(1), facts(restoring = true), mobileData = null))
        assertEquals(AskPlan.VaultFirst, SelectedAsk.plan(chosen(1), facts(vaultImport = true), mobileData = null))
    }

    @Test
    fun withAnEngineThatCannotBeUsedTheSelectionIsNotCalledBackedUpNorQueued() {
        assertEquals(AskPlan.CannotRun, withoutTheEngine { SelectedAsk.plan(chosen(1, 2), facts(backedUp = listOf(2)), mobileData = null) })
    }
}
