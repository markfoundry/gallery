package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.ui.albums.AlbumText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderTransferTest {
    private class FakePort(
        override val canManage: Boolean,
        private val refuse: Set<Long> = emptySet(),
        private val wrongType: Set<Long> = emptySet(),
        private val allow: Boolean = true,
        /** The most items one system request can hold; a bigger one cannot be made (createWriteRequest throws). */
        private val maxAsk: Int = Int.MAX_VALUE,
        /** No request can be shown at all (the screen went). */
        private val cannotAsk: Boolean = false,
        /** Declines the request that holds this item. */
        private val declineWith: Long? = null,
    ) : FolderPort {
        val moved = mutableListOf<Long>()
        val copied = mutableListOf<Long>()
        var dialogs = mutableListOf<List<Long>>()
        private var allowed = emptySet<Long>()

        override fun move(item: MediaItem, folder: String): Boolean {
            if (item.id in refuse && item.id !in allowed) throw SecurityException("not ours")
            if (!canManage && item.id !in allowed) throw SecurityException("no access")
            if (item.id in wrongType) return false
            moved += item.id
            return true
        }

        override fun copy(item: MediaItem, folder: String): Boolean {
            if (item.id in wrongType) return false
            copied += item.id
            return true
        }

        override suspend fun allowWrites(items: List<MediaItem>): Boolean = askWrites(items) == true

        override suspend fun askWrites(items: List<MediaItem>): Boolean? {
            if (cannotAsk || items.size > maxAsk) return null
            dialogs += items.map { it.id }
            val yes = allow && items.none { it.id == declineWith }
            if (yes) allowed = allowed + items.map { it.id }
            return yes
        }
    }

    private val items = (1L..5L).map { item(it) }
    private val trips = "Pictures/Trips/"

    @Test
    fun withMediaManagementEverythingMovesWithoutADialog() = runBlocking {
        val port = FakePort(canManage = true)
        val out = FolderTransfer(port, Dispatchers.Unconfined).move(items, trips)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), port.moved)
        assertTrue(port.dialogs.isEmpty())
        assertEquals(5, out.done.size)
        assertEquals(5, out.total)
    }

    @Test
    fun withoutItThereIsOneDialogForAllNotOnePerItem() = runBlocking {
        val port = FakePort(canManage = false)
        val out = FolderTransfer(port, Dispatchers.Unconfined).move(items, trips)
        assertEquals(listOf(listOf(1L, 2L, 3L, 4L, 5L)), port.dialogs)
        assertEquals(5, out.done.size)
    }

    @Test
    fun onlyTheRefusedItemsGoToTheDialog() = runBlocking {
        val port = FakePort(canManage = true, refuse = setOf(2L, 4L))
        val out = FolderTransfer(port, Dispatchers.Unconfined).move(items, trips)
        assertEquals(listOf(listOf(2L, 4L)), port.dialogs)
        assertEquals(listOf(1L, 3L, 5L, 2L, 4L), port.moved)
        assertEquals(5, out.done.size)
    }

    @Test
    fun aDeclinedDialogMovesNothingMoreAndSaysHowMany() = runBlocking {
        val port = FakePort(canManage = false, allow = false)
        val out = FolderTransfer(port, Dispatchers.Unconfined).move(items, trips)
        assertTrue(port.moved.isEmpty())
        assertEquals(5, out.declined)
        assertTrue(out.done.isEmpty())
    }

    @Test
    fun aMoveTooBigForOneRequestIsAskedInGroupsAndEverythingMoves() = runBlocking {
        val many = (1L..1_200L).map { item(it) }
        val port = FakePort(canManage = false, maxAsk = 500)
        val out = FolderTransfer(port, Dispatchers.Unconfined).move(many, trips)
        assertEquals(listOf(500, 500, 200), port.dialogs.map { it.size })
        assertEquals(1_200, out.done.size)
        assertEquals(0, out.couldNotAsk)
    }

    @Test
    fun aLargeFolderMergeMovesFileByFileInGroupsWithProgressAndCancelKeepsWhatMoved() = runBlocking {
        // b46: merging a folder into another is this same move of every file in the source folder.
        val folder = (1L..1_200L).map { item(it, path = "Pictures/Old/", bucket = "Old") }
        val port = FakePort(canManage = false, maxAsk = 500)
        val seen = mutableListOf<Int>()
        val out = FolderTransfer(port, Dispatchers.Unconfined).move(folder, trips, stop = { (seen.lastOrNull() ?: 0) >= 700 }, progress = { seen += it })
        assertEquals("never one request too big to make", listOf(500, 500), port.dialogs.map { it.size })
        assertEquals((1L..700L).toList(), port.moved)
        assertEquals((1..700).toList(), seen)
        assertTrue(out.stopped)
        assertEquals(700, out.done.size)
        assertEquals(1_200, out.total)
    }

    @Test
    fun aRequestThatCannotBeShownSaysSoInsteadOfLookingDeclined() = runBlocking {
        val port = FakePort(canManage = false, cannotAsk = true)
        val out = FolderTransfer(port, Dispatchers.Unconfined).move(items, trips)
        assertTrue(port.moved.isEmpty())
        assertEquals(5, out.couldNotAsk)
        assertEquals(0, out.declined)
    }

    @Test
    fun aDeclinedGroupStopsTheAskingAndCountsTheRestAsDeclined() = runBlocking {
        val many = (1L..1_200L).map { item(it) }
        val port = FakePort(canManage = false, maxAsk = 500, declineWith = 600L)
        val out = FolderTransfer(port, Dispatchers.Unconfined).move(many, trips)
        assertEquals("never asked again after a no", 2, port.dialogs.size)
        assertEquals(500, out.done.size)
        assertEquals(700, out.declined)
    }

    @Test
    fun itemsAlreadyThereAreSkippedAndAFolderThatRefusesTheTypeCountsAsFailed() = runBlocking {
        val here = item(9, path = "Pictures/trips")
        val port = FakePort(canManage = true, wrongType = setOf(3L))
        val out = FolderTransfer(port, Dispatchers.Unconfined).move(items + here, trips)
        assertFalse(9L in port.moved)
        assertEquals(1, out.skipped)
        assertEquals(1, out.failed)
        assertEquals(4, out.done.size)
        assertEquals(6, out.total)
    }

    @Test
    fun cancelStopsBetweenItemsAndKeepsWhatWasDone() = runBlocking {
        val port = FakePort(canManage = true)
        var seen = 0
        val out = FolderTransfer(port, Dispatchers.Unconfined).move(items, trips, stop = { seen >= 2 }, progress = { seen = it })
        assertEquals(listOf(1L, 2L), port.moved)
        assertTrue(out.stopped)
        assertEquals(2, out.done.size)
    }

    @Test
    fun aCancelAfterTheOneDialogWasAllowedSaysHowFarItGot() = runBlocking {
        // The usual merge path without media management (review b46, P3 7): one dialog, then Cancel part way.
        val port = FakePort(canManage = false)
        var seen = 0
        val out = FolderTransfer(port, Dispatchers.Unconfined).move(items, trips, stop = { seen >= 2 }, progress = { seen = it })
        assertEquals(listOf(listOf(1L, 2L, 3L, 4L, 5L)), port.dialogs)
        assertEquals(listOf(1L, 2L), port.moved)
        assertTrue(out.stopped)
        assertEquals("Moved 2 of 5 items to Trips", AlbumText.transfer(out, move = true, folder = "Trips"))
    }

    @Test
    fun aCancelBeforeTheDialogNeverAsks() = runBlocking {
        val port = FakePort(canManage = true, refuse = setOf(5L))
        var seen = 0
        val out = FolderTransfer(port, Dispatchers.Unconfined).move(items, trips, stop = { seen >= 4 }, progress = { seen = it })
        assertTrue(port.dialogs.isEmpty())
        assertTrue(out.stopped)
    }

    @Test
    fun copyNeverAsksAndCountsFailures() = runBlocking {
        val port = FakePort(canManage = false, wrongType = setOf(2L))
        var last = 0
        val out = FolderTransfer(port, Dispatchers.Unconfined).copy(items, trips, progress = { last = it })
        assertTrue(port.dialogs.isEmpty())
        assertEquals(listOf(1L, 3L, 4L, 5L), port.copied)
        assertEquals(1, out.failed)
        assertEquals(5, last)
    }

    @Test
    fun isInIgnoresCaseAndTheTrailingSlash() {
        assertTrue(FolderTransfer.isIn(item(1, path = "DCIM/Camera/"), "dcim/camera"))
        assertFalse(FolderTransfer.isIn(item(1, path = "DCIM/Camera/"), "DCIM/"))
    }
}
