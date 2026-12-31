package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.SimulatedKill
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The durable queue (design 2, 4): ids, steps, Uris and byte counts and nothing else; whole on every save, bound to its destination. */
class RestoreQueueTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file by lazy { File(tmp.newFolder(), "no_backup/" + RestoreQueueFile.FILE_NAME) }
    private val stamp = "a".repeat(32)

    private fun id(n: Int) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest("object $n".toByteArray()))

    private fun queue(writer: (File, ByteArray) -> Unit = RestoreQueueFile::writeSynced, stamp: String = this.stamp) = RestoreQueueFile(file, stamp, writer)

    @Test
    fun aQueueIsSavedWholeAndReadBackAsItWas() {
        val q = queue()
        val data = q.begin(listOf(id(1) to 100L, id(2) to 2000L, id(1) to 100L), allowMetered = true)!!
        assertEquals("an id named twice is queued once", listOf(id(1), id(2)), data.items.map { it.id })
        val next = data.copy(
            status = RestoreStatus.NO_ROOM, needBytes = 640, refused = CloudWhy.NOT_ALLOWED, orphans = listOf("content://media/external_primary/images/media/7"),
            items = listOf(data.items[0].copy(step = Step.WRITING, uri = "content://media/external_primary/images/media/8", done = 50), data.items[1].copy(step = Step.FAILED, why = RestoreWhy.DAMAGED)),
        )
        q.save(next)
        assertEquals(next, queue().load())
        // A published item keeps the row as its publish showed it (id, size, modified time; no name).
        val shown = next.copy(items = listOf(next.items[0].copy(step = Step.PUBLISHED, done = 100, shown = Shown(812, 100, 1_700_000_001_000)), next.items[1]))
        q.save(shown)
        assertEquals(shown, queue().load())
        // The state counts what is done and what is written, nothing more.
        val state = next.state()
        assertEquals(2, state.total)
        assertEquals(mapOf(RestoreWhy.DAMAGED to 1), state.failed)
        assertEquals(listOf(id(2)), state.failedIds)
        assertEquals(2100L, state.bytesTotal)
        assertEquals("the written part of the file being restored, and the failed one looked at", 2050L, state.bytesDone)
        assertEquals(640L, state.needBytes)
        assertTrue(state.allowMetered)
    }

    @Test
    fun aDateNotKeptIsSavedWithItsItemAndCountedOnlyForARestoredOne() {
        val q = queue()
        val data = q.begin(listOf(id(1) to 10L, id(2) to 20L, id(3) to 30L), allowMetered = false)!!
        val next = data.copy(
            items = listOf(
                data.items[0].copy(step = Step.RESTORED, dateLost = true),
                data.items[1].copy(step = Step.RESTORED),
                data.items[2].copy(step = Step.WRITING, uri = "content://media/external_primary/images/media/8", done = 30, dateLost = true),
            ),
        )
        q.save(next)
        assertEquals(next, queue().load())
        assertEquals("a file not shown yet is not counted", 1, next.state().datesNotKept)
        assertFalse("written only when true", file.readText().contains("\"dl\":false"))
        // Try again queues a failed item afresh: nothing of its last try is kept.
        q.save(next.copy(items = next.items.mapIndexed { i, it -> if (i == 2) it.copy(step = Step.FAILED, why = RestoreWhy.NOT_WRITTEN, uri = null, done = 0) else it }))
        assertFalse(q.retryFailed()!!.items[2].dateLost)
    }

    @Test
    fun theFileHoldsNoNameAndAKillWhileSavingLeavesTheQueueBefore() {
        val q = queue()
        val first = q.begin(listOf(id(1) to 100L), allowMetered = false)!!
        val text = file.readText()
        for (word in listOf("IMG", "DCIM", "jpg", "image/")) assertFalse(word, word in text)
        // A writer that dies half way through the bytes, as a killed process would.
        val dying = queue(writer = { f, bytes ->
            FileOutputStream(f).use { it.write(bytes, 0, bytes.size / 2) }
            throw SimulatedKill()
        })
        try {
            dying.save(first.copy(items = listOf(first.items[0].copy(step = Step.RESTORED))))
        } catch (_: SimulatedKill) {
        }
        assertEquals("the queue as it was before the save that was cut", first, queue().load())
    }

    @Test
    fun aQueueOfAnotherDestinationOrNotWholeIsNoQueue() {
        queue().begin(listOf(id(1) to 100L), allowMetered = false)
        assertNull("another bucket, folder or key", queue(stamp = "b".repeat(32)).load())
        file.writeText(file.readText().dropLast(5))
        assertNull(queue().load())
        file.writeText("""{"v":1,"stamp":"$stamp","status":"GOING","items":[{"id":"nothex","s":1,"step":"WAITING","done":0}]}""")
        assertNull(queue().load())
        file.writeText("""{"v":2,"stamp":"$stamp","status":"GOING","items":[]}""")
        assertNull("a newer queue is not read as this one", queue().load())
    }

    @Test
    fun aQueueThatHasNotEndedIsNotReplacedAndTryAgainQueuesTheFailedOnly() {
        val q = queue()
        val data = q.begin(listOf(id(1) to 10L, id(2) to 20L, id(3) to 30L), allowMetered = false)!!
        assertNull("a restore is queued already", q.begin(listOf(id(4) to 1L), allowMetered = false))
        assertEquals(RestoreStatus.STOPPED, q.stop()!!.status)
        assertEquals(RestoreStatus.GOING, q.continueNow()!!.status)
        q.save(
            data.copy(
                status = RestoreStatus.DONE,
                items = listOf(data.items[0].copy(step = Step.RESTORED), data.items[1].copy(step = Step.FAILED, why = RestoreWhy.MISSING), data.items[2].copy(step = Step.FAILED, why = RestoreWhy.DAMAGED, uri = "content://media/external_primary/images/media/1")),
            ),
        )
        assertEquals("a finished queue stays finished", RestoreStatus.DONE, q.stop()!!.status)
        val again = q.retryFailed()!!
        assertEquals(RestoreStatus.GOING, again.status)
        assertEquals(listOf(Step.RESTORED, Step.WAITING, Step.WAITING), again.items.map { it.step })
        assertTrue(again.items.all { it.why == null })
        assertEquals("a hidden row a failure left is deleted by the next run", listOf("content://media/external_primary/images/media/1"), again.orphans)
        // A finished queue makes room for a new one.
        q.save(again.copy(status = RestoreStatus.DONE))
        assertEquals(listOf(id(4)), q.begin(listOf(id(4) to 1L), allowMetered = false)!!.items.map { it.id })
        q.delete()
        assertNull(q.load())
    }

    @Test
    fun aDeletedIdEndsWhatIsNotOnThePhoneYetAndLeavesWhatIs() {
        val q = queue()
        val data = q.begin(listOf(id(1) to 10L, id(2) to 20L, id(3) to 30L, id(4) to 40L, id(5) to 50L), allowMetered = false)!!
        val row = "content://media/external_primary/images/media/9"
        q.save(
            data.copy(
                items = listOf(
                    data.items[0],
                    data.items[1].copy(step = Step.WRITING, uri = row, done = 5),
                    data.items[2].copy(step = Step.PUBLISHED, uri = "content://media/external_primary/images/media/7", done = 30, shown = Shown(7, 30, 1_700_000_000_000)),
                    data.items[3].copy(step = Step.FAILED, why = RestoreWhy.DAMAGED),
                    data.items[4],
                ),
            ),
        )
        val after = q.endDeleted(setOf(id(1), id(2), id(3), id(4)))!!
        assertEquals(listOf(Step.FAILED, Step.FAILED, Step.PUBLISHED, Step.FAILED, Step.WAITING), after.items.map { it.step })
        assertEquals(listOf(RestoreWhy.DELETED_FROM_BACKUP, RestoreWhy.DELETED_FROM_BACKUP, null, RestoreWhy.DELETED_FROM_BACKUP, null), after.items.map { it.why })
        assertEquals("nothing of a part written is kept, and its hidden row goes with the next run", listOf(row), after.orphans)
        assertNull(after.items[1].uri)
        assertEquals(0L, after.items[1].done)
        assertEquals("saved", after, queue().load())
        assertEquals("asked again, nothing changes", after, q.endDeleted(setOf(id(1), id(2))))
        assertEquals(mapOf(RestoreWhy.DELETED_FROM_BACKUP to 3), after.state().failed)
        q.delete()
        assertNull("no queue, nothing to end", q.endDeleted(setOf(id(1))))
    }

    @Test
    fun theKeylessViewChangesAnyQueueKeepsItsStampAndNeverBeginsOne() {
        val q = queue()
        val data = q.begin(listOf(id(1) to 10L, id(2) to 20L), allowMetered = true)!!
        q.save(data.copy(items = listOf(data.items[0].copy(step = Step.WRITING, uri = "content://media/external_primary/images/media/5", done = 4), data.items[1]), orphans = listOf("content://media/external_primary/video/media/6")))
        val keyless = RestoreQueueFile(file, null)
        assertEquals(RestoreStatus.GOING, keyless.load()!!.status)
        assertEquals(listOf("content://media/external_primary/images/media/5", "content://media/external_primary/video/media/6"), keyless.uris())
        // A pause changes only a queue that is going, and keeps the stamp: the stamped queue reads it back.
        assertEquals(RestoreStatus.PAUSED_SYSTEM, keyless.pause(RestoreStatus.PAUSED_SYSTEM)!!.status)
        assertEquals(RestoreStatus.PAUSED_SYSTEM, queue().load()!!.status)
        assertEquals("a paused queue is not paused again with another reason", RestoreStatus.PAUSED_SYSTEM, keyless.pause(RestoreStatus.CANNOT_TELL)!!.status)
        assertEquals(RestoreStatus.GOING, keyless.continueNow()!!.status)
        val refused = keyless.pause(RestoreStatus.REFUSED, CloudWhy.NOT_ALLOWED)!!
        assertEquals(CloudWhy.NOT_ALLOWED, refused.refused)
        assertEquals(CloudWhy.NOT_ALLOWED, queue().load()!!.state().refused)
        keyless.continueNow()
        assertEquals("a reason goes only with a refusal", null, keyless.pause(RestoreStatus.PAUSED_NETWORK, CloudWhy.NOT_ALLOWED)!!.refused)
        assertEquals(RestoreStatus.STOPPED, keyless.stop()!!.status)
        assertNull("another destination's queue is still not this one's", queue(stamp = "b".repeat(32)).load())
        assertEquals(stamp, org.json.JSONObject(file.readText()).getString("stamp"))
        try {
            keyless.begin(listOf(id(3) to 1L), allowMetered = false)
            org.junit.Assert.fail("a queue is begun only for a destination")
        } catch (e: IllegalStateException) {
            // refused
        }
        keyless.delete()
        assertNull(queue().load())
        assertEquals(emptyList<String>(), keyless.uris())
        assertNull("nothing to change once it is gone", keyless.pause(RestoreStatus.PAUSED_SYSTEM))
    }

    @Test
    fun twoQueueObjectsOfOneFileNeverInterleaveALookAndASave() {
        val events = java.util.Collections.synchronizedList(ArrayList<String>())
        val release = java.util.concurrent.CountDownLatch(1)
        val inA = java.util.concurrent.CountDownLatch(1)
        queue().begin(listOf(id(1) to 10L), allowMetered = false)
        // The worker's queue holds the file (its save is slow); the card's Stop, on another object of the same file, waits for it.
        val worker = queue(writer = { f, bytes ->
            events += "worker in"
            inA.countDown()
            release.await()
            RestoreQueueFile.writeSynced(f, bytes)
            events += "worker out"
        })
        val card = RestoreQueueFile(file, null, writer = { f, bytes ->
            events += "card in"
            RestoreQueueFile.writeSynced(f, bytes)
        })
        val a = Thread { worker.pause(RestoreStatus.PAUSED_NETWORK) }.also { it.start() }
        inA.await()
        val b = Thread { card.stop() }.also { it.start() }
        Thread.sleep(300)
        assertEquals("the card's change waits for the worker's save", listOf("worker in"), events.toList())
        release.countDown()
        a.join(5_000)
        b.join(5_000)
        assertEquals(listOf("worker in", "worker out", "card in"), events.toList())
        assertEquals("the card read what the worker saved", RestoreStatus.STOPPED, queue().load()!!.status)
    }

    @Test
    fun aQueueThatWasRemovedIsNotMadeAgainByASave() {
        val q = queue()
        val data = q.begin(listOf(id(1) to 10L), allowMetered = false)!!
        q.delete()
        for (view in listOf(q, RestoreQueueFile(file, null))) {
            try {
                view.save(data.copy(status = RestoreStatus.STOPPED))
                fail("a removed queue must not be made again")
            } catch (_: QueueGone) {
            }
            assertFalse(file.exists())
        }
        assertNull(q.stop())
        assertNull(q.pause(RestoreStatus.PAUSED_SYSTEM))
        assertFalse(file.exists())
        assertEquals("a new restore still makes one", listOf(id(2)), q.begin(listOf(id(2) to 5L), allowMetered = false)!!.items.map { it.id })
        assertTrue(file.isFile)
    }

    @Test
    fun aQueueThatNamesARowByAnythingButAMediaStoreUriIsNoQueue() {
        val q = queue()
        val data = q.begin(listOf(id(1) to 10L, id(2) to 20L, id(3) to 30L), allowMetered = false)!!
        val row = "content://media/external_primary/images/media/"
        val good = data.copy(
            items = listOf(data.items[0].copy(step = Step.WRITING, uri = row + 5), data.items[1].copy(step = Step.PUBLISHED, uri = row + 6), data.items[2].copy(step = Step.FAILED, why = RestoreWhy.MISSING)),
            orphans = listOf(row + 7),
        )
        q.save(good)
        assertEquals(good, queue().load())
        val bad = mapOf(
            "another provider's row" to good.copy(items = listOf(good.items[0].copy(uri = "content://com.other.app/5"), good.items[1], good.items[2])),
            "a file path" to good.copy(items = listOf(good.items[0], good.items[1].copy(uri = "file:///sdcard/DCIM/a.jpg"), good.items[2])),
            "no row named" to good.copy(items = listOf(good.items[0], good.items[1], good.items[2].copy(uri = "content://media/"))),
            "a row being written with no Uri" to good.copy(items = listOf(good.items[0].copy(uri = null), good.items[1], good.items[2])),
            "a row shown with no Uri" to good.copy(items = listOf(good.items[0], good.items[1].copy(uri = null), good.items[2])),
            "an orphan of another provider" to good.copy(orphans = listOf("content://downloads/public/1")),
        )
        for ((what, d) in bad) {
            q.save(d)
            assertNull(what, queue().load())
            assertNull(what, RestoreQueueFile(file, null).load())
            q.delete()
            q.begin(listOf(id(1) to 10L, id(2) to 20L, id(3) to 30L), allowMetered = false)
        }
    }
}
