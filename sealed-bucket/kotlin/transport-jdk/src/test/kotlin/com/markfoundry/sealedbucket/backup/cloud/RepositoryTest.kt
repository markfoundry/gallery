package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupControl
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.KeyedTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.sealedbucket.net.BucketCall
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketDoor
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.net.NetError
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A run's target made from what a destination keeps on the device, against a bucket that checks every signature: the reasons, the keys, the doors. */
class RepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val keep by lazy { tmp.newFolder() }
    private val wrap = FakeDeviceWrap()
    private val phone = MemoryPhone()
    private val loads = ArrayList<Pair<ByteArray, CloudCode>>()
    @Volatile private var allowed = true
    private val consent = BucketConsent { _, _ -> allowed }
    private val place by lazy { Destination("127.0.0.1", rig.server.bucket, rig.prefix, rig.server.region) }
    private val parts = BackupParts(ThumbnailMaker { byteArrayOf(1, 2, 3, 4, 5) }, { false }, { Link.UNMETERED })

    /** Every door the host was asked for, in order, and what it gave (null: none). */
    private val opened = CopyOnWriteArrayList<BucketDoor?>()

    @After
    fun stop() = rig.close()

    /** As the app's: a new gateway with a transport of its own for each client, asking the host's consent before every request. */
    private fun doors(reachable: Boolean = true) = BucketDoors { to, access ->
        val door = if (reachable) BucketGateway(LoopbackNet.bucketPolicy(to.host, to.bucket, rig.server.port), LoopbackNet.transport(), consent, access, to.region) else null
        door.also { opened += it }
    }

    /** A door that keeps whether it was cancelled; its first [drops] requests break off as a dropped connection would. */
    private class Watched(private val door: BucketDoor, drops: Int) : BucketDoor by door {
        private val left = AtomicInteger(drops)
        @Volatile var cancelled = false

        override fun send(call: BucketCall): HttpResponse {
            if (left.getAndUpdate { maxOf(0, it - 1) } > 0) throw NetError.Unreachable(IOException("dropped"))
            return door.send(call)
        }

        override fun cancel() {
            cancelled = true
            door.cancel()
        }
    }

    /** Every door [watchedDoors] gave, in order. */
    private val watched = CopyOnWriteArrayList<Watched>()

    /** As [doors], each door [Watched] (its first [drops] requests dropped); the [failAt]th asked for (from 1) throws, or is none when [none]. */
    private fun watchedDoors(drops: Int = 0, failAt: Int = 0, none: Boolean = false): BucketDoors {
        val inner = doors()
        val asked = AtomicInteger()
        return BucketDoors { to, access ->
            val n = asked.incrementAndGet()
            when {
                n == failAt && none -> null
                n == failAt -> throw IllegalStateException("the host's doors")
                else -> inner.open(to, access)?.let { Watched(it, drops).also(watched::add) }
            }
        }
    }

    private fun repository(destination: () -> Destination? = { place }, doors: BucketDoors = doors()) =
        CoreKit.watchedRepository(Host(keep, tmp.newFolder(), wrap, doors, consent), destination, loads)

    private fun save(targetId: String = place.targetId, master: ByteArray = rig.master) {
        val access = rig.server.credentials
        CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save(access.keyId, access.secret, rig.code, master, targetId)
    }

    private fun engine(target: KeyedTarget, ledger: BackupLedger = MemoryLedger()) = BackupEngine(target, ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC"))

    private fun ready(made: Repository.Target): KeyedTarget = (made as Repository.Target.Ready).target

    private fun why(made: Repository.Target): CloudWhy? = (made as? Repository.Target.Cannot)?.why

    private fun twin(id: Long, of: BackupSource) = phone.add(id, name = "copy_$id.jpg", path = "Download/", size = of.sizeBytes.toInt()).also { phone.put(id, phone.content(of.mediaId)) }

    private fun assertWiped(what: String) {
        assertTrue("$what: something was loaded", loads.isNotEmpty())
        for ((master, code) in loads) {
            assertTrue("$what: the master key", master.all { it == 0.toByte() })
            assertTrue("$what: the code", CoreKit.codeBytes(code).all { it == 0.toByte() })
        }
    }

    private class Row(val name: String, val to: Destination?, val consent: Boolean, val saved: (() -> Unit)?, val reachable: Boolean, val run: CloudWhy?, val check: CloudWhy?)

    @Test
    fun eachReasonComesInTheSavedOrderAndNothingItLoadedOutlivesIt() {
        val clash = place.copy(prefix = "o/")
        val elsewhere = { save(targetId = "cloud:s3.example.com/b/") }
        val zeros = { save(master = ByteArray(32)) }
        // Each reason with every later fault too, one row for each way the secrets can be unusable: the first reason named is the one said.
        val faults = listOf("no secrets" to null, "secrets of another place" to elsewhere, "a master key of zeros" to zeros)
        val rows = faults.flatMap { (fault, saved) ->
            listOf(
                Row("no destination, $fault", null, false, saved, false, CloudWhy.WRONG_ENDPOINT, CloudWhy.WRONG_ENDPOINT),
                Row("no consent, $fault", clash, false, saved, false, CloudWhy.NOT_ALLOWED, CloudWhy.NOT_ALLOWED),
                Row("a folder with one of the backup's own names, $fault", clash, true, saved, false, CloudWhy.BAD_FOLDER, CloudWhy.BAD_FOLDER),
                Row("$fault, and no door either", place, true, saved, false, CloudWhy.NO_SECRETS, CloudWhy.NO_SECRETS),
            )
        } + listOf(
            Row("no door to that place", place, true, { save() }, false, CloudWhy.WRONG_ENDPOINT, null),
            Row("nothing wrong", place, true, { save() }, true, null, null),
        )
        assertEquals(14, rows.size)
        for (row in rows) {
            File(keep, "cloud-secrets.bin").delete()
            row.saved?.invoke()
            allowed = row.consent
            loads.clear()
            opened.clear()
            val repository = repository({ row.to }, doors(row.reachable))
            assertEquals(row.name, row.check, repository.cannotStart())
            assertTrue("${row.name}: the check asks for no door", opened.isEmpty())
            val made = repository.backupTarget(parts, BackupOptions(skipDuplicates = false)) { false }
            assertEquals(row.name, row.run, why(made))
            if (made is Repository.Target.Ready) made.target.release()
            if (row.saved == null) assertTrue(loads.isEmpty()) else assertWiped(row.name)
            assertEquals("${row.name}: doors are asked for (the run's and the list's) only once nothing saved is in the way", if (row.check != null) 0 else if (row.reachable) 2 else 1, opened.size)
        }
    }

    @Test
    fun aThrowOnceTheSecretsAreLoadedWipesThemAndCancelsEveryDoorAlreadyOpen() {
        save()
        val state = File(keep, "cloud-state.json")
        val throws = BucketConsent { _, _ -> throw IllegalStateException("the host's consent") }
        // The list is on, so a run that is made opens two doors: [open] is how many were given before the throw.
        class Case(val name: String, val consent: BucketConsent, val doors: BucketDoors, val open: Int, val unreadableState: Boolean = false)
        val cases = listOf(
            Case("the host's consent throws", throws, watchedDoors(), 0),
            Case("the host's doors throw for the run's client", consent, watchedDoors(failAt = 1), 0),
            Case("the host's doors throw for the list's client", consent, watchedDoors(failAt = 2), 1),
            Case("the host's doors give none for the list's client", consent, watchedDoors(failAt = 2, none = true), 1),
            Case("the run's state cannot be read once the list's session is open", consent, watchedDoors(), 2, unreadableState = true),
        )
        for (c in cases) {
            loads.clear()
            watched.clear()
            if (c.unreadableState) {
                state.writeText("{}")
                assertTrue(state.setReadable(false))
            }
            val made = try {
                runCatching { CoreKit.watchedRepository(Host(keep, tmp.newFolder(), wrap, c.doors, c.consent), { place }, loads).backupTarget(parts) { false } }
            } finally {
                state.setReadable(true)
                state.delete()
            }
            assertTrue("${c.name}: the throw is the caller's", made.isFailure)
            assertWiped(c.name)
            assertEquals(c.name, c.open, watched.size)
            assertTrue("${c.name}: every door it opened is cancelled", watched.all { it.cancelled })
        }
    }

    @Test
    fun aRunHoldsNoLoadedKeyAndItsCodeGoesWithTheTargetAfterAStopToo() {
        save()
        val made = ready(repository().backupTarget(parts) { false })
        val (master, code) = loads.single()
        assertTrue("the run's keys hold their own copy of the master key", master.all { it == 0.toByte() })
        assertTrue("the code is in use", CoreKit.codeBytes(code).any { it != 0.toByte() })
        assertEquals(BackupEnd.Complete, engine(made).run(listOf(phone.add(1))).end)
        made.release()
        assertWiped("a run that ended")
        loads.clear()
        val stopped = AtomicBoolean(false)
        val again = ready(repository().backupTarget(parts) { stopped.get() })
        rig.server.onRequest = { stopped.set(true) }
        assertEquals(BackupEnd.Stopped, engine(again).run(listOf(phone.add(2)), BackupControl(stop = { stopped.get() })).end)
        again.release()
        assertWiped("a stopped run")
    }

    @Test
    fun skipDuplicatesOnLooksForCopiesInTheListReadOverADoorOfItsOwnAndOffLooksForNone() {
        save()
        val a = phone.add(1, size = 2500)
        val first = ready(repository().backupTarget(parts) { false })
        assertEquals("the run's client and the list's", 2, opened.size)
        assertNotSame(opened[0], opened[1])
        // The list is read and its session closed (its door cancelled) before the uploads: the run's own door still answers.
        assertEquals(BackupEnd.Complete, engine(first).run(listOf(a)).end)
        first.release()
        opened.clear()
        val on = ready(repository().backupTarget(parts) { false })
        assertEquals("a twin of what the bucket holds is not uploaded again", 1, engine(on).run(listOf(twin(2, a))).duplicates)
        on.release()
        opened.clear()
        val off = ready(repository().backupTarget(parts, BackupOptions(skipDuplicates = false)) { false })
        assertEquals("off: the list is still read for what was deleted from the backup, over its own door", 2, opened.size)
        assertEquals("off: every file is uploaded", 0, engine(off).run(listOf(twin(3, a))).duplicates)
        off.release()
        assertEquals(2, opened.size)
    }

    @Test
    fun twoRunsOfOneRepositoryHaveDoorsOfTheirOwnSoCancellingOneLeavesTheOtherAnswering() {
        save()
        val repository = repository()
        val one = ready(repository.backupTarget(parts, BackupOptions(skipDuplicates = false)) { false })
        val two = ready(repository.backupTarget(parts, BackupOptions(skipDuplicates = false)) { false })
        // Each run has its own client and its own session for the list (read for what was deleted, whatever the switch says).
        assertEquals(4, opened.size)
        assertNotSame(opened[0], opened[2])
        checkNotNull(opened[0]).cancel()
        assertEquals(BackupEnd.Complete, engine(two).run(listOf(phone.add(1))).end)
        assertNotEquals("the cancelled one is done with", BackupEnd.Complete, engine(one).run(listOf(phone.add(2))).end)
        one.release()
        two.release()
        assertEquals(2, loads.size)
        assertWiped("a cancelled run and the one beside it")
    }

    @Test
    fun theHostsLogIsTheOneEveryPieceOfARunWritesTo() {
        save()
        val log = RecordingLog()
        fun made(link: Link) = ready(Repository(Host(keep, tmp.newFolder(), wrap, doors(), consent, log)) { place }.backupTarget(BackupParts(parts.thumbnails, parts.isPrivate) { link }) { false })
        // An object under o/ that the format never names (the target's check counts it) and a thumbnail the bucket refuses for good (the run's client says so).
        rig.server.objects[rig.prefix + "o/stray"] = FakeS3Server.Stored(ByteArray(1), emptyMap())
        rig.server.inject(fault = FakeS3Server.Fault.Status(400, "InvalidRequest")) { it.method == "PUT" && it.key.startsWith(rig.prefix + "t/") }
        val run = made(Link.UNMETERED)
        engine(run).run(listOf(phone.add(1)))
        run.release()
        // On mobile data the list is not read for copies (it is, for what was deleted from the backup).
        val later = made(Link.METERED)
        engine(later).run(listOf(phone.add(2)))
        later.release()
        val from = mapOf(
            "reconcile: " to "the target", "exec: PUT failed for good" to "its client", "check: " to "the list's session", "visit: " to "the list's index",
            "prepare: " to "the list's saved segments", "read: no list now" to "the list",
        )
        for ((start, who) in from) assertTrue("$who: ${log.lines}", log.lines.any { it.startsWith(start) })
    }

    @Test
    fun aRunUploadsThreeFilesAtOnceUnlessItIsGivenAnotherNumberAndNeverMoreThanFour() {
        save()
        fun atOnce(made: Repository.Target) = ready(made).let { target -> target.uploadsAtOnce.also { target.release() } }
        assertEquals("the default (docs/CLOUD_BACKUP.md 13.11)", 3, atOnce(repository().backupTarget(parts) { false }))
        // 2 is neither the default nor the target's own (1), so the number reaches the target only if it is passed on.
        assertEquals("the number given", 2, atOnce(repository().backupTarget(parts, BackupOptions(uploads = 2, skipDuplicates = false)) { false }))
        assertEquals("four at most", 4, atOnce(repository().backupTarget(parts, BackupOptions(uploads = 9, skipDuplicates = false)) { false }))
        assertEquals("one at least", 1, atOnce(repository().backupTarget(parts, BackupOptions(uploads = 0, skipDuplicates = false)) { false }))
    }

    @Test
    fun aRunsClientTriesARequestFiveTimesAndTheListsTwice() {
        save()
        val log = RecordingLog()
        // Every door's first request breaks off: each client logs its number of tries ("retry 1 of 5", docs/CLOUD_BACKUP.md 13.15).
        fun triesSaid(options: BackupOptions, id: Long): Set<String> {
            log.lines.clear()
            val target = ready(Repository(Host(keep, tmp.newFolder(), wrap, watchedDoors(drops = 1), consent, log)) { place }.backupTarget(parts, options) { false })
            assertEquals(BackupEnd.Complete, engine(target).run(listOf(phone.add(id))).end)
            target.release()
            return log.lines.mapNotNull { Regex("""retry 1 of (\d+),""").find(it)?.groupValues?.get(1) }.toSet()
        }
        // A first run's own check of the index says what was deleted, so the list's session sends nothing.
        assertEquals("the run's client alone", setOf("5"), triesSaid(BackupOptions(skipDuplicates = false), 1))
        assertEquals("and the list's", setOf("5", "2"), triesSaid(BackupOptions(), 2))
    }

    @Test
    fun theConsentIsReadAtEachCallAndBeforeEveryRequestSoWithdrawingItMidRunStopsTheNextOne() {
        save()
        val repository = repository()
        allowed = false
        assertEquals(CloudWhy.NOT_ALLOWED, repository.cannotStart())
        assertEquals(CloudWhy.NOT_ALLOWED, why(repository.backupTarget(parts) { false }))
        assertTrue("no door without the consent", opened.isEmpty())
        allowed = true
        assertNull(repository.cannotStart())
        val target = ready(repository.backupTarget(parts, BackupOptions(uploads = 1, skipDuplicates = false)) { false })
        val at = AtomicInteger(-1)
        rig.server.onRequest = { if (it.method == "PUT" && at.compareAndSet(-1, rig.server.requests.size)) allowed = false }
        val end = engine(target).run(listOf(phone.add(1), phone.add(2), phone.add(3))).end
        target.release()
        assertEquals(BackupEnd.Cloud(CloudWhy.NOT_ALLOWED), end)
        assertTrue(at.get() > 0)
        assertEquals("nothing was sent once the consent was withdrawn", at.get(), rig.server.requests.size)
    }
}
