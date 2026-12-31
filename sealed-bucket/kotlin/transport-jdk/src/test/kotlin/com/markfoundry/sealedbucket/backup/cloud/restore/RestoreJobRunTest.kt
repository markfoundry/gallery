package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.cloud.BucketDoors
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.backup.cloud.FakeDeviceWrap
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.LibraryHost
import com.markfoundry.sealedbucket.backup.cloud.RecordingLog
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryBucket
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryKit
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalKit
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import com.markfoundry.sealedbucket.net.LoopbackNet
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A restore made by [com.markfoundry.sealedbucket.backup.cloud.Repository.restore] over a bucket that checks every signature: the files the bucket's
 * own list names are restored to the phone, a backup holds it off, a destination that cannot be read is a reason, and nothing the session loaded
 * outlives a run, whichever way it ends.
 */
class RestoreJobRunTest {
    /** The process is gone: nothing handles it. */
    private class Killed : Error("killed")

    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val keep by lazy { tmp.newFolder() }
    private val wrap = FakeDeviceWrap()
    private val loads = ArrayList<Pair<ByteArray, CloudCode>>()
    private val log = RecordingLog()
    private val phone = FakeRestorePhone()
    private val ledger = MemoryLedger()
    @Volatile private var allowed = true
    @Volatile private var link = Link.UNMETERED
    @Volatile private var consentThrows = false
    private val consent = BucketConsent { _, _ -> if (consentThrows) throw IllegalStateException("the host's consent failed") else allowed }
    private val place by lazy { Destination("127.0.0.1", rig.server.bucket, rig.prefix, rig.server.region) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun stop() {
        scope.cancel()
        rig.close()
    }

    private val doors = BucketDoors { to, access -> BucketGateway(LoopbackNet.bucketPolicy(to.host, to.bucket, rig.server.port), LoopbackNet.transport(), consent, access, to.region) }

    private fun job() = CoreKit.watchedRepository(Host(keep, tmp.newFolder(), wrap, doors, consent, log), { place }, loads)
        .restore(LibraryHost({ link }, { phone }, ledger, { "" }))

    private fun save() {
        val access = rig.server.credentials
        CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save(access.keyId, access.secret, rig.code, rig.master, place.targetId)
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Files 1 to [n] in the bucket, and its list naming them. */
    private fun fill(n: Int) {
        val entries = (1..n).map { k ->
            val plain = Random(k).nextBytes(3000 + k)
            rig.server.objects[rig.prefix + "o/" + OriginalKit.id(k)] = Stored(OriginalKit.seal(rig.master, OriginalKit.id(k), plain), emptyMap())
            LibraryKit.entry(k, size = plain.size.toLong(), sha = sha(plain), id = OriginalKit.id(k))
        }
        LibraryBucket.put(rig, LibraryKit.name(1), 1, entries)
    }

    private fun codeWiped(code: CloudCode) = CoreKit.codeBytes(code).all { it == 0.toByte() }

    /** Every master key loaded is zeroed at once; every code goes when its session closes (a moment after, on the scope's thread). */
    private fun awaitWiped(what: String) {
        assertTrue("$what: something was loaded", loads.isNotEmpty())
        val end = System.currentTimeMillis() + 5_000
        for ((master, code) in loads) {
            assertTrue("$what: the master key", master.all { it == 0.toByte() })
            while (!codeWiped(code)) {
                if (System.currentTimeMillis() > end) fail("$what: the code was not wiped")
                Thread.sleep(10)
            }
        }
    }

    @Test
    fun anItemDeletedFromTheBackupIsNotRestoredNotReadAndSaidInItsOwnWords() {
        save()
        fill(2)
        // Another device deleted item 2 after it was queued here: a tombstone later than its entry. Its object is still in the bucket (held).
        LibraryBucket.put(rig, LibraryKit.name(2), ("""{"seg":1,"seq":2,"replaces":[]}""" + "\n" + rig.tombstone(OriginalKit.id(2), 1_000_000, Long.MAX_VALUE)).toByteArray())
        val job = job()
        assertTrue(job.begin(listOf(OriginalKit.id(1) to 3001L, OriginalKit.id(2) to 3002L, OriginalKit.id(3) to 10L), allowMetered = false) { phone })
        rig.server.requests.clear()
        val end = (job.run(scope, { null }, {}) as RestoreJob.Run.Ended).state
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(1, end.restored)
        assertEquals("deleted on purpose is not the same as lost", mapOf(RestoreWhy.DELETED_FROM_BACKUP to 1, RestoreWhy.MISSING to 1), end.failed)
        assertEquals(1, phone.publishes.size)
        assertEquals("nothing of the deleted item is fetched", emptyList<String>(), rig.server.requests("GET", "o/" + OriginalKit.id(2)).map { it.key })
        assertEquals(setOf("o/" + OriginalKit.id(1)), ledger.records(place.targetId).values.map { it.destPath }.toSet())
    }

    @Test
    fun aRunRestoresWhatTheBucketsOwnListNames() {
        save()
        fill(2)
        val job = job()
        // Item 3 is in the queue but not in the bucket's list: missing, never restored from the queue's word.
        assertTrue(job.begin(listOf(OriginalKit.id(1) to 3001L, OriginalKit.id(2) to 3002L, OriginalKit.id(3) to 10L), allowMetered = false) { phone })
        awaitWiped("begin")
        loads.clear()
        val states = ArrayList<RestoreStatus>()
        val end = (job.run(scope, { null }, { states += it.status }) as RestoreJob.Run.Ended).state
        assertEquals(RestoreStatus.DONE, end.status)
        assertEquals(2, end.restored)
        assertEquals(mapOf(RestoreWhy.MISSING to 1), end.failed)
        assertEquals(2, phone.publishes.size)
        assertEquals("a ledger row of the destination for each", 2, ledger.records(place.targetId).size)
        assertTrue("told after every save", states.size >= 3)
        assertTrue("the engine writes to the host's log", log.lines.contains("run: done, 3 items"))
        // The list read is the library's saved list in the kept folder, and the queue is where a phone that holds one finds it.
        assertTrue(File(keep, "cloud-library").isDirectory)
        assertTrue(File(keep, "cloud-restore.json").isFile)
        awaitWiped("run")
        assertTrue("only the run's own session closed", scope.isActive)
        assertTrue(LibraryBucket.writes(rig).isEmpty())
    }

    @Test
    fun aRestoreNeverRunsWhileABackupDoes() {
        save()
        fill(1)
        val job = job()
        assertTrue(job.begin(listOf(OriginalKit.id(1) to 3001L), allowMetered = false) { phone })
        assertTrue(BackupRunning.global.tryEnter())
        try {
            val end = (job.run(scope, { null }) as RestoreJob.Run.Ended).state
            assertEquals(RestoreStatus.PAUSED_BACKUP, end.status)
            assertTrue("nothing was read or written", phone.publishes.isEmpty() && rig.server.requests("GET", "o/").isEmpty())
        } finally {
            BackupRunning.global.exit()
        }
        awaitWiped("paused")
        assertEquals("the queue waits for Continue", RestoreStatus.PAUSED_BACKUP, job.state()!!.status)
        // The steps the app runs take the same flag: the run over a session it opened is held off too.
        job.continueNow()
        val session = (job.open(scope) as RestoreOpen.Ready).session
        assertTrue(BackupRunning.global.tryEnter())
        try {
            assertEquals(RestoreStatus.PAUSED_BACKUP, job.runIn(session, { null }).status)
            assertTrue(phone.publishes.isEmpty())
        } finally {
            BackupRunning.global.exit()
        }
        job.continueNow()
        assertEquals(RestoreStatus.DONE, (job.run(scope, { null }) as RestoreJob.Run.Ended).state.status)
    }

    @Test
    fun aDestinationThatCannotBeReadIsAReasonAndAQueueOfAnotherIsNone() {
        val job = job()
        assertEquals(CloudWhy.NO_SECRETS, (job.run(scope, { null }) as RestoreJob.Run.Cannot).why)
        assertFalse(job.begin(listOf(OriginalKit.id(1) to 3001L), allowMetered = false) { phone })
        assertFalse("nothing was queued", File(keep, "cloud-restore.json").exists())
        save()
        allowed = false
        loads.clear()
        assertEquals(CloudWhy.NOT_ALLOWED, (job.run(scope, { null }) as RestoreJob.Run.Cannot).why)
        assertFalse(job.begin(listOf(OriginalKit.id(1) to 3001L), allowMetered = false) { phone })
        awaitWiped("not allowed")
        // A queue going when the destination cannot be read any more waits for Continue with the reason, as the app's run leaves it.
        allowed = true
        assertTrue(job.begin(listOf(OriginalKit.id(1) to 3001L), allowMetered = false) { phone })
        allowed = false
        assertEquals(CloudWhy.NOT_ALLOWED, (job.run(scope, { null }) as RestoreJob.Run.Cannot).why)
        val settled = job.state()!!
        assertEquals(RestoreStatus.REFUSED to CloudWhy.NOT_ALLOWED, settled.status to settled.refused)
        File(keep, "cloud-restore.json").delete()
        allowed = true
        // A queue another destination left: no queue of this one, and the run leaves it as it is.
        val foreign = RestoreQueueFile(File(keep, "cloud-restore.json"), "f".repeat(32))
        foreign.begin(listOf(OriginalKit.id(1) to 3001L), allowMetered = false)
        val before = File(keep, "cloud-restore.json").readText()
        loads.clear()
        assertEquals(RestoreJob.Run.NoQueue, job.run(scope, { null }))
        assertEquals(before, File(keep, "cloud-restore.json").readText())
        awaitWiped("no queue")
    }

    @Test
    fun onMobileDataARunReadsTheListAndTheFilesOnlyWhenItsQueueAllowedIt() {
        save()
        fill(2)
        val job = job()
        link = Link.METERED
        assertTrue(job.begin(listOf(OriginalKit.id(1) to 3001L), allowMetered = true) { phone })
        val allowed = (job.run(scope, { null }) as RestoreJob.Run.Ended).state
        assertEquals(RestoreStatus.DONE to 1, allowed.status to allowed.restored)
        // Not allowed for this restore: it waits for the network, and nothing of the file is asked for.
        assertTrue(job.begin(listOf(OriginalKit.id(2) to 3002L), allowMetered = false) { phone })
        val gets = rig.server.requests("GET", "o/").size
        assertEquals(RestoreStatus.PAUSED_NETWORK, (job.run(scope, { null }) as RestoreJob.Run.Ended).state.status)
        assertEquals(gets, rig.server.requests("GET", "o/").size)
        assertEquals(1, phone.publishes.size)
    }

    @Test
    fun nothingTheSessionLoadedOutlivesAThrowWhileOpeningOrRunning() {
        save()
        fill(1)
        val job = job()
        assertTrue(job.begin(listOf(OriginalKit.id(1) to 3001L), allowMetered = false) { phone })
        // A hidden row a failure left: the run's first step deletes it, before it reads anything (the session's own check wipes the code too).
        val keyless = RestoreQueueFile(File(keep, "cloud-restore.json"), null)
        keyless.save(keyless.load()!!.copy(orphans = listOf(phone.create(LibraryKit.entry(9)))))
        loads.clear()
        phone.onEvent = { if (it == "delete") throw Killed() }
        try {
            job.run(scope, { null })
            fail("the kill goes through")
        } catch (_: Killed) {
        }
        awaitWiped("a throw in the run")
        assertTrue(scope.isActive)
        phone.onEvent = {}
        consentThrows = true
        loads.clear()
        try {
            job.run(scope, { null })
            fail("the host's consent failure goes through")
        } catch (_: IllegalStateException) {
        }
        awaitWiped("a throw while opening")
        // A caller's scope with no job of its own: the run makes one and closes it.
        consentThrows = false
        job.clear(phone)
        loads.clear()
        assertEquals(RestoreJob.Run.NoQueue, job.run(CoroutineScope(Dispatchers.IO), { null }))
        awaitWiped("a scope with no job")
    }
}
