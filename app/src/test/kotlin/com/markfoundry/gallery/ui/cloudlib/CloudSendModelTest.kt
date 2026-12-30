package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.actions.FileSource
import com.markfoundry.gallery.actions.LocationStrip
import com.markfoundry.gallery.actions.SharePreparer
import com.markfoundry.gallery.convert.Jpeg
import com.markfoundry.gallery.convert.TiffBuilder
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkSource
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkSourceException
import com.markfoundry.sealedbucket.backup.cloud.library.OpenResult
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalOpener
import com.markfoundry.sealedbucket.backup.cloud.library.VideoHandle
import java.io.File
import java.io.InterruptedIOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * docs/CLOUD_SEND.md on fakes: what a Send takes, the network rule, the limit, the free space, what it reuses, and that a cancel or a failure leaves
 * nothing in the cache. The real reader under it (and that it only reads the bucket) is `CloudSendReadOnlyTest`.
 */
class CloudSendModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun stop() = scope.cancel()

    private fun bytesOf(n: Int, size: Int = 3000) = Random(n).nextBytes(size)

    /** The bucket's reader, told what each id opens as; every ask is kept with its mobile data flag. */
    private inner class Opener : OriginalOpener {
        val photos = HashMap<String, OpenResult>()
        val videos = HashMap<String, ByteArray>()
        val phone = HashMap<String, String>()
        val asked = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val closed = CopyOnWriteArrayList<String>()

        /** The phone is on mobile data: as the real reader, a request that is not allowed is refused before it is made. What [saved] holds needs none. */
        @Volatile var metered = false
        val saved = HashSet<String>()
        private fun refused(id: String, allowMetered: Boolean) = metered && !allowMetered && id !in saved

        /** Runs as a photo is asked for, before it answers. */
        @Volatile var beforePhoto: (String) -> Unit = {}

        /** A video's read at or past this position waits here until its thread is interrupted (a fetch in flight). */
        @Volatile var videoHoldsAt = Long.MAX_VALUE
        val holding = CountDownLatch(1)

        /** A video's read at or past this position fails so. */
        @Volatile var videoFailsAt: Pair<Long, OpenWhy>? = null

        override suspend fun photo(id: String, allowMetered: Boolean, progress: (Long, Long) -> Unit): OpenResult {
            asked += id to allowMetered
            beforePhoto(id)
            if (refused(id, allowMetered)) return OpenResult.Failed(OpenWhy.NEEDS_METERED)
            val r = photos[id] ?: OpenResult.Failed(OpenWhy.MISSING)
            if (r is OpenResult.InMemory) progress(r.bytes.size.toLong(), r.bytes.size.toLong())
            return r
        }

        override fun video(id: String, allowMetered: Boolean): VideoHandle {
            asked += id to allowMetered
            val plain = videos[id]
            return object : VideoHandle {
                override val uri = "cloudvid://test"
                override val source = object : ChunkSource {
                    override fun open(): Long {
                        if (refused(id, allowMetered)) throw ChunkSourceException(OpenWhy.NEEDS_METERED)
                        return plain?.size?.toLong() ?: throw ChunkSourceException(OpenWhy.MISSING)
                    }

                    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                        videoFailsAt?.let { (at, why) -> if (position >= at) throw ChunkSourceException(why) }
                        if (position >= videoHoldsAt) {
                            holding.countDown()
                            try {
                                Thread.sleep(60_000)
                            } catch (_: InterruptedException) {
                                throw InterruptedIOException("cut")
                            }
                        }
                        // A chunk at a time, as the real source answers.
                        val n = minOf(length, 1000, plain!!.size - position.toInt())
                        System.arraycopy(plain, position.toInt(), buffer, offset, n)
                        return n
                    }
                }

                override fun close() {
                    closed += id
                }
            }
        }

        override suspend fun onPhone(id: String): String? = phone[id]
    }

    private inner class Phone(
        @Volatile var free: Long = 10_000_000_000L,
        override val stripLocation: Boolean = false,
    ) : SendPhone {
        private val share = File(tmp.root, "share")

        /** Runs at every read of the share folder's place (the last one of a send is at its move). */
        @Volatile var onShareDirRead: () -> Unit = {}
        override val shareDir: File get() = share.also { onShareDirRead() }

        /** A copy from the phone waits here before it writes. */
        @Volatile var beforeCopy: () -> Unit = {}
        override val workDir: File = File(tmp.root, "cloud-send")
        val copied = CopyOnWriteArrayList<String>()
        val phoneFiles = HashMap<String, ByteArray>()
        @Volatile var clock = 1_000_000L

        override fun freeBytes() = free
        override fun nowMs() = clock
        override suspend fun nameOf(id: String): SendName? = names[id]
        val names = HashMap<String, SendName>()

        override fun copyPhone(uri: String, to: File): Boolean {
            copied += uri
            beforeCopy()
            val b = phoneFiles[uri] ?: return false
            to.writeBytes(b)
            return true
        }
    }

    private fun item(n: Int, video: Boolean = false, size: Long = 3000) = SendItem(testId(n), video, size)

    private fun model(opener: Opener, phone: Phone, items: List<SendItem>, limit: SendLimit = CLOUD_SEND_LIMIT) =
        CloudSendModel(opener, phone, SendChoice(items), scope, Dispatchers.IO, limit)

    private fun settled(m: CloudSendModel, ms: Long = 10_000): SendStep {
        val end = System.currentTimeMillis() + ms
        while (true) {
            val s = m.step.value
            if (s !is SendStep.Checking && s !is SendStep.Getting) return s
            if (System.currentTimeMillis() > end) fail("the send did not settle: $s")
            Thread.sleep(5)
        }
    }

    private fun filesUnder(dir: File): List<File> = dir.walkTopDown().filter { it.isFile }.toList()

    private fun nothingLeft(phone: Phone) {
        // The run's own clean-up ends just after the step is said.
        val end = System.currentTimeMillis() + 5_000
        while ((phone.workDir.list().orEmpty().isNotEmpty() || filesUnder(phone.shareDir).isNotEmpty()) && System.currentTimeMillis() < end) Thread.sleep(5)
        assertEquals("nothing half made", emptyList<String>(), phone.workDir.list().orEmpty().toList())
        assertEquals("nothing another app could be given", emptyList<File>(), filesUnder(phone.shareDir))
    }

    // ------------------------------------------------------------------------------------------------------------- the choice

    @Test
    fun theGridsChoiceLeavesOutPrivateAndMissingItemsAndIdsTheListDoesNotName() {
        val rows = rowsOf(row(1), row(2, private = true), row(3, lost = true), row(4, mime = "video/mp4", size = 9_000))
        val choice = SendChoice.ofRows(rows, listOf(testId(1), testId(2), testId(3), testId(4), testId(99)))
        assertEquals(listOf(SendItem(testId(1), false, 1_000), SendItem(testId(4), true, 9_000)), choice.items)
        assertEquals(1, choice.privateLeftOut)
        assertEquals(1, choice.lostLeftOut)
        assertEquals(10_000, choice.bytes)
        assertTrue(SendChoice.ofRows(null, listOf(testId(1))).items.isEmpty())
    }

    @Test
    fun aCoveredPageIsNotSentAndAPageThatWasShownIs() {
        val private = ViewerFacts(isVideo = false, sizeBytes = 5, width = 1, height = 1, takenMs = 0, isPrivate = true, hasThumb = true, lost = false)
        val covered = SendChoice.ofPage(testId(1), private, covered = true)
        assertTrue(covered.items.isEmpty())
        assertEquals(1, covered.privateLeftOut)
        assertEquals(listOf(SendItem(testId(1), false, 5)), SendChoice.ofPage(testId(1), private, covered = false).items)
        val lost = SendChoice.ofPage(testId(1), private.copy(lost = true), covered = false)
        assertTrue(lost.items.isEmpty())
        assertEquals(1, lost.lostLeftOut)
        assertTrue("facts not read yet: nothing is sent", SendChoice.ofPage(testId(1), null, covered = false).items.isEmpty())
    }

    @Test
    fun aChoiceWithNothingToSendSaysWhyAndAsksNothing() {
        val opener = Opener()
        val phone = Phone()
        val m = CloudSendModel(opener, phone, SendChoice(emptyList(), privateLeftOut = 1), scope, Dispatchers.IO)
        m.start()
        assertEquals(SendStep.Said(CloudSendText.PRIVATE_TILE), settled(m))
        val gone = CloudSendModel(opener, phone, SendChoice(emptyList(), lostLeftOut = 1), scope, Dispatchers.IO)
        gone.start()
        assertEquals(SendStep.Said(CloudViewerText.MISSING), settled(gone))
        assertTrue(opener.asked.isEmpty())
        nothingLeft(phone)
    }

    // ------------------------------------------------------------------------------------------------------------- a send

    @Test
    fun aPhotoIsWrittenWholeIntoTheShareFolderUnderItsOwnName() {
        val opener = Opener().apply { photos[testId(1)] = OpenResult.InMemory(bytesOf(1)) }
        val phone = Phone().apply { names[testId(1)] = SendName("IMG_1.jpg", "image/jpeg") }
        val m = model(opener, phone, listOf(item(1)))
        m.start()
        val ready = settled(m) as SendStep.Ready
        val sent = ready.files.single()
        assertEquals("IMG_1.jpg", sent.file.name)
        assertEquals("image/jpeg", sent.mime)
        assertArrayEquals(bytesOf(1), sent.file.readBytes())
        assertTrue("under the folder the file provider exposes", sent.file.canonicalPath.startsWith(phone.shareDir.canonicalPath + File.separator))
        assertEquals("on Wi-Fi nothing is allowed on mobile data", listOf(testId(1) to false), opener.asked.toList())
        assertEquals(emptyList<String>(), phone.workDir.list().orEmpty().toList())
        assertNull(ready.note)
        assertEquals("image/jpeg", CloudSendFiles.mimeOf(ready.files))
    }

    @Test
    fun severalItemsGoInOrderEachInAFolderOfItsOwnAndAVideoIsReadToItsEnd() {
        val clip = bytesOf(7, 12_345)
        val opener = Opener().apply {
            photos[testId(1)] = OpenResult.InMemory(bytesOf(1))
            photos[testId(2)] = OpenResult.InMemory(bytesOf(2))
            videos[testId(3)] = clip
        }
        // Two files of the same name stay two files.
        val phone = Phone().apply {
            names[testId(1)] = SendName("IMG.jpg", "image/jpeg")
            names[testId(2)] = SendName("IMG.jpg", "image/jpeg")
            names[testId(3)] = SendName("VID.mp4", "video/mp4")
        }
        val m = model(opener, phone, listOf(item(1), item(2), item(3, video = true, size = 12_345)))
        val seen = CopyOnWriteArrayList<SendStep.Getting>()
        val watch = Thread { while (!Thread.currentThread().isInterrupted) { (m.step.value as? SendStep.Getting)?.let { if (seen.lastOrNull() != it) seen += it } } }.apply { isDaemon = true; start() }
        m.start()
        val ready = settled(m) as SendStep.Ready
        watch.interrupt()
        assertEquals(3, ready.files.size)
        assertEquals(3, ready.files.map { it.file.canonicalPath }.toSet().size)
        assertArrayEquals(bytesOf(2), ready.files[1].file.readBytes())
        assertArrayEquals("the whole video, in order", clip, ready.files[2].file.readBytes())
        assertEquals(listOf(testId(3)), opener.closed.toList())
        assertEquals("photos and a video", "*/*", CloudSendFiles.mimeOf(ready.files))
        assertTrue("the progress counts bytes over the whole send", seen.all { it.totalBytes == 18_345L && it.count == 3 })
        assertTrue("and never goes back", seen.zipWithNext().all { (a, b) -> b.doneBytes >= a.doneBytes && b.index >= a.index })
        assertTrue("the video's line moved while it came in", seen.count { it.index == 3 && it.isVideo } >= 1)
    }

    @Test
    fun aPhotoTooBigForMemoryIsCopiedFromTheReadersCacheWhichIsThenLetGo() {
        val big = tmp.newFile().apply { writeBytes(bytesOf(4, 50_000)) }
        var released = 0
        val opener = Opener().apply { photos[testId(1)] = OpenResult.InCache(big) { released++ } }
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1, size = 50_000)))
        m.start()
        val ready = settled(m) as SendStep.Ready
        assertArrayEquals(bytesOf(4, 50_000), ready.files.single().file.readBytes())
        assertEquals(1, released)
        assertEquals("no name in the list: a plain one", "photo-1", ready.files.single().file.name)
        assertEquals("image/*", ready.files.single().mime)
    }

    // ------------------------------------------------------------------------------------------------------------- the network rule

    @Test
    fun onMobileDataTheSizeIsAskedOnceAndNothingIsFetchedUntilYes() {
        val opener = Opener().apply {
            photos[testId(1)] = OpenResult.InMemory(bytesOf(1))
            photos[testId(2)] = OpenResult.InMemory(bytesOf(2))
        }
        opener.metered = true
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1), item(2)))
        m.start()
        assertEquals(SendStep.AskMobileData(6_000), settled(m))
        assertEquals("the reader was asked once, without mobile data, and refused before a request", listOf(testId(1) to false), opener.asked.toList())
        opener.asked.clear()
        nothingLeft(phone)
        m.sendOnMobileData()
        val ready = settled(m) as SendStep.Ready
        assertEquals(2, ready.files.size)
        assertEquals("allowed for this send only after the tap", listOf(testId(1) to true, testId(2) to true), opener.asked.toList())
    }

    @Test
    fun cancelAtTheMobileDataQuestionSendsNothing() {
        val opener = Opener().apply { photos[testId(1)] = OpenResult.InMemory(bytesOf(1)) }
        opener.metered = true
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1)))
        m.start()
        assertTrue(settled(m) is SendStep.AskMobileData)
        m.cancel()
        assertEquals(SendStep.Cancelled, m.step.value)
        m.sendOnMobileData()
        Thread.sleep(50)
        assertTrue("never asked with mobile data allowed", opener.asked.none { it.second })
        nothingLeft(phone)
    }

    @Test
    fun offlineSaysSoInOneSentenceAndLeavesNothing() {
        val opener = Opener().apply { photos[testId(1)] = OpenResult.Failed(OpenWhy.OFFLINE) }
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1)))
        m.start()
        assertEquals(SendStep.Said(CloudSendText.OFFLINE_ONE), settled(m))
        nothingLeft(phone)
    }

    @Test
    fun whatSavedCopiesHoldIsNotCountedInTheQuestionAndASendOfOnlySavedItemsAsksNothing() {
        val opener = Opener().apply {
            photos[testId(1)] = OpenResult.InMemory(bytesOf(1))
            photos[testId(2)] = OpenResult.InMemory(bytesOf(2))
            photos[testId(3)] = OpenResult.InMemory(bytesOf(3))
            metered = true
            saved += testId(1)
        }
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1), item(2), item(3)))
        m.start()
        assertEquals("the most that can be fetched: what is saved is not known here, so the words are Up to", SendStep.AskMobileData(9_000), settled(m))
        assertEquals("the saved one came with no request; the next was refused before one", listOf(testId(1) to false, testId(2) to false), opener.asked.toList())
        nothingLeft(phone)
        opener.saved += listOf(testId(2), testId(3))
        val all = model(opener, phone, listOf(item(1), item(2), item(3)))
        all.start()
        assertTrue("nothing to fetch: no question on mobile data", settled(all) is SendStep.Ready)
        assertTrue(opener.asked.none { it.second })
    }

    @Test
    fun aPhoneCopyThatCannotBeReadOnMobileDataAsksTheQuestionForItNotASentenceAboutMoving() {
        val opener = Opener().apply {
            phone[testId(1)] = "content://media/1"
            phone[testId(2)] = "content://media/2"
            photos[testId(2)] = OpenResult.InMemory(bytesOf(2))
            metered = true
        }
        // The first is copied from the phone; the second's copy cannot be read, and the bucket's needs mobile data.
        val phone = Phone().apply { phoneFiles["content://media/1"] = bytesOf(1) }
        val m = model(opener, phone, listOf(item(1), item(2)))
        m.start()
        assertEquals(SendStep.AskMobileData(3_000), settled(m))
        nothingLeft(phone)
        m.sendOnMobileData()
        val ready = settled(m) as SendStep.Ready
        assertArrayEquals(bytesOf(2), ready.files[1].file.readBytes())
        assertEquals(listOf(testId(2) to false, testId(2) to true), opener.asked.toList())
    }

    @Test
    fun aNetworkThatBecameMobileDataMidWayAsksForEveryItemThatIsNotOnThePhone() {
        val opener = Opener().apply {
            photos[testId(1)] = OpenResult.InMemory(bytesOf(1))
            photos[testId(2)] = OpenResult.InMemory(bytesOf(2))
            photos[testId(3)] = OpenResult.InMemory(bytesOf(3))
            phone[testId(3)] = "content://media/3"
            // The first is fetched on Wi-Fi; the phone is on mobile data by the second.
            beforePhoto = { id -> if (id == testId(2)) metered = true }
        }
        val phone = Phone().apply { phoneFiles["content://media/3"] = bytesOf(3) }
        val m = model(opener, phone, listOf(item(1), item(2), item(3)))
        m.start()
        // "Send anyway" starts again at the first item, which may then be fetched on mobile data too: it is in the "Up to".
        assertEquals(SendStep.AskMobileData(6_000), settled(m))
        nothingLeft(phone)
        m.sendOnMobileData()
        assertTrue(settled(m) is SendStep.Ready)
        assertEquals(listOf(testId(1) to false, testId(2) to false, testId(1) to true, testId(2) to true), opener.asked.toList())
    }

    @Test
    fun oneItemOverTheSizeThatIsOnThisPhoneIsNotToldToRestoreIt() {
        val limit = SendLimit(items = 30, bytes = 1_000, reserveBytes = 0)
        val opener = Opener().apply { phone[testId(1)] = "content://media/1" }
        val here = model(opener, Phone(), listOf(item(1)), limit)
        here.start()
        assertEquals(SendStep.Said(CloudSendText.overLimit(SendChoice(listOf(item(1))), limit, onPhone = true)), settled(here))
        val away = model(opener, Phone(), listOf(item(2)), limit)
        away.start()
        assertEquals(SendStep.Said(CloudSendText.overLimit(SendChoice(listOf(item(2))), limit, onPhone = false)), settled(away))
        assertTrue(opener.asked.isEmpty())
    }

    // ------------------------------------------------------------------------------------------------------------- the app leaves the screen

    @Test
    fun leavingTheAppDuringACopyFromThePhoneStopsTheSendAndDeletesIt() {
        val copying = CountDownLatch(1)
        val go = CountDownLatch(1)
        val opener = Opener().apply { phone[testId(1)] = "content://media/1" }
        val phone = Phone().apply {
            phoneFiles["content://media/1"] = bytesOf(1)
            // The copy does not go through the bucket's reader, so nothing but the model can stop what it makes.
            beforeCopy = {
                copying.countDown()
                go.await(30, TimeUnit.SECONDS)
            }
        }
        val m = model(opener, phone, listOf(item(1)))
        m.start()
        assertTrue(copying.await(10, TimeUnit.SECONDS))
        m.left()
        assertEquals(SendStep.Said(CloudSendText.LEFT), m.step.value)
        go.countDown()
        Thread.sleep(300)
        assertEquals("the copy that finished in the background is not offered", SendStep.Said(CloudSendText.LEFT), m.step.value)
        assertNull(m.handOver())
        nothingLeft(phone)
    }

    @Test
    fun leavingTheAppDuringAReadOfTheBucketStopsTheSendAndDeletesIt() {
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val opener = Opener().apply {
            photos[testId(1)] = OpenResult.InMemory(bytesOf(1))
            photos[testId(2)] = OpenResult.InMemory(bytesOf(2))
            beforePhoto = { id ->
                if (id == testId(2)) {
                    asked.countDown()
                    answer.await(30, TimeUnit.SECONDS)
                }
            }
        }
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1), item(2)))
        m.start()
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        m.left()
        assertEquals(SendStep.Said(CloudSendText.LEFT), m.step.value)
        answer.countDown()
        Thread.sleep(300)
        assertEquals(SendStep.Said(CloudSendText.LEFT), m.step.value)
        assertNull(m.handOver())
        nothingLeft(phone)
    }

    @Test
    fun aSendThatIsReadyButNotHandedOverIsDeletedWhenTheAppLeaves() {
        val opener = Opener().apply { photos[testId(1)] = OpenResult.InMemory(bytesOf(1)) }
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1)))
        m.start()
        assertTrue(settled(m) is SendStep.Ready)
        // The app is back: the sheet draws the reason, and there is nothing to open a share sheet over.
        m.left()
        assertTrue("the whole copies are gone before the stop returns, not a moment later", filesUnder(phone.shareDir).isEmpty())
        assertEquals(SendStep.Said(CloudSendText.LEFT), m.step.value)
        assertNull("no share sheet on return", m.handOver())
        nothingLeft(phone)
        m.start()
        m.sendOnMobileData()
        Thread.sleep(100)
        assertEquals("and it does not start again by itself", SendStep.Said(CloudSendText.LEFT), m.step.value)
        assertEquals(1, opener.asked.size)
    }

    @Test
    fun onceTheShareSheetHasTheCopiesLeavingTheAppKeepsThem() {
        val opener = Opener().apply { photos[testId(1)] = OpenResult.InMemory(bytesOf(1)) }
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1)))
        m.start()
        val ready = settled(m) as SendStep.Ready
        assertTrue(m.handOver() === ready)
        // Choosing an app in the share sheet stops this activity: the other app must still find the copies.
        m.left()
        assertTrue(m.step.value === ready)
        assertArrayEquals(bytesOf(1), ready.files.single().file.readBytes())
    }

    @Test
    fun leavingAtTheMobileDataQuestionEndsItAndAWordAlreadySaidStays() {
        val opener = Opener().apply { photos[testId(1)] = OpenResult.InMemory(bytesOf(1)) }
        opener.metered = true
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1)))
        m.start()
        assertTrue(settled(m) is SendStep.AskMobileData)
        m.left()
        assertEquals(SendStep.Said(CloudSendText.LEFT), m.step.value)
        m.sendOnMobileData()
        Thread.sleep(100)
        assertTrue("the page may be covered again: yes is not taken after a return", opener.asked.none { it.second })
        // A reason already on the sheet is not replaced, and a cancel stays a cancel.
        val failed = model(Opener(), phone, listOf(item(2)))
        failed.start()
        val said = settled(failed)
        failed.left()
        assertEquals(said, failed.step.value)
        val cancelled = model(opener, phone, listOf(item(1)))
        cancelled.start()
        settled(cancelled)
        cancelled.cancel()
        cancelled.left()
        assertEquals(SendStep.Cancelled, cancelled.step.value)
    }

    @Test
    fun aStopThatLandsDuringTheFinalMoveLeavesNoWholeCopyInTheShareFolder() {
        val opener = Opener().apply { photos[testId(1)] = OpenResult.InMemory(bytesOf(1)) }
        val phone = Phone()
        // The screen's own scope, cancelled (the screen went away) at the read of the share folder that the move makes: the move itself succeeds.
        val screen = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val moved = CountDownLatch(1)
        phone.onShareDirRead = {
            if (filesUnder(phone.workDir).isNotEmpty() && moved.count == 1L) {
                screen.cancel()
                moved.countDown()
            }
        }
        val m = CloudSendModel(opener, phone, SendChoice(listOf(item(1))), screen, Dispatchers.IO)
        m.start()
        assertTrue(moved.await(10, TimeUnit.SECONDS))
        phone.onShareDirRead = {}
        nothingLeft(phone)
        assertFalse(m.step.value is SendStep.Ready)
    }

    // ------------------------------------------------------------------------------------------------------------- the limit and the room

    @Test
    fun moreThanOneSendTakesIsRefusedBeforeAnythingIsFetched() {
        val opener = Opener()
        val phone = Phone()
        val many = (1..CLOUD_SEND_LIMIT.items + 1).map { item(it) }
        val m = model(opener, phone, many)
        m.start()
        assertEquals(SendStep.Said(CloudSendText.overLimit(SendChoice(many), CLOUD_SEND_LIMIT)), settled(m))
        val heavy = listOf(item(1, video = true, size = CLOUD_SEND_LIMIT.bytes + 1))
        val big = model(opener, phone, heavy)
        big.start()
        assertEquals(SendStep.Said(CloudSendText.overLimit(SendChoice(heavy), CLOUD_SEND_LIMIT)), settled(big))
        assertTrue(opener.asked.isEmpty())
        nothingLeft(phone)
        assertEquals("the limit the owner signed off", 30, CLOUD_SEND_LIMIT.items)
        assertEquals(500_000_000L, CLOUD_SEND_LIMIT.bytes)
    }

    @Test
    fun exactlyTheLimitGoes() {
        val limit = SendLimit(items = 2, bytes = 6_000, reserveBytes = 0)
        val opener = Opener().apply {
            photos[testId(1)] = OpenResult.InMemory(bytesOf(1))
            photos[testId(2)] = OpenResult.InMemory(bytesOf(2))
        }
        val m = model(opener, Phone(), listOf(item(1), item(2)), limit)
        m.start()
        assertTrue(settled(m) is SendStep.Ready)
    }

    @Test
    fun tooLittleFreeSpaceIsRefusedBeforeAnythingIsFetchedWithWhatIsMissing() {
        val opener = Opener().apply { photos[testId(1)] = OpenResult.InMemory(bytesOf(1)) }
        val limit = SendLimit(items = 30, bytes = 1_000_000, reserveBytes = 10_000)
        val phone = Phone(free = 12_999)
        val m = model(opener, phone, listOf(item(1)), limit)
        m.start()
        assertEquals("the copy and what stays free", SendStep.Said(CloudSendText.noRoom(1, 1)), settled(m))
        assertTrue(opener.asked.isEmpty())
        nothingLeft(phone)
        phone.free = 13_000
        val enough = model(opener, phone, listOf(item(1)), limit)
        enough.start()
        assertTrue(settled(enough) is SendStep.Ready)
    }

    // ------------------------------------------------------------------------------------------------------------- reuse

    @Test
    fun theSameFileOnThisPhoneIsCopiedFromThePhoneAndTheBucketIsNotAsked() {
        val opener = Opener().apply { phone[testId(1)] = "content://media/1" }
        opener.metered = true
        val phone = Phone().apply { phoneFiles["content://media/1"] = bytesOf(1) }
        val m = model(opener, phone, listOf(item(1)))
        m.start()
        val ready = settled(m) as SendStep.Ready
        assertArrayEquals(bytesOf(1), ready.files.single().file.readBytes())
        assertEquals(listOf("content://media/1"), phone.copied.toList())
        assertTrue("no request, so no mobile data question either", opener.asked.isEmpty())
    }

    @Test
    fun aPhoneCopyThatCannotBeReadFallsBackToTheBucket() {
        val opener = Opener().apply {
            phone[testId(1)] = "content://media/1"
            photos[testId(1)] = OpenResult.InMemory(bytesOf(1))
        }
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1)))
        m.start()
        val ready = settled(m) as SendStep.Ready
        assertArrayEquals(bytesOf(1), ready.files.single().file.readBytes())
        assertEquals(listOf(testId(1) to false), opener.asked.toList())
    }

    // ------------------------------------------------------------------------------------------------------------- cancel, failure, a process that ends

    @Test
    fun cancelMidVideoStopsTheFetchAndDeletesWhatWasWritten() {
        val opener = Opener().apply {
            photos[testId(1)] = OpenResult.InMemory(bytesOf(1))
            videos[testId(2)] = bytesOf(2, 50_000)
            videoHoldsAt = 20_000
        }
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1), item(2, video = true, size = 50_000)))
        m.start()
        assertTrue("the video's fetch is in flight", opener.holding.await(10, TimeUnit.SECONDS))
        assertTrue("part of it is written, outside the share folder", filesUnder(phone.workDir).any { it.length() > 0 })
        assertTrue(filesUnder(phone.shareDir).isEmpty())
        m.cancel()
        assertEquals(SendStep.Cancelled, m.step.value)
        nothingLeft(phone)
        val end = System.currentTimeMillis() + 5_000
        while (opener.closed.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertEquals("the video's connection is closed", listOf(testId(2)), opener.closed.toList())
        Thread.sleep(50)
        assertEquals("and it stays cancelled", SendStep.Cancelled, m.step.value)
    }

    @Test
    fun cancelDeletesWhatWasWrittenAtOnceEvenWhileAPhotosRequestIsStillInFlight() {
        val phone = Phone()
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val opener = Opener().apply {
            photos[testId(1)] = OpenResult.InMemory(bytesOf(1))
            photos[testId(2)] = OpenResult.InMemory(bytesOf(2))
            // The second photo's request cannot be cut short: it answers only when the test lets it.
            beforePhoto = { id ->
                if (id == testId(2)) {
                    asked.countDown()
                    answer.await(30, TimeUnit.SECONDS)
                }
            }
        }
        val m = model(opener, phone, listOf(item(1), item(2)))
        m.start()
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        assertEquals("the first copy is written", 1, filesUnder(phone.workDir).size)
        m.cancel()
        try {
            nothingLeft(phone)
        } finally {
            answer.countDown()
        }
        // The answer that comes after the cancel is written nowhere.
        Thread.sleep(200)
        assertEquals(SendStep.Cancelled, m.step.value)
        nothingLeft(phone)
    }

    @Test
    fun aFailureOnALaterItemSendsNothingAndDeletesTheEarlierCopies() {
        val opener = Opener().apply {
            photos[testId(1)] = OpenResult.InMemory(bytesOf(1))
            photos[testId(2)] = OpenResult.Failed(OpenWhy.DAMAGED)
            photos[testId(3)] = OpenResult.InMemory(bytesOf(3))
        }
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1), item(2), item(3)))
        m.start()
        assertEquals(SendStep.Said(CloudSendText.DAMAGED_MANY), settled(m))
        assertEquals("the third is not asked for", listOf(testId(1), testId(2)), opener.asked.map { it.first })
        nothingLeft(phone)
    }

    @Test
    fun aVideoThatStopsMidWaySaysWhyAndIsDeleted() {
        val opener = Opener().apply {
            videos[testId(1)] = bytesOf(1, 30_000)
            videoFailsAt = 10_000L to OpenWhy.UNREACHABLE
        }
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1, video = true, size = 30_000)))
        m.start()
        assertEquals(SendStep.Said(CloudSendText.UNREACHABLE), settled(m))
        assertEquals(listOf(testId(1)), opener.closed.toList())
        nothingLeft(phone)
    }

    @Test
    fun whileCopiesAreMadeNothingIsInTheShareFolderAndAStartSweepsWhatAKilledProcessLeft() {
        val phone = Phone()
        val seenInShare = CopyOnWriteArrayList<File>()
        val seenInWork = CopyOnWriteArrayList<File>()
        val opener = Opener().apply {
            photos[testId(1)] = OpenResult.InMemory(bytesOf(1))
            photos[testId(2)] = OpenResult.InMemory(bytesOf(2))
            beforePhoto = { id ->
                if (id == testId(2)) {
                    seenInShare += filesUnder(phone.shareDir)
                    seenInWork += filesUnder(phone.workDir)
                }
            }
        }
        val m = model(opener, phone, listOf(item(1), item(2)))
        m.start()
        assertTrue(settled(m) is SendStep.Ready)
        assertTrue("the first copy, whole, is still not where another app could be given it", seenInShare.isEmpty())
        assertEquals(1, seenInWork.size)

        // What a process that ended mid-way leaves: a half-written copy under the work folder. The next start removes it.
        val left = File(CloudSendFiles.newFolder(phone.workDir, 5), "0").apply { mkdirs() }
        File(left, "IMG.jpg").writeBytes(ByteArray(10))
        val fresh = filesUnder(phone.shareDir)
        CloudSendFiles.sweepLeft(phone.workDir, phone.shareDir, phone.clock)
        assertFalse(phone.workDir.exists())
        assertEquals("a send handed over a moment ago stays", fresh, filesUnder(phone.shareDir))
    }

    @Test
    fun theCopiesOfASendGoWithTheShareFoldersDayRule() {
        val opener = Opener().apply { photos[testId(1)] = OpenResult.InMemory(bytesOf(1)) }
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1)))
        m.start()
        val file = (settled(m) as SendStep.Ready).files.single().file
        val made = file.lastModified()
        CloudSendFiles.cleanShared(phone.shareDir, made + SharePreparer.DAY_MS - 1)
        assertTrue("within the day the other app may still read it", file.exists())
        CloudSendFiles.cleanShared(phone.shareDir, made + SharePreparer.DAY_MS + 1)
        assertFalse(file.exists())
        assertEquals("and its folders with it", emptyList<String>(), phone.shareDir.list().orEmpty().toList())
    }

    @Test
    fun theDayRuleLeavesAnEmptyFolderAShareJustMadeAndTakesAnOldOne() {
        val share = File(tmp.root, "share").apply { mkdirs() }
        // A share from Photos makes its folder, then writes into it: the rule (which also runs when the app comes to the front) may pass in between.
        val fresh = File(share, "123-1").apply { mkdirs() }
        val old = File(share, "100-1").apply { mkdirs(); setLastModified(1_000) }
        val emptied = File(share, "cloud-1-1").apply { mkdirs() }
        File(emptied, "IMG.jpg").apply { writeBytes(ByteArray(3)); setLastModified(1_000) }
        SharePreparer.cleanOld(share, System.currentTimeMillis())
        assertTrue("made a moment ago: kept, so the copy can be written", fresh.isDirectory)
        assertFalse("empty and over a day old", old.exists())
        assertFalse("emptied by this pass", emptied.exists())
    }

    @Test
    fun aNewSendRemovesShareCopiesOverADayOld() {
        val opener = Opener().apply { photos[testId(1)] = OpenResult.InMemory(bytesOf(1)) }
        val phone = Phone()
        val old = File(phone.shareDir, "cloud-1-1/0").apply { mkdirs() }
        val stale = File(old, "IMG.jpg").apply { writeBytes(ByteArray(4)); setLastModified(1_000) }
        phone.clock = 1_000 + SharePreparer.DAY_MS + 1
        val m = model(opener, phone, listOf(item(1)))
        m.start()
        assertTrue(settled(m) is SendStep.Ready)
        assertFalse(stale.exists())
    }

    @Test
    fun aShareSheetThatCouldNotOpenDeletesTheCopiesAndSaysSo() {
        val opener = Opener().apply { photos[testId(1)] = OpenResult.InMemory(bytesOf(1)) }
        val phone = Phone()
        val m = model(opener, phone, listOf(item(1)))
        m.start()
        assertTrue(settled(m) is SendStep.Ready)
        assertTrue(m.handOver() != null)
        m.notTaken()
        assertEquals(SendStep.Said(CloudSendText.NO_SHEET), m.step.value)
        nothingLeft(phone)
    }

    // ------------------------------------------------------------------------------------------------------------- location

    @Test
    fun removeLocationWhenSharingTakesItOutOfTheCopyAndSaysSo() {
        val withGps = Jpeg.camera(TiffBuilder(false).camera(gps = true))
        val opener = Opener().apply {
            photos[testId(1)] = OpenResult.InMemory(withGps)
            photos[testId(2)] = OpenResult.InMemory(bytesOf(2))
        }
        val stripping = Phone(stripLocation = true)
        val m = model(opener, stripping, listOf(item(1, size = withGps.size.toLong())))
        m.start()
        val ready = settled(m) as SendStep.Ready
        assertEquals("Location removed from 1 photo", ready.note)
        assertTrue(FileSource(ready.files.single().file).use { LocationStrip.isClean(it) })
        assertEquals("only the location's bytes changed", withGps.size.toLong(), ready.files.single().file.length())

        // A format the reader does not know goes as it is, and the user is told, as for the phone's own photos.
        val unknown = model(opener, Phone(stripLocation = true), listOf(item(2)))
        unknown.start()
        assertEquals("Location kept on 1 item", (settled(unknown) as SendStep.Ready).note)

        // With the setting off the copy is the original, byte for byte.
        val asIs = model(opener, Phone(), listOf(item(1, size = withGps.size.toLong())))
        asIs.start()
        val same = settled(asIs) as SendStep.Ready
        assertNull(same.note)
        assertArrayEquals(withGps, same.files.single().file.readBytes())
    }
}
