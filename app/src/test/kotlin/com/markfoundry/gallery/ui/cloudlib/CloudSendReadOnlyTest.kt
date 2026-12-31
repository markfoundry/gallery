@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.library.CachePolicy
import com.markfoundry.sealedbucket.backup.cloud.library.CloudOriginals
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryBucket
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryIndex
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryKit
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryOpen
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryParts
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryVisit
import com.markfoundry.sealedbucket.backup.cloud.library.ObjectsCheck
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.SealedStore
import com.markfoundry.sealedbucket.backup.cloud.library.SegmentCache
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbStore
import com.markfoundry.sealedbucket.backup.cloud.restore.LocalMatch
import com.markfoundry.sealedbucket.backup.cloud.share.ShareKit
import com.markfoundry.sealedbucket.net.FakeS3Server
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A Send through the real Cloud library ([LibraryVisit]) over a fake bucket (docs/CLOUD_SEND.md): it only reads the bucket (GET and HEAD, the list
 * included), what Saved copies keeps is not fetched again, it goes on while a backup runs, and the sentences for a bucket that cannot be reached and
 * for a damaged object are the ones the model says.
 */
class CloudSendReadOnlyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val dir by lazy { tmp.newFolder() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var link = Link.UNMETERED

    @After
    fun stop() {
        scope.cancel()
        rig.close()
    }

    /** The visit's parts over the rig, with the saved copies' store under the originals as the phone has it. */
    private inner class Parts : LibraryParts {
        override fun open(scope: CoroutineScope): LibraryOpen {
            val r = rig.reader(link = { link })
            r.closeWith(scope.coroutineContext.job)
            return LibraryOpen.Ready(r)
        }

        override fun index(reader: CloudReader) = LibraryIndex(reader, SegmentCache(File(dir, SegmentCache.ROOT), reader.stamp) { FREE })
        override fun thumbs(reader: CloudReader, takenOf: (String) -> Long?) = ThumbStore(reader, File(dir, ThumbStore.DIR), freeBytes = { FREE }, takenOf = takenOf)
        override fun originals(reader: CloudReader, sizeOf: (String) -> Long?) =
            CloudOriginals(reader, File(dir, "cloud-open"), sizeOf, { FREE }, store = SealedStore(File(dir, "cloud-media"), reader.stamp, { CachePolicy.DEFAULT_CAP }, { FREE }))

        override suspend fun match(reader: CloudReader): LocalMatch? = null
        override fun forgetSaved() {}
        override fun clearSavedCopies() {}
    }

    private inner class Phone : SendPhone {
        override val shareDir = File(dir, "share")
        override val workDir = File(dir, "cloud-send")
        override val stripLocation = false
        override fun freeBytes() = FREE
        override fun nowMs() = System.currentTimeMillis()
        override suspend fun nameOf(id: String): SendName? = library.details(id)?.let { SendName(it.name, it.mime) }
        override fun copyPhone(uri: String, to: File) = false
    }

    private val library by lazy { LibraryVisit(Parts()) }

    private fun open(items: List<ShareKit.Item>): LibraryVisit {
        LibraryBucket.put(rig, LibraryKit.name(1), 1, items.map { it.entry })
        library.screenStarted()
        library.read(scope, allowMetered = false)
        // The list is Ready while the look at the bucket's own objects still goes on behind it ("Checking"), and that look lists o/. A test that
        // counted the bucket's requests from the first Ready counted that listing as the send's whenever it was sent a moment later. The visit
        // is settled when that look has ended too; the time only ends a run that hangs.
        val settled = runBlocking {
            withTimeoutOrNull(60_000) { library.state.first { it is LibraryState.Ready && it.health.objects != ObjectsCheck.CHECKING } }
        }
        if (settled == null) fail("the visit did not settle: ${library.state.value.javaClass.simpleName}")
        return library
    }

    private fun send(ids: List<String>): SendStep {
        val choice = SendChoice.ofRows(library.state.value.rows, ids)
        assertEquals(ids.size, choice.items.size)
        val m = CloudSendModel(library.originals, Phone(), choice, scope)
        m.start()
        val end = System.currentTimeMillis() + 20_000
        while (true) {
            val s = m.step.value
            if (s !is SendStep.Checking && s !is SendStep.Getting) return s
            if (System.currentTimeMillis() > end) fail("the send did not settle: $s")
            Thread.sleep(5)
        }
    }

    private fun originalGets() = rig.server.requests("GET", "o/").size

    @Test
    fun aSendOnlyReadsTheBucketAndGivesTheOriginalsByteForByte() {
        val photo = ShareKit.put(rig, 1, size = 70_000)
        val video = ShareKit.put(rig, 2, size = 300_000, mime = "video/mp4")
        open(listOf(photo, video))
        val before = rig.server.requests.size
        val ready = send(listOf(photo.entry.id, video.entry.id)) as SendStep.Ready
        assertArrayEquals(photo.plain, ready.files[0].file.readBytes())
        assertArrayEquals("the whole video, every chunk checked", video.plain, ready.files[1].file.readBytes())
        assertEquals("IMG_1.jpg", ready.files[0].file.name)
        assertEquals("video/mp4", ready.files[1].mime)
        val mine = rig.server.requests.drop(before)
        assertTrue("the send asked the bucket", mine.isNotEmpty())
        assertEquals("only reads", emptyList<String>(), mine.map { it.method }.filter { it != "GET" && it != "HEAD" })
        assertTrue("and over the whole visit nothing was written", LibraryBucket.writes(rig).isEmpty())
    }

    @Test
    fun whatSavedCopiesKeepsIsNotFetchedAgainAndGoesOffline() {
        val photo = ShareKit.put(rig, 1, size = 70_000)
        val video = ShareKit.put(rig, 2, size = 300_000, mime = "video/mp4")
        open(listOf(photo, video))
        assertTrue(send(listOf(photo.entry.id, video.entry.id)) is SendStep.Ready)
        val gets = originalGets()
        assertTrue(gets > 0)
        val again = send(listOf(photo.entry.id, video.entry.id)) as SendStep.Ready
        assertEquals("the second send fetched nothing of the originals", gets, originalGets())
        assertArrayEquals(video.plain, again.files[1].file.readBytes())
        // Offline, what is saved still goes: the network is asked only for what the phone does not keep.
        link = Link.NONE
        val offline = send(listOf(photo.entry.id)) as SendStep.Ready
        assertArrayEquals(photo.plain, offline.files.single().file.readBytes())
        assertEquals(gets, originalGets())
    }

    @Test
    fun onMobileDataTheRealReaderRefusesBeforeAnyRequestAndWhatIsSavedGoesWithNoQuestion() {
        val saved = ShareKit.put(rig, 1, size = 70_000)
        val fresh = ShareKit.put(rig, 2, size = 5_000)
        open(listOf(saved, fresh))
        assertTrue(send(listOf(saved.entry.id)) is SendStep.Ready)
        link = Link.METERED
        val gets = originalGets()
        // The saved one comes with no request; the question is the most that can be fetched (it cannot know what is saved).
        assertEquals(SendStep.AskMobileData(75_000), send(listOf(saved.entry.id, fresh.entry.id)))
        assertEquals("no request of an original on mobile data before the answer", gets, originalGets())
        assertTrue("a send of what is saved asks nothing", send(listOf(saved.entry.id)) is SendStep.Ready)
        assertEquals(gets, originalGets())
        assertTrue(File(dir, "cloud-send").list().orEmpty().isEmpty())
    }

    @Test
    fun offlineWithNothingSavedSaysSoAndAsksTheBucketNothing() {
        val photo = ShareKit.put(rig, 1)
        open(listOf(photo))
        link = Link.NONE
        val before = rig.server.requests.size
        assertEquals(SendStep.Said(CloudSendText.OFFLINE_ONE), send(listOf(photo.entry.id)))
        assertEquals(before, rig.server.requests.size)
        assertTrue(File(dir, "share").walkTopDown().none { it.isFile })
    }

    @Test
    fun aSendGoesOnWhileABackupRunsAndTakesNoLockOfTheEngine() {
        val photo = ShareKit.put(rig, 1)
        open(listOf(photo))
        // The flag a backup holds while it runs, which a restore waits for: a send does not ask it.
        assertTrue(BackupRunning.global.tryEnter())
        try {
            assertTrue(send(listOf(photo.entry.id)) is SendStep.Ready)
        } finally {
            BackupRunning.global.exit()
        }
        // And the send's own code names nothing of the backup's engine, its scheduler or the restore queue.
        // Nor anything that writes the bucket (a share link's maker) or runs in the background (a worker).
        for (rel in listOf("ui/cloudlib/CloudSend.kt", "ui/cloudlib/CloudSendSheet.kt", "ui/cloudlib/CloudSendText.kt", "actions/ShareOut.kt")) {
            val code = SourceScan.code(SourceScan.files().first { it.first == rel }.second)
            for (banned in listOf("BackupRunning", "BackupScheduler", "RestoreQueue", "BackupEngine", "stopBackup", "WorkManager", "Worker", "ShareMaker", "ShareTools", "ShareSheetParts")) {
                assertFalse("$rel names $banned", code.contains(banned))
            }
        }
    }

    @Test
    fun aDamagedObjectAndABucketThatDoesNotAnswerEachSayTheirOwnSentenceAndLeaveNothing() {
        val good = ShareKit.put(rig, 1)
        val bad = ShareKit.put(rig, 2, size = 70_000)
        val gone = ShareKit.put(rig, 3)
        val later = ShareKit.put(rig, 4)
        open(listOf(good, bad, gone, later))
        val key = rig.prefix + "o/" + bad.entry.id
        val bytes = rig.server.objects.getValue(key).bytes.clone()
        bytes[bytes.size - 5] = (bytes[bytes.size - 5].toInt() xor 1).toByte()
        rig.server.objects[key] = FakeS3Server.Stored(bytes, emptyMap())
        assertEquals(SendStep.Said(CloudSendText.DAMAGED_MANY), send(listOf(good.entry.id, bad.entry.id)))
        rig.server.objects.remove(rig.prefix + "o/" + gone.entry.id)
        assertEquals(SendStep.Said(CloudSendText.MISSING_ONE), send(listOf(gone.entry.id)))
        // The bucket answers nothing useful for an object that is not saved on this phone: said as not reached, after the reader's own tries.
        rig.server.inject(times = 1_000, fault = FakeS3Server.Fault.Status(503)) { it.key.startsWith("o/") }
        assertEquals(SendStep.Said(CloudSendText.UNREACHABLE), send(listOf(later.entry.id)))
        val end = System.currentTimeMillis() + 5_000
        while (File(dir, "cloud-send").list().orEmpty().isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue(File(dir, "cloud-send").list().orEmpty().isEmpty())
        assertTrue(File(dir, "share").walkTopDown().none { it.isFile })
    }

    private companion object {
        const val FREE = 1L shl 40
    }
}
