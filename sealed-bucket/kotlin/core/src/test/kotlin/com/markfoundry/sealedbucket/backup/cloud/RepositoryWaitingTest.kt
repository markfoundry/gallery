package com.markfoundry.sealedbucket.backup.cloud

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What waits, as a host reads it before it vouches for a copy in the bucket (Free up space): every id of a delete or an erase that no run has
 * settled, whatever its step, apart from the put backs; not known (null) when nothing could start from what is saved; and the read changes nothing.
 */
class RepositoryWaitingTest {
    @get:Rule val tmp = TemporaryFolder()

    private val wrap = FakeDeviceWrap()
    private val place = Destination("s3.example.com", "b", "phone/", "us-west-004")
    private val targetId = "cloud:s3.example.com/b/phone/"
    private val keep by lazy { tmp.newFolder() }
    private val master = ByteArray(32) { (it + 1).toByte() }
    @Volatile private var allowed = true

    private fun repository() = Repository(Host(keep, tmp.newFolder(), wrap, { _, _ -> null }, { _, _ -> allowed }), { place })

    private fun save() = CloudSecrets(File(keep, RepoFiles.SECRETS), wrap).save("id", "k", CloudCode.generate(), master.copyOf(), targetId)

    private fun queueFile() = File(keep, RepoFiles.removalQueue(targetId))

    private fun queue(): RemovalQueue = CloudKeys(master.copyOf()).let { RemovalQueue(queueFile(), it, it.stamp(targetId)) }

    private fun id(n: Int) = "%064x".format(n)

    private fun seen(n: Int) = Tombstone(id(n), 1_000, 2_000)

    @Test
    fun everyDeleteAndEraseThatWaitsIsLeavingWhateverItsStep() {
        save()
        val q = queue()
        val deleted = checkNotNull(q.add(RemovalAction.DELETE, 30, listOf(RemovalItem(id(1), null), RemovalItem(id(2), null)), 10))
        checkNotNull(q.add(RemovalAction.ERASE_NOW, 0, listOf(RemovalItem(id(3), seen(3))), 11))
        checkNotNull(q.add(RemovalAction.PUT_BACK, 0, listOf(RemovalItem(id(4), seen(4))), 12))
        // One a run has begun on and one whose line is stored: both still wait to be settled.
        assertTrue(q.claim(deleted.rowId, id(1), Tombstone(id(1), 5, 6)))
        q.settle(marked = listOf(deleted.rowId to id(1)))
        val waiting = checkNotNull(repository().waiting())
        assertEquals(setOf(id(1), id(2), id(3)), waiting.leaving)
        assertEquals(setOf(id(4)), waiting.comingBack)
        assertEquals("only what a run has started on may be in the bucket already", setOf(id(1)), waiting.begun)
    }

    @Test
    fun whatARunHasStartedOnIsBegunBeforeItsLineIsStoredAndSoIsAPutBackThatWasBegun() {
        save()
        val q = queue()
        val deleted = checkNotNull(q.add(RemovalAction.DELETE, 30, listOf(RemovalItem(id(1), null), RemovalItem(id(2), null)), 10))
        val back = checkNotNull(q.add(RemovalAction.PUT_BACK, 0, listOf(RemovalItem(id(3), seen(3)), RemovalItem(id(4), seen(4))), 11))
        assertEquals(emptySet<String>(), checkNotNull(repository().waiting()).begun)
        // The line a run is about to write is recorded first: from then on the bucket may hold it.
        assertTrue(q.claim(deleted.rowId, id(2), Tombstone(id(2), 5, 6)))
        assertTrue(q.claim(back.rowId, id(3), null))
        assertEquals(setOf(id(2), id(3)), checkNotNull(repository().waiting()).begun)
        // A put back that wrote nothing is given back: it is no longer begun.
        q.release(back.rowId, id(3))
        assertEquals(setOf(id(2)), checkNotNull(repository().waiting()).begun)
    }

    @Test
    fun nothingWaitsWithNoQueueAndASettledIdNoLongerWaits() {
        save()
        assertEquals(emptySet<String>(), checkNotNull(repository().waiting()).leaving)
        val q = queue()
        val row = checkNotNull(q.add(RemovalAction.DELETE, 30, listOf(RemovalItem(id(1), null), RemovalItem(id(2), null)), 10))
        q.settle(done = listOf(row.rowId to id(1)))
        assertEquals(setOf(id(2)), checkNotNull(repository().waiting()).leaving)
        assertEquals(1, q.cancel(row.rowId))
        assertEquals(emptySet<String>(), checkNotNull(repository().waiting()).leaving)
    }

    @Test
    fun itIsNotKnownWhenNothingCouldStart() {
        assertNull("no key on this device", repository().waiting())
        save()
        checkNotNull(queue().add(RemovalAction.DELETE, 30, listOf(RemovalItem(id(1), null)), 10))
        allowed = false
        assertNull("no consent: never an empty answer", repository().waiting())
    }

    @Test
    fun theReadChangesNothingOfTheQueue() {
        save()
        checkNotNull(queue().add(RemovalAction.DELETE, 30, listOf(RemovalItem(id(1), null)), 10))
        val before = queueFile().readBytes()
        val stamp = queueFile().lastModified()
        repeat(3) { repository().waiting() }
        assertArrayEquals(before, queueFile().readBytes())
        assertEquals(stamp, queueFile().lastModified())
        assertEquals(listOf(queueFile().name, RepoFiles.SECRETS).sorted(), keep.list()!!.sorted())
    }
}
