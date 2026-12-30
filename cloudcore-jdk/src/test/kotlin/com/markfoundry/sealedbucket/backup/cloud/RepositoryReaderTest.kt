package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketDoor
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.LoopbackNet
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The read-only session of the screens and the restore, made from what a destination keeps on the device: the reasons, the keys, the doors, the tries. */
class RepositoryReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val keep by lazy { tmp.newFolder() }
    private val wrap = FakeDeviceWrap()
    private val loads = ArrayList<Pair<ByteArray, CloudCode>>()
    @Volatile private var allowed = true
    private val consent = BucketConsent { _, _ -> allowed }
    private val place by lazy { Destination("127.0.0.1", rig.server.bucket, rig.prefix, rig.server.region) }
    private val scopes = CopyOnWriteArrayList<CoroutineScope>()

    /** Every door the host was asked for, in order (null: none given), each watched for its cancel. */
    private val opened = CopyOnWriteArrayList<Watched?>()

    private class Watched(private val door: BucketDoor) : BucketDoor by door {
        @Volatile var cancelled = false

        override fun cancel() {
            cancelled = true
            door.cancel()
        }
    }

    @After
    fun stop() {
        for (s in scopes) s.cancel()
        rig.close()
    }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }

    /** As the app's: a new gateway with a transport of its own for each client, asking the host's consent before every request. */
    private fun doors(reachable: Boolean = true) = BucketDoors { to, access ->
        val door = if (reachable) Watched(BucketGateway(LoopbackNet.bucketPolicy(to.host, to.bucket, rig.server.port), LoopbackNet.transport(), consent, access, to.region)) else null
        door.also { opened += it }
    }

    private fun repository(destination: () -> Destination? = { place }, doors: BucketDoors = doors(), consent: BucketConsent = this.consent, log: CoreLog = CoreLog.None) =
        CoreKit.watchedRepository(Host(keep, tmp.newFolder(), wrap, doors, consent, log), destination, loads)

    private fun save(targetId: String = place.targetId, master: ByteArray = rig.master) {
        val access = rig.server.credentials
        CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save(access.keyId, access.secret, rig.code, master, targetId)
    }

    private fun ready(made: Repository.Reader) = made as? Repository.Reader.Ready ?: throw AssertionError("not ready: ${(made as Repository.Reader.Cannot).why}")

    private fun why(made: Repository.Reader): CloudWhy? = (made as? Repository.Reader.Cannot)?.why

    private fun codeWiped(code: CloudCode) = CoreKit.codeBytes(code).all { it == 0.toByte() }

    private fun assertWiped(what: String) {
        assertTrue("$what: something was loaded", loads.isNotEmpty())
        for ((master, code) in loads) {
            assertTrue("$what: the master key", master.all { it == 0.toByte() })
            assertTrue("$what: the code", codeWiped(code))
        }
    }

    private fun awaitWiped(code: CloudCode) {
        val end = System.currentTimeMillis() + 5_000
        while (!codeWiped(code)) {
            if (System.currentTimeMillis() > end) fail("the session's code was not wiped")
            Thread.sleep(10)
        }
    }

    @Test
    fun eachReasonComesInTheRunsOrderAndNothingItLoadedOutlivesIt() {
        val clash = place.copy(prefix = "o/")
        val elsewhere = { save(targetId = "cloud:s3.example.com/b/") }
        val zeros = { save(master = ByteArray(32)) }
        // (what, destination, consent, secrets, doors, reason): each reason with every later fault too, so the first one named is the one said.
        val faults = listOf("no secrets" to null, "secrets of another place" to elsewhere, "a master key of zeros" to zeros)
        val rows = faults.flatMap { (fault, saved) ->
            listOf(
                listOf("no destination, $fault", null, false, saved, false, CloudWhy.WRONG_ENDPOINT),
                listOf("no consent, $fault", clash, false, saved, false, CloudWhy.NOT_ALLOWED),
                listOf("a folder with one of the backup's own names, $fault", clash, true, saved, false, CloudWhy.BAD_FOLDER),
                listOf("$fault, and no door either", place, true, saved, false, CloudWhy.NO_SECRETS),
            )
        } + listOf(
            listOf("no door to that place", place, true, { save() }, false, CloudWhy.WRONG_ENDPOINT),
            listOf("nothing wrong", place, true, { save() }, true, null),
        )
        assertEquals(14, rows.size)
        for (row in rows) {
            val name = row[0] as String
            @Suppress("UNCHECKED_CAST") val saved = row[3] as (() -> Unit)?
            File(keep, "cloud-secrets.bin").delete()
            saved?.invoke()
            allowed = row[2] as Boolean
            loads.clear()
            opened.clear()
            val made = repository({ row[1] as Destination? }, doors(row[4] as Boolean)).reader(scope()) { Link.UNMETERED }
            assertEquals(name, row[5], why(made))
            assertEquals("$name: a door is asked for only once nothing saved is in the way", if (row[5] == null || row[0] == "no door to that place") 1 else 0, opened.size)
            if (saved == null) {
                assertTrue(loads.isEmpty())
            } else if (made is Repository.Reader.Cannot) {
                assertWiped(name)
            } else {
                val (master, code) = loads.single()
                assertTrue("$name: the session holds its own copy of the master key", master.all { it == 0.toByte() })
                assertTrue("$name: its code is in use", !codeWiped(code))
                ready(made).reader.close()
                assertWiped("$name, closed")
            }
        }
    }

    @Test
    fun aThrowFromTheHostOrTheFilesLeavesNothingItLoadedAndNoDoorOpen() {
        save()
        // The consent is a host's port: whatever it throws, the secrets loaded before it go.
        val throwing = BucketConsent { _, _ -> throw IllegalStateException("a host's consent failed") }
        assertTrue(runCatching { repository(consent = throwing).reader(scope()) { Link.UNMETERED } }.exceptionOrNull() is IllegalStateException)
        assertWiped("a consent that throws")
        loads.clear()
        // So are the doors.
        val failing = BucketDoors { _, _ -> throw IllegalStateException("a host's doors failed") }
        assertTrue(runCatching { repository(doors = failing).reader(scope()) { Link.UNMETERED } }.exceptionOrNull() is IllegalStateException)
        assertWiped("doors that throw")
        loads.clear()
        // A state file that cannot be read once the keys are made and the first door is open: the code goes and the door is cancelled.
        val state = File(keep, "cloud-state.json").apply { writeText("{}") }
        assertTrue(state.setReadable(false))
        try {
            assertTrue(runCatching { repository().reader(scope()) { Link.UNMETERED } }.exceptionOrNull() is IOException)
        } finally {
            state.setReadable(true)
        }
        assertWiped("a state file that cannot be read")
        assertEquals(1, opened.size)
        assertTrue("the door opened for the session is cancelled", checkNotNull(opened.single()).cancelled)
        // A scope with no Job could never close the session: refused before anything is loaded.
        loads.clear()
        assertTrue(runCatching { repository().reader(object : CoroutineScope { override val coroutineContext = Dispatchers.IO }) { Link.UNMETERED } }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(loads.isEmpty())
    }

    @Test
    fun eachClientOfTheSessionHasADoorOfItsOwnTheInteractiveTriesAndTheHostsLog() {
        save()
        val log = RecordingLog()
        val made = ready(repository(log = log).reader(scope()) { Link.UNMETERED })
        assertEquals("the session's own client, made with it", 1, opened.size)
        val video = made.reader.newReads()
        assertEquals("a client for a video", 2, opened.size)
        rig.server.inject(10, FakeS3Server.Fault.Status(500)) { it.method == "GET" && it.key == rig.prefix + "x" }
        assertTrue(runCatching { video.get("x", 100) }.isFailure)
        assertEquals("a screen's request is tried twice, not a run's five times", CloudReader.INTERACTIVE_TRIES, rig.server.requests("GET", rig.prefix + "x").size)
        assertTrue("the host's log: ${log.lines}", log.lines.any { it.startsWith("exec: GET failed for good, status=500, tries=2") })
        rig.server.inject(10, FakeS3Server.Fault.Status(500)) { it.method == "PUT" && it.key == rig.prefix + "s/m" }
        assertTrue(runCatching { made.share.writer.put("s/m", byteArrayOf(1)) }.isFailure)
        assertEquals("a link's manifest has a client of its own", 3, opened.size)
        assertEquals(CloudReader.INTERACTIVE_TRIES, rig.server.requests("PUT", rig.prefix + "s/m").size)
        assertEquals(3, opened.toSet().size)
        for (i in 0 until 3) for (j in i + 1 until 3) assertNotSame(opened[i], opened[j])
        // The writer's client ends with the session.
        made.reader.close()
        val before = rig.server.requests.size
        assertTrue(runCatching { made.share.writer.put("s/n", byteArrayOf(1)) }.isFailure)
        assertEquals("nothing is sent once the session is closed", before, rig.server.requests.size)
    }

    @Test
    fun theSessionIsForItsKeyAndPlaceReadsWhatTheLastCheckFoundMissingAndClosesWithItsScope() {
        save()
        val stamp = CloudKeys(rig.master.copyOf()).stamp(place.targetId)
        File(keep, "cloud-state.json").writeText("""{"stamp":"$stamp","lost":["a1","b2"]}""")
        val scope = scope()
        val made = ready(repository().reader(scope) { Link.METERED })
        assertEquals(stamp, made.reader.stamp)
        assertEquals(place.targetId, made.reader.targetId)
        assertEquals(setOf("a1", "b2"), made.reader.lostIds)
        assertEquals("the host's network rule", Link.METERED, made.reader.link())
        val signing = made.share.signing
        assertEquals(listOf(place.host, place.bucket, place.prefix, place.region, rig.server.credentials.keyId), listOf(signing.host, signing.bucket, signing.prefix, signing.region, signing.credentials.keyId))
        scope.cancel()
        awaitWiped(loads.single().second)
        assertTrue(made.reader.closed)
        // A state file of another key or place is not this session's.
        File(keep, "cloud-state.json").writeText("""{"stamp":"another","lost":["a1"]}""")
        assertEquals(emptySet<String>(), ready(repository().reader(scope()) { Link.UNMETERED }).reader.lostIds)
    }
}
