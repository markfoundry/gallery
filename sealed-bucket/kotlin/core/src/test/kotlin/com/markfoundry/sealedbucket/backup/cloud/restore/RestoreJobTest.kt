package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreRefusal
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The restore job's queue operations (no key, no network), its forgetting of a queue, a new queue for a session's stamp, and the sheet's check. */
class RestoreJobTest {
    @get:Rule val tmp = TemporaryFolder()

    private val keep by lazy { tmp.newFolder() }

    /** The name a phone that holds a queue finds it by: a literal, not the constant. */
    private val file by lazy { File(keep, "cloud-restore.json") }
    private val phone = FakeRestorePhone()
    private val ours = "a".repeat(32)
    private val theirs = "b".repeat(32)

    private fun job(phone: PhoneSide = this.phone, opener: (CoroutineScope) -> RestoreOpen = { throw AssertionError("no session is opened here") }) =
        RestoreJob(file, { phone }, MemoryLedger(), CoreLog.None, opener)

    /** A session of [stamp] whose bucket and list are never read: only its stamp is. */
    private fun session(stamp: String) = RestoreSession(stamp, "cloud:h/b/", Unread, { RestoreList { throw AssertionError("not read") } }, { throw AssertionError("not read") })

    private object Unread : BucketReader {
        override fun check(): CloudReader.RepoCheck = throw AssertionError("not read")
        override fun gate(allowMetered: Boolean): OpenWhy? = throw AssertionError("not read")
        override fun head(id: String, listedSize: Long) = throw AssertionError("not read")
        override fun window(obj: com.markfoundry.sealedbucket.backup.cloud.library.ChunkedObject, first: Long, count: Int, sink: (Long, ByteArray, Int) -> Unit) = throw AssertionError("not read")
    }

    private fun id(n: Int) = "%064x".format(n)

    private fun entry(n: Int) = CloudEntry(id(n), "IMG_$n.jpg", "DCIM/Camera/", "image/jpeg", 10, 1_700_000_000_000, 1_690_000_000_000, 0, 0, false, null, true, 1_700_000_000_000)

    private fun stampOnFile() = JSONObject(file.readText()).getString("stamp")

    /** A queue of [stamp] with item 1 being written into a hidden row and one orphan row, both this app's: their Uris. */
    private fun queueWithRows(stamp: String): List<String> {
        val hidden = phone.create(entry(1))
        val orphan = phone.create(entry(2))
        val q = RestoreQueueFile(file, stamp)
        val data = q.begin(listOf(id(1) to 10L, id(2) to 10L), allowMetered = false)!!
        q.save(data.copy(items = listOf(data.items[0].copy(step = Step.WRITING, uri = hidden), data.items[1]), orphans = listOf(orphan)))
        return listOf(hidden, orphan)
    }

    @Test
    fun theQueuesOwnOperationsNeedNoKeyAndKeepTheFilesStamp() {
        val job = job()
        for (none in listOf(job.state(), job.stop(), job.continueNow(), job.retryFailed(), job.pause(RestoreStatus.PAUSED_SYSTEM))) assertNull("no queue", none)
        assertNotNull(job.beginIn(session(ours), listOf(id(1) to 10L, id(2) to 20L, id(1) to 10L), allowMetered = true) { phone })
        assertEquals(RestoreStatus.GOING, job.state()!!.status)
        assertEquals("an id named twice is queued once", 2, job.state()!!.total)
        assertTrue(job.state()!!.allowMetered)
        val refused = job.pause(RestoreStatus.REFUSED, CloudWhy.NOT_ALLOWED)!!
        assertEquals(RestoreStatus.REFUSED to CloudWhy.NOT_ALLOWED, refused.status to refused.refused)
        assertEquals("a queue that is not going stays as it is", RestoreStatus.REFUSED, job.pause(RestoreStatus.PAUSED_NETWORK)!!.status)
        val again = job.continueNow()!!
        assertEquals(RestoreStatus.GOING to null, again.status to again.refused)
        assertEquals(RestoreStatus.STOPPED, job.stop()!!.status)
        assertEquals(RestoreStatus.GOING, job.continueNow()!!.status)
        assertEquals(RestoreStatus.PAUSED_NETWORK, job.pause(RestoreStatus.PAUSED_NETWORK)!!.status)
        // Try again: only failed items go again.
        val q = RestoreQueueFile(file, ours)
        q.save(q.load()!!.let { d -> d.copy(status = RestoreStatus.DONE, items = d.items.map { it.copy(step = Step.FAILED, why = RestoreWhy.MISSING) }) })
        assertEquals("a queue that ended stays as it is", RestoreStatus.DONE, job.stop()!!.status)
        val retried = job.retryFailed()!!
        assertEquals(RestoreStatus.GOING to 0, retried.status to retried.failedCount)
        assertEquals(retried, job.state())
        assertEquals("every save kept the file's own stamp", ours, stampOnFile())
        assertNotNull(job.queueOf(session(ours)))
        assertNull("a session of another destination has no queue here", job.queueOf(session(theirs)))
    }

    @Test
    fun aWholeRunThatCannotOpenLeavesAGoingQueueWaitingForContinueAsTheAppsRunDoes() {
        fun run(why: CloudWhy?) = job { RestoreOpen.Cannot(why) }.run(CoroutineScope(Job()), { null })
        job().beginIn(session(ours), listOf(id(1) to 10L), allowMetered = false) { phone }
        assertNull("no reason: the saved files could not be read now", (run(null) as RestoreJob.Run.Cannot).why)
        assertEquals("paused by the system", RestoreStatus.PAUSED_SYSTEM to null, job().state()!!.let { it.status to it.refused })
        assertEquals(RestoreStatus.GOING, job().continueNow()!!.status)
        assertEquals(CloudWhy.NO_SECRETS, (run(CloudWhy.NO_SECRETS) as RestoreJob.Run.Cannot).why)
        assertEquals("refused, with the reason", RestoreStatus.REFUSED to CloudWhy.NO_SECRETS, job().state()!!.let { it.status to it.refused })
        // A queue that is not going stays as it is.
        job().stop()
        run(CloudWhy.NOT_ALLOWED)
        assertEquals(RestoreStatus.STOPPED, job().state()!!.status)
        // No queue: nothing is made.
        file.delete()
        run(null)
        assertFalse(file.exists())
    }

    @Test
    fun clearDeletesTheHiddenRowsTheQueueNamesBeforeTheFile() {
        val rows = queueWithRows(ours)
        val asked = ArrayList<String>()
        val refusing = object : FakeRestorePhone() {
            override fun delete(uri: String) {
                asked += uri
                assertTrue("the file is still there when a row goes", file.isFile)
                if (uri == rows[0]) throw IOException("not this app's any more")
                phone.delete(uri)
            }
        }
        job().clear(refusing)
        assertEquals("every row it names, one that will not go too", rows, asked)
        assertFalse(file.exists())
        assertTrue("the row that would go went", rows[1] !in phone.pending)
        assertNull(job().state())
        // No queue: nothing is asked.
        asked.clear()
        job().clear(refusing)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aQueueAnotherDestinationLeftIsForgottenFirstItsHiddenRowsBeforeTheFile() {
        val rows = queueWithRows(theirs)
        var made = 0
        val seen = ArrayList<Boolean>()
        phone.onEvent = { if (it == "delete") seen += file.isFile }
        val begun = job().beginIn(session(ours), listOf(id(7) to 70L), allowMetered = false) { made++; phone }!!
        assertEquals("the phone port is made once, to forget", 1, made)
        assertEquals("both rows went while the old file was still there", listOf(true, true), seen)
        assertTrue(rows.none { it in phone.pending })
        assertEquals(RestoreStatus.GOING to 1, begun.status to begun.total)
        assertEquals(ours, stampOnFile())
        assertTrue("the old queue's rows are not carried over", RestoreQueueFile(file, ours).uris().isEmpty())
        // A queue of this destination that has not ended: nothing is forgotten, nothing begun.
        seen.clear()
        assertNull(job().beginIn(session(ours), listOf(id(8) to 80L), allowMetered = false) { made++; phone })
        assertEquals(1, made)
        assertEquals(listOf(id(7)), RestoreQueueFile(file, ours).load()!!.items.map { it.id })
        // No queue at all: the port is not made.
        file.delete()
        assertNotNull(job().beginIn(session(ours), listOf(id(9) to 90L), allowMetered = false) { made++; phone })
        assertEquals(1, made)
        assertTrue(seen.isEmpty())
    }

    @Test
    fun theSheetsCheckReadsThePhoneThenTheBackupThenTheQueueAndRefusesMostUrgentFirst() {
        val order = ArrayList<String>()
        val watched = object : FakeRestorePhone() {
            override fun seesEverything() = false.also { order += "sees" }
            override fun readsOriginals() = false.also { order += "originals" }
            override fun freeBytes() = 0L.also { order += "free" }
        }
        val chosen = listOf(Chosen(id(1), 1000, video = false, onPhone = false), Chosen(id(2), 500, video = true, onPhone = true))
        fun check(backup: Boolean, work: Boolean) = runBlocking {
            job(watched).check(chosen, { backup.also { order += "backup" } }, { work.also { order += "work" } })
        }
        val all = check(backup = true, work = true)
        assertEquals(listOf("sees", "originals", "free", "backup", "work"), order)
        assertEquals(listOf(RestoreRefusal.PARTIAL_ACCESS, RestoreRefusal.NO_LOCATION_ACCESS, RestoreRefusal.NO_ROOM, RestoreRefusal.BACKUP_RUNNING, RestoreRefusal.RESTORE_RUNNING), all.refusals)
        assertEquals(listOf(1L, 1L, 1000L, 1L), listOf(all.photos.toLong(), all.videos.toLong(), all.bytes, all.alreadyHere.toLong()))
        assertTrue(check(backup = false, work = false).refusals.none { it == RestoreRefusal.BACKUP_RUNNING || it == RestoreRefusal.RESTORE_RUNNING })
        // A queue that has not ended is a restore queued, whatever its stamp: the work is not asked then.
        queueWithRows(theirs)
        order.clear()
        assertTrue(RestoreRefusal.RESTORE_RUNNING in check(backup = false, work = false).refusals)
        assertFalse("work" in order)
        val q = RestoreQueueFile(file, theirs)
        q.save(q.load()!!.copy(status = RestoreStatus.DONE))
        order.clear()
        assertFalse("a queue that ended is not", RestoreRefusal.RESTORE_RUNNING in check(backup = false, work = false).refusals)
        assertEquals("work", order.last())
    }
}
