package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.backup.BackupFinishCodec
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.cloud.BucketDoors
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudIndex
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudSeal
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.JcaKit
import com.markfoundry.sealedbucket.backup.cloud.LibraryHost
import com.markfoundry.sealedbucket.backup.cloud.Repository
import com.markfoundry.sealedbucket.backup.cloud.SecretWrap
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryIndex
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryOpen
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import com.markfoundry.sealedbucket.backup.cloud.restore.FakeRestorePhone
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreJob
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.BucketPolicy
import com.markfoundry.sealedbucket.net.BucketRequest
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.net.NetError
import com.markfoundry.sealedbucket.ffi.BackupControlPort
import com.markfoundry.sealedbucket.ffi.BackupEnd
import com.markfoundry.sealedbucket.ffi.BackupProgress
import com.markfoundry.sealedbucket.ffi.BackupSource
import com.markfoundry.sealedbucket.ffi.Cancel
import com.markfoundry.sealedbucket.ffi.EngineRepository
import com.markfoundry.sealedbucket.ffi.FileStat
import com.markfoundry.sealedbucket.ffi.PauseKind
import com.markfoundry.sealedbucket.ffi.RunNotesPort
import com.markfoundry.sealedbucket.ffi.SetupCreated
import com.markfoundry.sealedbucket.ffi.SetupHeld
import com.markfoundry.sealedbucket.ffi.SetupOpened
import com.markfoundry.sealedbucket.ffi.SetupProbe
import com.markfoundry.sealedbucket.ffi.SourceReaderPort
import com.markfoundry.sealedbucket.ffi.ThumbnailMakerPort
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.markfoundry.sealedbucket.ffi.CloudWhy as EngineWhy

/**
 * The Rust engine driven from Kotlin through the real library (JNA and the host build of libgcb_ffi), over the package's own ports
 * ([EngineHost]: folders, device key, consent, clock, randomness, log, the transport, the ledger): it sets up a new backup in an empty
 * folder of a [FakeS3Server] and backs one file up. Then the Kotlin package and the JCA reader, not the Rust code that wrote them, read
 * what it wrote: the marker, the key object, the stamp, the index entry and the original's bytes. Every request is checked by the server's
 * own SigV4 (signed by the engine for the destination's name, sent to the server on this machine with that name as its Host).
 */
class EngineRoundtripTest {
    /** Refuses a request signed further than 15 minutes from now, as S3 does. */
    private val server = FakeS3Server().apply { maxSkewMs = 15 * 60_000L }
    private val dir: File = Files.createTempDirectory("engine-roundtrip").toFile()
    private val to = Destination(HOST, server.bucket, PREFIX, server.region)
    private val targetId = "cloud:$HOST/${server.bucket}/$PREFIX"
    /** The setup form's consent: for exactly the host and bucket typed in it. */
    private val form = BucketConsent { host, bucket -> host == HOST && bucket == server.bucket }
    /** The header names the engine handed the transport, in lower case. */
    private val sentNames: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    @After
    fun close() {
        server.close()
        dir.deleteRecursively()
    }

    @Test
    fun theEngineSetsUpAndBacksUpThroughTheKotlinPortsAndKotlinReadsWhatItWrote() {
        val engine = engine()
        assertEquals(EngineWhy.NO_SECRETS, engine.cannotStart())
        assertEquals("the place the host's port names at this call", to.engine(), engine.destination())

        val attempt = checkNotNull(EngineHost.setup(engine, form).attempt(to.engine(), server.credentials.keyId, server.credentials.secret)) { "a door to the bucket" }
        assertEquals(SetupProbe.New, attempt.probe())
        val keys = attempt.newKeys()
        assertEquals(SetupCreated.Done, attempt.create(keys))
        attempt.keep(keys)
        val code = (CloudCode.parse(keys.codeText()) as CloudCode.Parsed.Ok).code
        keys.discard()
        assertNull("set up: a run can start", engine.cannotStart())

        // Kotlin reads the setup Rust wrote: the marker byte for byte, the key object with the code, the stamp of this place.
        assertArrayEquals(CloudRepo.repoJson(code), server.objects.getValue(PREFIX + "repo.json").bytes)
        val master = CloudRepo.unwrapMaster(code, server.objects.getValue(PREFIX + "k").bytes)
        val kotlinKeys = CloudKeys(master)
        assertEquals(kotlinKeys.stamp(targetId), engine.stamp())
        // The keys file Rust kept is the one the Kotlin package opens (what a rollback to it reads): a run can start, with the same stamp.
        val kotlin = Repository(host()) { to }
        assertNull(kotlin.cannotStart())
        assertEquals(engine.stamp(), kotlin.stamp())

        // One run of one file, the run's ledger the package's port over the app's kind of ledger.
        val photo = ByteArray(300_000) { (it * 31 + 7).toByte() }
        val source = BackupSource("DCIM/Camera/a.jpg", "a.jpg", "DCIM/Camera/", photo.size.toLong(), 1_700_000_000_000, 1_700_000_000_000, "image/jpeg", 4000, 3000, "content://media/1", 1, false)
        val ledger = MemoryLedger()
        val guard = checkNotNull(engine.tryEnterRun())
        assertNull("a run of the host's own is inside the flag: the backup does nothing", backUp(engine, ledger, source, photo))
        guard.leave()
        val result = checkNotNull(backUp(engine, ledger, source, photo))
        assertEquals(BackupEnd.Complete, result.end)
        assertEquals(1, result.copied)
        assertEquals(setOf("DCIM/Camera/a.jpg"), ledger.records(targetId).keys)
        val recorded = ledger.records(targetId).getValue("DCIM/Camera/a.jpg").atMs
        assertTrue("the run's times are the wall clock's, in ms", Math.abs(recorded - System.currentTimeMillis()) < 10 * 60_000L)
        val finish = checkNotNull(ledger.lastFinish(targetId)) { "the run's finish, saved through the port as the app's own" }
        assertEquals(1, finish.result.copied)
        assertNotNull(BackupFinishCodec.decode(BackupFinishCodec.encode(finish), targetId))

        // Kotlin reads the run: the index entry by Kotlin's id, the original opened by the JCA reader.
        val id = kotlinKeys.id(source.key, source.sizeBytes, source.modifiedMs)
        val idHex = CloudKeys.hex(id)
        val entries = server.objects.keys.filter { it.startsWith(PREFIX + "x/") }.flatMap { name ->
            val segment = checkNotNull(CloudIndex.segmentId(name.removePrefix(PREFIX + "x/")))
            checkNotNull(CloudEntry.parseSegment(CloudSeal.open(master, CloudFormat.KIND_INDEX, segment, server.objects.getValue(name).bytes))).entries
        }
        assertEquals(listOf(idHex), entries.map { it.id })
        assertArrayEquals(photo, openOriginal(master, id, server.objects.getValue(PREFIX + "o/" + idHex).bytes))
        // The row the engine wrote through the port keeps what Kotlin's own upload keeps: the hash of the plain bytes it sealed and the
        // bucket's tag of the object it stored (the quick check of Free up space reads both).
        val row = ledger.records(targetId).getValue(source.key)
        fun hexOf(algorithm: String, bytes: ByteArray) = CloudKeys.hex(MessageDigest.getInstance(algorithm).digest(bytes))
        assertEquals(hexOf("SHA-256", photo), row.sha256)
        assertEquals(hexOf("MD5", server.objects.getValue(PREFIX + "o/" + idHex).bytes), row.copyTag)

        // Kotlin's restore of the Rust-written run, over the Kotlin gateway: its session checks the bucket's own list and the phone gets the bytes.
        val phone = FakeRestorePhone()
        val job = Repository(kotlinHost()) { to }.restore(LibraryHost({ Link.UNMETERED }, { phone }, MemoryLedger(), { "" }))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // A second id the list does not name: missing, so the list Rust wrote is what Kotlin read.
            assertTrue(job.begin(listOf(idHex to photo.size.toLong(), "f".repeat(64) to 10L), allowMetered = false) { phone })
            val restored = (job.run(scope, { null }) as RestoreJob.Run.Ended).state
            assertEquals(RestoreStatus.DONE, restored.status)
            assertEquals(1, restored.restored)
            assertEquals(mapOf(RestoreWhy.MISSING to 1), restored.failed)
            assertArrayEquals(photo, phone.publishes.single())

            // Kotlin's library list of the Rust-written run: a visit's index over the Kotlin package's own session.
            val parts = Repository(kotlinHost()) { to }.libraryParts(LibraryHost({ Link.UNMETERED }, { phone }, MemoryLedger(), { "" }))
            val index = parts.index((parts.open(scope) as LibraryOpen.Ready).reader)
            val visit = runBlocking { index.visit(allowMetered = false) }
            assertTrue("$visit", visit is LibraryIndex.Visit.Done)
            val listed = checkNotNull(runBlocking { index.entry(idHex) }) { "the list names the file Rust backed up" }
            assertEquals(listOf("a.jpg", "DCIM/Camera/", "image/jpeg"), listOf(listed.name, listed.folder, listed.mime))
            assertEquals(photo.size.toLong(), listed.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(photo).joinToString("") { "%02x".format(it) }, listed.sha256)
            assertNull("and no other", runBlocking { index.entry("f".repeat(64)) })
        } finally {
            scope.cancel()
        }

        assertTrue("every request signed as S3 checks it", server.requests.isNotEmpty() && server.requests.all { it.signatureOk })
        assertTrue("every request named the destination as its Host", server.requests.all { it.headers["host"] == HOST })
        assertTrue("the setup's keys are kept on this device", File(dir, "keep").walkTopDown().any { it.isFile })
        // JdkTransport sets each header it is handed and the JDK drops restricted ones (Host, Content-Length, Connection...) without a word:
        // the engine hands over only the names the Kotlin gateway hands it today.
        val kotlinAdds = setOf("x-amz-date", "x-amz-content-sha256", "authorization", "user-agent")
        assertTrue("$sentNames", sentNames.containsAll(kotlinAdds) && sentNames.all { it in kotlinAdds || BucketGateway.allowed(it) })
    }

    @Test
    fun theEngineOverTheAppsOwnJdkTransportSetsUpAndBacksUpWithEveryRequestSignedAsS3ChecksIt() {
        // The phone's transport, the JDK's HttpURLConnection, sent to this machine (plain http to its port); the server checks each
        // signature for the destination's name, so a header the JDK dropped, added or changed is a refused request.
        server.signedHost = HOST
        val engine = engine(transports = { Rewriting(server.port) })
        val attempt = checkNotNull(EngineHost.setup(engine, form).attempt(to.engine(), server.credentials.keyId, server.credentials.secret))
        assertEquals(SetupProbe.New, attempt.probe())
        val keys = attempt.newKeys()
        assertEquals(SetupCreated.Done, attempt.create(keys))
        attempt.keep(keys)
        keys.discard()
        val photo = ByteArray(300_000) { (it * 17 + 3).toByte() }
        val source = BackupSource("DCIM/Camera/c.jpg", "c.jpg", "DCIM/Camera/", photo.size.toLong(), 1_700_000_000_000, 1_700_000_000_000, "image/jpeg", 40, 30, "content://media/3", 3, false)
        val ledger = MemoryLedger()
        val result = checkNotNull(backUp(engine, ledger, source, photo))
        assertEquals(BackupEnd.Complete, result.end)
        assertEquals(1, result.copied)
        assertTrue("writes and reads both went", server.requests.any { it.method == "PUT" } && server.requests.any { it.method == "GET" })
        assertTrue("every request signed as S3 checks it: ${server.requests.filter { !it.signatureOk }}", server.requests.isNotEmpty() && server.requests.all { it.signatureOk })
    }

    @Test
    fun aBackupThatIsThereOpensWithItsCodeOnAnotherDeviceAndOneLeftWithoutItsMarkerIsFinished() {
        val first = engine()
        val made = checkNotNull(EngineHost.setup(first, form).attempt(to.engine(), server.credentials.keyId, server.credentials.secret))
        val keys = made.newKeys()
        assertEquals(SetupCreated.Done, made.create(keys))
        made.keep(keys)
        val code = keys.codeText()
        keys.discard()
        val marker = server.objects.getValue(PREFIX + "repo.json").bytes

        // Another device: its own folders, the same bucket.
        val other = EngineHost.repository(Host(File(dir, "keep2"), File(dir, "cache2"), XorWrap, BucketDoors { _, _ -> null }, BucketConsent { _, _ -> true }, CoreLog.None), { Loopback(server.port, sentNames) }) { to }
        val attempt = checkNotNull(EngineHost.setup(other, form).attempt(to.engine(), server.credentials.keyId, server.credentials.secret))
        assertTrue("${attempt.probe()}", attempt.probe() is SetupProbe.Existing)
        assertEquals(SetupOpened.NotACode, attempt.open("not a code"))
        val wrong = CloudCode.generate().text
        assertEquals(SetupOpened.WrongCode, attempt.open(wrong))
        val opened = attempt.open(code.lowercase().replace("-", " ")) as SetupOpened.Ok
        assertEquals("nothing kept on this device yet", SetupHeld.NONE, attempt.heldBefore(opened.keys))
        attempt.keep(opened.keys)
        assertNull(other.cannotStart())
        assertEquals("the same key at the same place", first.stamp(), other.stamp())

        // The first device's own records are the same key's at this place.
        val again = checkNotNull(EngineHost.setup(first, form).attempt(to.engine(), server.credentials.keyId, server.credentials.secret))
        assertEquals(SetupHeld.SAME_KEY_SAME_PLACE, again.heldBefore((again.open(code) as SetupOpened.Ok).keys))

        // A key object without its marker (a setup killed between the two writes): the code finishes it with the same marker.
        server.objects.remove(PREFIX + "repo.json")
        val partial = checkNotNull(EngineHost.setup(other, form).attempt(to.engine(), server.credentials.keyId, server.credentials.secret))
        assertEquals(SetupProbe.Partial, partial.probe())
        assertEquals(SetupCreated.Done, partial.writeMarker((partial.open(code) as SetupOpened.Ok).keys))
        assertArrayEquals(marker, server.objects.getValue(PREFIX + "repo.json").bytes)
    }

    @Test
    fun afterARunTheEngineSaysWhetherTheListNamesWhatItSent() {
        // The bucket refuses the run's segment (a 400 is not tried again): the file is in the bucket, its entry only in this device's journal.
        var refusing = false
        val engine = engine(transports = { Refusing(Loopback(server.port, sentNames)) { refusing && it.method == "PUT" && "/${PREFIX}x/" in it.url } })
        assertTrue("no run yet: nothing was sent that a list could miss", engine.listed())
        val attempt = checkNotNull(EngineHost.setup(engine, form).attempt(to.engine(), server.credentials.keyId, server.credentials.secret))
        val keys = attempt.newKeys()
        assertEquals(SetupCreated.Done, attempt.create(keys))
        attempt.keep(keys)
        keys.discard()
        val photo = ByteArray(2_000) { (it * 7).toByte() }
        val source = BackupSource("DCIM/d.jpg", "d.jpg", "DCIM/", photo.size.toLong(), 1_700_000_000_000, 1_700_000_000_000, "image/jpeg", 10, 10, "content://media/4", 4, false)
        refusing = true
        val result = checkNotNull(backUp(engine, MemoryLedger(), source, photo))
        assertEquals("the run's ending does not say it", listOf(BackupEnd.Complete, 1), listOf(result.end, result.copied))
        assertTrue(server.objects.keys.none { it.startsWith(PREFIX + "x/") })
        assertFalse("the file is in no list a restore reads", engine.listed())
        refusing = false
        // A run of the host's own is inside the flag: the bucket is not asked beside it.
        val guard = checkNotNull(engine.tryEnterRun())
        assertFalse(engine.listed())
        assertTrue(server.objects.keys.none { it.startsWith(PREFIX + "x/") })
        guard.leave()
        assertTrue("asked again once the bucket takes the segment: the question stores it", engine.listed())
        assertEquals(1, server.objects.keys.count { it.startsWith(PREFIX + "x/") })
        assertTrue("the flag is free after the question", com.markfoundry.sealedbucket.ffi.runIdle(0))
        // The host is done with the run: its target is put down, and no question reaches the bucket after that.
        engine.releaseRun()
        val before = server.requests.size
        assertTrue(engine.listed())
        assertEquals(before, server.requests.size)
    }

    @Test
    fun withdrawnConsentEndsTheRunBeforeAnyRequest() {
        var allowed = true
        val engine = engine(BucketConsent { _, _ -> allowed })
        val attempt = checkNotNull(EngineHost.setup(engine, form).attempt(to.engine(), server.credentials.keyId, server.credentials.secret))
        val keys = attempt.newKeys()
        assertEquals(SetupCreated.Done, attempt.create(keys))
        attempt.keep(keys)
        keys.discard()
        allowed = false
        val before = server.requests.size
        assertEquals(EngineWhy.NOT_ALLOWED, engine.cannotStart())
        val result = checkNotNull(backUp(engine, MemoryLedger(), null, ByteArray(0)))
        assertEquals(BackupEnd.Cloud(EngineWhy.NOT_ALLOWED), result.end)
        assertEquals("nothing sent once the consent is gone", before, server.requests.size)
    }

    @Test
    fun aSetupAsksTheFormsConsentNeverTheRepositorysSaved() {
        // Nothing is saved yet, so the saved consent allows nothing; the form allows its own place, and a setup reaches it.
        val engine = engine(BucketConsent { _, _ -> false })
        val attempt = checkNotNull(EngineHost.setup(engine, form).attempt(to.engine(), server.credentials.keyId, server.credentials.secret))
        assertEquals(SetupProbe.New, attempt.probe())
        attempt.cancel()
        // A saved consent that allows every place does not let a setup reach one its form did not name.
        val saved = engine(BucketConsent { _, _ -> true })
        val before = server.requests.size
        val elsewhere = BucketConsent { host, bucket -> host == HOST && bucket == "another-bucket" }
        val refused = checkNotNull(EngineHost.setup(saved, elsewhere).attempt(to.engine(), server.credentials.keyId, server.credentials.secret))
        assertTrue("${refused.probe()}", refused.probe() != SetupProbe.New)
        assertEquals("nothing sent to a place the form did not name", before, server.requests.size)
    }

    @Test
    fun aLedgerThatCannotBeReadEndsTheRunWithAnErrorAndTheNextRunGoes() {
        val engine = engine()
        val attempt = checkNotNull(EngineHost.setup(engine, form).attempt(to.engine(), server.credentials.keyId, server.credentials.secret))
        val keys = attempt.newKeys()
        assertEquals(SetupCreated.Done, attempt.create(keys))
        attempt.keep(keys)
        keys.discard()
        val photo = ByteArray(1_000) { it.toByte() }
        val source = BackupSource("DCIM/b.jpg", "b.jpg", "DCIM/", photo.size.toLong(), 1_700_000_000_000, 1_700_000_000_000, "image/jpeg", 10, 10, "content://media/2", 2, false)
        val unreadable = object : com.markfoundry.sealedbucket.backup.BackupLedger by MemoryLedger() {
            override fun records(target: String) = throw IllegalStateException("locked: $PRIVATE_PATH $PRIVATE_WORD")
        }
        val thrown = runCatching { backUp(engine, unreadable, source, photo) }.exceptionOrNull()
        assertTrue("the call ends with UniFFI's error, not a crash: $thrown", thrown is com.markfoundry.sealedbucket.ffi.InternalException)
        assertCarriesNothingPrivate(thrown)
        val gone = object : SourceReaderPort by reader(photo) {
            override fun stat(source: BackupSource): FileStat? = throw SecurityException("no access to $PRIVATE_PATH")
        }
        val statFailed = runCatching { backUp(engine, MemoryLedger(), source, photo, gone) }.exceptionOrNull()
        assertTrue("$statFailed", statFailed is com.markfoundry.sealedbucket.ffi.InternalException)
        assertCarriesNothingPrivate(statFailed)
        assertTrue("the unwinding left the process's run flag", com.markfoundry.sealedbucket.ffi.runIdle(0))
        // The rows of what was deleted from the backup are a read like the others: one that fails ends the run, never reads as "nothing deleted".
        val noRemoved = object : com.markfoundry.sealedbucket.backup.BackupLedger by MemoryLedger() {
            override fun removed(target: String) = throw IllegalStateException("locked: $PRIVATE_PATH $PRIVATE_WORD")
        }
        val removedFailed = runCatching { backUp(engine, noRemoved, source, photo) }.exceptionOrNull()
        assertTrue("$removedFailed", removedFailed is com.markfoundry.sealedbucket.ffi.InternalException)
        assertCarriesNothingPrivate(removedFailed)
        assertTrue(com.markfoundry.sealedbucket.ffi.runIdle(0))
        assertTrue("nothing of the file was sent by a run that could not read what was deleted", server.objects.keys.none { it.startsWith(PREFIX + "o/") })
        // A file deleted from the backup on purpose is left out of the run and counted, through the app's kind of ledger.
        val deleted = MemoryLedger()
        deleted.recordRemoved(targetId, com.markfoundry.sealedbucket.domain.BackupRemoved(source.key, source.sizeBytes, source.modifiedMs, "o/ab", 5))
        val left = checkNotNull(backUp(engine, deleted, source, photo))
        assertEquals(listOf(BackupEnd.Complete, 0, 1), listOf(left.end, left.copied, left.removed))
        assertTrue(server.objects.keys.none { it.startsWith(PREFIX + "o/") })
        val ledger = MemoryLedger()
        assertEquals(1, checkNotNull(backUp(engine, ledger, source, photo)).copied)
        assertEquals(setOf("DCIM/b.jpg"), ledger.records(targetId).keys)
    }

    @Test
    fun aLedgerWriteThatFailsWhileThePhoneHasRoomEndsTheRunWithATypedErrorAndTheNextRunGoes() {
        val engine = engine()
        val attempt = checkNotNull(EngineHost.setup(engine, form).attempt(to.engine(), server.credentials.keyId, server.credentials.secret))
        val keys = attempt.newKeys()
        assertEquals(SetupCreated.Done, attempt.create(keys))
        attempt.keep(keys)
        keys.discard()
        val photo = ByteArray(1_000) { (it * 3).toByte() }
        val source = BackupSource("DCIM/e.jpg", "e.jpg", "DCIM/", photo.size.toLong(), 1_700_000_000_000, 1_700_000_000_000, "image/jpeg", 10, 10, "content://media/5", 5, false)
        // The file's row cannot be written (a locked database, the phone not full): no ending of a run says that.
        val locked = object : com.markfoundry.sealedbucket.backup.BackupLedger by MemoryLedger() {
            override fun record(target: String, record: com.markfoundry.sealedbucket.domain.BackupRecord) = throw IllegalStateException("locked: $PRIVATE_PATH $PRIVATE_WORD")
        }
        val thrown = runCatching { backUp(engine, locked, source, photo) }.exceptionOrNull()
        assertTrue("a typed error, not a panic of the library: $thrown", thrown is com.markfoundry.sealedbucket.ffi.HostException.Failed)
        assertEquals("the ledger refused a write", (thrown as com.markfoundry.sealedbucket.ffi.HostException.Failed).what)
        assertCarriesNothingPrivate(thrown)
        assertTrue("the run left the process's run flag", com.markfoundry.sealedbucket.ffi.runIdle(0))
        // The target was put down before the call failed (the file's entry is in the list), and none is kept for the question.
        assertEquals(1, server.objects.keys.count { it.startsWith(PREFIX + "x/") })
        val before = server.requests.size
        assertTrue(engine.listed())
        assertEquals("no target is kept by a run that failed", before, server.requests.size)
        // The next run finds the file in the bucket and writes its row: nothing is sent twice.
        val ledger = MemoryLedger()
        val next = checkNotNull(backUp(engine, ledger, source, photo))
        assertEquals(listOf(BackupEnd.Complete, 1), listOf(next.end, next.copied + next.alreadyThere))
        assertEquals(1, server.objects.keys.count { it.startsWith(PREFIX + "o/") })
        assertEquals(setOf("DCIM/e.jpg"), ledger.records(targetId).keys)
    }

    /** What a throw in a port says must not come back across: not its text, not its stack (the generated code sends `stackTraceToString()`). */
    private fun assertCarriesNothingPrivate(thrown: Throwable?) {
        val text = thrown?.message.orEmpty()
        for (secret in listOf(PRIVATE_PATH, PRIVATE_WORD, "IllegalStateException", "EngineRoundtripTest")) assertTrue("$secret in: $text", secret !in text)
    }

    /** The same folders with the Kotlin package's doors (its own gateway signing for the destination's name), for Kotlin's reads of what Rust wrote. */
    private fun kotlinHost(): Host {
        val consent = BucketConsent { _, _ -> true }
        val doors = BucketDoors { to, access -> BucketPolicy.forDestination(to.host, to.bucket)?.let { BucketGateway(it, Loopback(server.port, mutableSetOf()), consent, access, to.region) } }
        return Host(File(dir, "keep"), File(dir, "cache-kotlin"), XorWrap, doors, consent, CoreLog.None)
    }

    private fun host(consent: BucketConsent = BucketConsent { _, _ -> true }) =
        Host(File(dir, "keep"), File(dir, "cache"), XorWrap, BucketDoors { _, _ -> null }, consent, CoreLog.None)

    private fun engine(consent: BucketConsent = BucketConsent { _, _ -> true }, transports: () -> BucketTransport = { Loopback(server.port, sentNames) }): EngineRepository =
        EngineHost.repository(host(consent), transports) { to }

    private fun reader(bytes: ByteArray) = object : SourceReaderPort {
        override fun read(source: BackupSource, offset: Long, len: Long): ByteArray =
            bytes.copyOfRange(offset.toInt().coerceAtMost(bytes.size), (offset + len).toInt().coerceAtMost(bytes.size))

        override fun stat(source: BackupSource) = FileStat(bytes.size.toLong(), source.modifiedMs, 1)
    }

    private fun backUp(
        engine: EngineRepository,
        ledger: com.markfoundry.sealedbucket.backup.BackupLedger,
        source: BackupSource?,
        bytes: ByteArray,
        reader: SourceReaderPort = reader(bytes),
    ) = engine.backUp(
        thumbnails = EngineHost.thumbnails(object : ThumbnailMakerPort {
            override fun thumbnail(source: BackupSource): ByteArray = byteArrayOf(1, 2, 3, 4)
        }),
        ledger = EngineHost.ledger(ledger, CoreLog.None),
        reader = EngineHost.reader(reader),
        sources = listOfNotNull(source),
        privateFolders = emptyList(),
        link = EngineHost.link { Link.UNMETERED },
        control = EngineHost.control(object : BackupControlPort {
            override fun stop() = false

            override fun hold() = false

            override fun between() = true

            override fun pausedFor(): PauseKind? = null

            override fun progress(progress: BackupProgress) = Unit

            override fun uploadsAllowed() = 4

            override fun urgentPause(): PauseKind? = null

            override fun bigUploadsAllowed() = 4

            override fun listRead(bytes: Long) = Unit
        }),
        notes = EngineHost.notes(object : RunNotesPort {
            override fun planned(files: Int, bytes: Long, uploads: Int) = Unit

            override fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int) = Unit

            override fun paused(kind: PauseKind?, held: Boolean) = Unit

            override fun uploadsLimit(allowed: Int, usual: Int) = Unit

            override fun fileEnded(mediaId: Long, sizeBytes: Long, seconds: Long, outcome: String) = Unit
        }),
        uploads = 1,
        skipDuplicates = true,
        cancel = Cancel(),
    )

    /** The original's bytes as the JCA reader opens them with [master], not the Rust code that sealed them. */
    private fun openOriginal(master: ByteArray, id: ByteArray, sealed: ByteArray): ByteArray {
        val header = sealed.copyOf(CloudFormat.HEADER)
        val salt = CloudFormat.parseHeader(header, CloudFormat.KIND_ORIGINAL)
        val key = JcaKit.objectKey(master, CloudFormat.KIND_ORIGINAL, id, salt)
        val start = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)
        return JcaKit.Opening(ByteArrayInputStream(sealed, start, sealed.size - start), key, header, id, CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)).readBytes()
    }

    private fun Destination.engine() = com.markfoundry.sealedbucket.ffi.Destination(host, bucket, prefix, region)

    /** A device key for the test: the bytes moved by one and bound to their data, so a changed byte or other data is refused. */
    private object XorWrap : SecretWrap {
        override fun seal(plain: ByteArray, ad: ByteArray): ByteArray = ad + plain.map { (it + 1).toByte() }

        override fun open(sealed: ByteArray, ad: ByteArray): ByteArray {
            if (sealed.size < ad.size || !sealed.copyOf(ad.size).contentEquals(ad)) throw java.security.GeneralSecurityException("changed")
            return sealed.copyOfRange(ad.size, sealed.size).map { (it - 1).toByte() }.toByteArray()
        }
    }

    /** Answers a 400 of the bucket's own to each request [refused] picks, without sending it; every other request goes on. */
    private class Refusing(private val next: BucketTransport, private val refused: (BucketRequest) -> Boolean) : BucketTransport {
        override fun send(request: BucketRequest): HttpResponse =
            if (refused(request)) HttpResponse(400, emptyMap(), null, "<Error><Code>InvalidRequest</Code></Error>".toByteArray()) else next.send(request)

        override fun cancelAll() = next.cancelAll()
    }

    /** The app's [JdkTransport] (the tests' cleartext one) to the fake bucket on this machine: the engine's `https://<destination>` becomes `http://127.0.0.1:<port>`. */
    private class Rewriting(private val port: Int) : BucketTransport {
        private val jdk = LoopbackNet.transport()

        override fun send(request: BucketRequest): HttpResponse =
            jdk.send(BucketRequest(request.method, request.url.replaceFirst("https://$HOST/", "http://127.0.0.1:$port/"), request.headers, request.body))

        override fun cancelAll() = jdk.cancelAll()
    }

    /**
     * Plain HTTP/1.1 to the fake bucket on this machine for the `https://<destination>/...` address the engine made: the same method, path,
     * query, headers and body, with the destination's name as the Host the engine signed. One request a connection, as the server answers.
     */
    private class Loopback(private val port: Int, private val names: MutableSet<String>) : BucketTransport {
        override fun send(request: BucketRequest): HttpResponse {
            request.headers.keys.mapTo(names) { it.lowercase() }
            val url = URI(request.url)
            if (url.scheme != "https") throw NetError.InsecureUrl(url.scheme)
            val body = request.body?.let { b -> ByteArrayOutputStream().also { b.writeTo(it) }.toByteArray() }
            try {
                Socket(InetAddress.getLoopbackAddress(), port).use { s ->
                    val head = StringBuilder("${request.method} ${url.rawPath}${url.rawQuery?.let { "?$it" } ?: ""} HTTP/1.1\r\nHost: ${url.rawAuthority}\r\n")
                    for ((n, v) in request.headers) head.append("$n: $v\r\n")
                    if (request.headers.keys.none { it.equals("content-length", ignoreCase = true) }) head.append("Content-Length: ${body?.size ?: 0}\r\n")
                    head.append("Connection: close\r\n\r\n")
                    val out = s.getOutputStream()
                    out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
                    body?.let(out::write)
                    out.flush()
                    val all = s.getInputStream().readBytes()
                    val end = (0..all.size - 4).first { all[it] == '\r'.code.toByte() && all[it + 1] == '\n'.code.toByte() && all[it + 2] == '\r'.code.toByte() && all[it + 3] == '\n'.code.toByte() }
                    val lines = String(all, 0, end, Charsets.ISO_8859_1).split("\r\n")
                    val code = lines.first().split(' ')[1].toInt()
                    val headers = LinkedHashMap<String, String>()
                    for (l in lines.drop(1)) headers.putIfAbsent(l.substringBefore(':').trim(), l.substringAfter(':').trim())
                    val rest = all.copyOfRange(end + 4, all.size)
                    return if (code in 200..299) {
                        HttpResponse(code, headers, if (request.method == "HEAD") null else ByteArrayInputStream(rest))
                    } else {
                        HttpResponse(code, headers, null, rest.copyOf(minOf(rest.size, 4096)))
                    }
                }
            } catch (e: IOException) {
                throw NetError.Unreachable(e)
            }
        }
    }

    private companion object {
        const val HOST = "s3.example.test"
        const val PREFIX = "phone/"
        const val PRIVATE_PATH = "/data/user/0/app/files/keep/cloud-secrets.bin"
        const val PRIVATE_WORD = "only-on-this-phone"
    }
}
