package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.OrganizeFixtures.item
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

        override suspend fun allowWrites(items: List<MediaItem>): Boolean {
            dialogs += items.map { it.id }
            if (allow) allowed = items.mapTo(HashSet()) { it.id }
            return allow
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
