package com.markfoundry.gallery.ui.viewer.lift

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.cutout.CachedLift
import com.markfoundry.gallery.ml.cutout.CutoutResult
import com.markfoundry.gallery.ml.cutout.CutoutSizing
import com.markfoundry.gallery.ml.cutout.LiftBackend
import com.markfoundry.gallery.ml.cutout.PixelSource
import com.markfoundry.gallery.ml.cutout.PressPoint
import com.markfoundry.gallery.ml.cutout.SubjectPicker
import com.markfoundry.gallery.testItem
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The lift's rules on the JVM: a fake library, a fake model and a fake phone behind [LiftHost]. */
class LiftFlowTest {
    private class Pixels : PixelSource {
        override val width = 4
        override val height = 4
        override fun readRows(firstRow: Int, rows: Int, into: IntArray) = Unit
    }

    private val grid = CutoutSizing.MODEL_SIZE

    /** The library, the model's memory (keyed by the stamp, like the real cache's key) and everything the flow asked the phone for. */
    private class World {
        val library = HashMap<Long, MediaItem>()
        var version = 0L
        var model: ModelUi? = ModelUi.Ready
        var settled = true
        var supported = true
        val declinedStore = object : LiftAskStore {
            override var declined = false
        }
        val buzzes = ArrayList<LiftBuzz>()
        val forgotten = ArrayList<Long>()
        val edits = ArrayList<Pair<Long, PressPoint?>>()
        val delivered = ArrayList<Triple<LiftJob, Long, File>>()
        val failures = ArrayList<LiftJob>()
        var asked = 0
        var notNow: (() -> Unit)? = null

        // The model's memory.
        var pass1: Pair<LiftStamp, CutoutResult>? = null
        val cuts = HashMap<Int, CutoutResult>()
        var decodes = 0
        var modelRuns = 0
        var keptPass1 = 0
        var keptSubjects = 0
        var arts = 0
        var writes = 0
        val written = ArrayList<File>()
        var label: Int? = 1

        /** Whether the work was told to stop when the model's answer came back. */
        var sawCancel = false

        /** The model's memory is emptied by a forget (the real cache's rule); a test turns it off to see the flow drop its own pictures. */
        var forgetClearsCache = true

        /** Called inside the model's first pass: a test makes the page covered, or holds the work there. */
        var duringPass1: () -> Unit = {}
        var duringWrite: () -> Unit = {}
        var duringArt: () -> Unit = {}
        var coveredIds = HashSet<Long>()

        fun matte(withC: Boolean = false): FloatArray {
            val m = FloatArray(CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE)
            val n = CutoutSizing.MODEL_SIZE
            if (withC) {
                // A C: a block with a hole cut in from the right, the centre of its box is empty.
                for (y in 80 until 240) for (x in 80 until 240) m[y * n + x] = 1f
                for (y in 130 until 190) for (x in 130 until 240) m[y * n + x] = 0f
            } else {
                for (y in 100 until 200) for (x in 100 until 200) m[y * n + x] = 1f
            }
            return m
        }

        var withC = false
    }

    private val worlds = ArrayList<World>()
    private val executors = ArrayList<java.util.concurrent.ExecutorService>()

    @After
    fun tearDown() {
        executors.forEach { it.shutdownNow() }
    }

    private inner class Host(val w: World) : LiftHost<Pixels, String> {
        override fun live(id: Long) = w.library[id]
        override fun stamp(item: MediaItem) = LiftStamp.of(item, w.version)
        override fun covers(item: MediaItem) = item.bucket == "Private" || item.id in w.coveredIds
        override fun supports(item: MediaItem) = w.supported
        override fun model() = w.model
        override fun settled() = w.settled
        override val ask = LiftAskPolicy(w.declinedStore)
        override fun askModel(onNotNow: () -> Unit) {
            w.asked++
            w.notNow = onNotNow
        }
        override fun buzz(buzz: LiftBuzz) {
            w.buzzes.add(buzz)
        }

        override fun backend(item: MediaItem, slot: PreviewSlot<Pixels>, stamp: LiftStamp) = object : LiftBackend<Pixels> {
            override fun decode(): Pixels = slot.take(stamp) ?: Pixels().also { w.decodes++ }
            override fun hasPass1() = w.pass1?.first == stamp
            override fun matte(preview: Pixels, cancelled: () -> Boolean): CutoutResult {
                w.pass1?.takeIf { it.first == stamp }?.let { return it.second }
                w.modelRuns++
                w.duringPass1()
                w.sawCancel = cancelled()
                return CutoutResult(4, 4, w.matte(w.withC), 1f, 0.5f)
            }
            override fun keepPass1(pass1: CutoutResult) {
                if (w.pass1?.second !== pass1) {
                    w.pass1 = stamp to pass1
                    w.cuts.clear()
                }
                w.keptPass1++
            }
            override fun choose(pass1: CutoutResult, press: PressPoint?): Int? = w.label
            override fun subject(pass1: CutoutResult, label: Int, preview: Pixels, cancelled: () -> Boolean): CutoutResult =
                w.cuts[label] ?: CutoutResult(4, 4, pass1.matte, 1f, 0.5f).also { w.modelRuns++ }
            override fun keepSubject(label: Int, cut: CutoutResult) {
                w.cuts[label] = cut
                w.keptSubjects++
            }
            override fun cached(press: PressPoint?): CachedLift? {
                if (w.pass1?.first != stamp) return null
                val l = w.label ?: return null
                return w.cuts[l]?.let { CachedLift(l, it) }
            }
        }

        override fun buildArt(preview: Pixels, result: CutoutResult, cancelled: () -> Boolean): String {
            w.duringArt()
            return "art${++w.arts}"
        }
        override fun forget(item: MediaItem) {
            w.forgotten.add(item.id)
            if (w.forgetClearsCache) {
                if (w.pass1?.first?.id == item.id) w.pass1 = null
                w.cuts.clear()
            }
        }
        override suspend fun appear() = Unit
        override suspend fun leave() = Unit
        override fun reset() = Unit
        override fun write(item: MediaItem, result: CutoutResult, cancelled: () -> Boolean): File {
            w.writes++
            w.duringWrite()
            return tmp.newFile().also { w.written.add(it) }
        }
        override suspend fun deliver(job: LiftJob, item: MediaItem, file: File): Boolean {
            w.delivered.add(Triple(job, item.id, file))
            return true
        }
        override fun failed(job: LiftJob, item: MediaItem, t: Throwable) {
            w.failures.add(job)
        }
        override fun edit(item: MediaItem, press: PressPoint?) {
            w.edits.add(item.id to press)
        }
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private fun world(vararg items: MediaItem): World = World().also { w ->
        items.forEach { w.library[it.id] = it }
        worlds.add(w)
    }

    private fun flow(w: World, work: CoroutineDispatcher = Dispatchers.Unconfined) =
        LiftFlow<Pixels, String>(CoroutineScope(Dispatchers.Unconfined + SupervisorJob()), work, Dispatchers.Unconfined, Host(w))

    private val photo = testItem(7)
    private val press = PressPoint(0.5f, 0.5f, 0.03f)

    private fun threadDispatcher() = Executors.newSingleThreadExecutor().also { executors.add(it) }.let { it to it.asCoroutineDispatcher() }

    private fun lifted(f: LiftFlow<Pixels, String>) = f.phase as LiftPhase.Lifted<String>

    @Test
    fun aPressLiftsTheSubjectAndKeepsItsPicture() {
        val w = world(photo)
        val f = flow(w)
        assertTrue(f.press(photo, press, 0.5f, 0.5f))
        val p = lifted(f)
        assertEquals("art1", p.art)
        assertEquals(listOf(LiftBuzz.PRESS, LiftBuzz.LIFTED), w.buzzes)
        assertEquals(1, w.arts)
        assertEquals(1, w.keptPass1)
        assertEquals(1, w.keptSubjects)
    }

    @Test
    fun theSameSubjectAgainOnlyDrawsTheKeptPicture() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        val first = lifted(f)
        f.dismiss(immediate = true)
        assertFalse(f.active)
        val runs = w.modelRuns
        val decodes = w.decodes
        assertTrue(f.press(photo, press, 0.5f, 0.5f))
        assertSame("the same picture", first.art, lifted(f).art)
        assertSame(first.result, lifted(f).result)
        assertEquals("no model run", runs, w.modelRuns)
        assertEquals("no photo read", decodes, w.decodes)
        assertEquals("nothing drawn again", 1, w.arts)
        assertEquals(listOf(LiftBuzz.PRESS, LiftBuzz.LIFTED, LiftBuzz.PRESS, LiftBuzz.LIFTED), w.buzzes)
    }

    @Test
    fun aPhotoTheAppRotatedIsNotLiftedFromTheOldPicture() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        f.dismiss(immediate = true)
        // Rotated by the app: same size, same time, a new version of the file.
        w.version++
        assertTrue(f.press(photo, press, 0.5f, 0.5f))
        assertEquals("made again", 2, w.arts)
        assertEquals("art2", lifted(f).art)
    }

    @Test
    fun aKeptPictureForAnotherPhotoIsNotUsed() {
        val other = testItem(8)
        val w = world(photo, other)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        f.dismiss(immediate = true)
        f.press(other, press, 0.5f, 0.5f)
        assertEquals(2, w.arts)
    }

    @Test
    fun aLibraryThatReadsTheSamePhotoAgainDropsNothing() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        // The library is read again (after the lift's own Save): an equal photo, a new object, and a new item beside it.
        w.library[photo.id] = photo.copy()
        w.library[99] = testItem(99)
        assertFalse(f.needsDrop())
        f.dropLost()
        assertTrue("still lifted", f.active)
        assertEquals(emptyList<Long>(), w.forgotten)
    }

    @Test
    fun aPhotoMovedToABlurredFolderUnderTheLiftIsDroppedAtOnceAndForgotten() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        w.library[photo.id] = photo.copy(bucket = "Private", relativePath = "Pictures/Private/")
        assertTrue(f.needsDrop())
        f.dropLost()
        assertFalse(f.active)
        assertEquals(listOf(photo.id), w.forgotten)
        // Nothing of it is kept: pressing it again (it is covered now) does nothing at all.
        val decodes = w.decodes
        assertFalse(f.press(w.library.getValue(photo.id), press, 0.5f, 0.5f))
        assertEquals(decodes, w.decodes)
    }

    @Test
    fun saveAfterAMoveToABlurredFolderWritesNothingAndDropsTheLift() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        // The library already has it moved, the watcher has not run yet: the action looks for itself.
        w.library[photo.id] = photo.copy(bucket = "Private", relativePath = "Pictures/Private/")
        f.save()
        assertEquals("nothing was written", 0, w.writes)
        assertTrue(w.delivered.isEmpty())
        assertFalse("the lift is gone", f.active)
        assertEquals(listOf(photo.id), w.forgotten)
    }

    @Test
    fun saveAfterTrashWritesNothing() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        w.library.remove(photo.id)
        f.save()
        assertEquals(0, w.writes)
        assertFalse(f.active)
        f.dropLost()
        assertEquals("forgotten once", listOf(photo.id), w.forgotten.distinct())
    }

    @Test
    fun aRotatedPhotoDropsTheOldPictureBeforeAnyAction() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        w.version++
        assertTrue(f.needsDrop())
        f.copy()
        assertEquals(0, w.writes)
        assertFalse(f.active)
    }

    @Test
    fun aPageCoveredWhileTheFileIsMadeDeliversNothingAndRemovesTheFile() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        w.duringWrite = { w.coveredIds.add(photo.id) }
        f.share()
        assertEquals(1, w.writes)
        assertFalse("the file is removed", w.written.single().exists())
        assertTrue("not handed over", w.delivered.isEmpty())
        assertFalse(f.active)
        assertEquals(listOf(photo.id), w.forgotten)
    }

    @Test
    fun theActionsMakeOneFileForTheLiftAndHandItOver() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        f.copy()
        f.share()
        f.save()
        assertEquals("one PNG for the three", 1, w.writes)
        assertEquals(listOf(LiftJob.COPY, LiftJob.SHARE, LiftJob.SAVE), w.delivered.map { it.first })
        assertTrue(w.delivered.all { it.second == photo.id })
        assertNull("not working any more", f.working)
    }

    @Test
    fun aPageCoveredDuringThePressLeavesNothingAndNoLift() {
        val w = world(photo)
        val f = flow(w)
        w.duringPass1 = { w.coveredIds.add(photo.id) }
        assertTrue(f.press(photo, press, 0.5f, 0.5f))
        assertFalse(f.active)
        assertEquals("pass 1 was not kept", 0, w.keptPass1)
        assertEquals(listOf(photo.id), w.forgotten)
        assertEquals("no tick of success", listOf(LiftBuzz.PRESS), w.buzzes)
    }

    @Test
    fun anItemTheLibraryDoesNotHaveIsNeverPressed() {
        val w = world()
        val f = flow(w)
        assertFalse(f.press(photo, press, 0.5f, 0.5f))
        assertEquals(0, w.decodes + w.modelRuns)
        assertTrue(w.buzzes.isEmpty())
    }

    @Test
    fun theFirstAnswerAboutTheModelFileIsAwaitedNotTakenForMissing() {
        val w = world(photo)
        w.model = null
        val f = flow(w)
        assertFalse(f.press(photo, press, 0.5f, 0.5f))
        assertEquals("no sheet", 0, w.asked)
        assertFalse("and no decline recorded", w.declinedStore.declined)
        assertTrue(w.buzzes.isEmpty())
    }

    @Test
    fun aMissingModelAsksOnceAndNotNowIsRemembered() {
        val w = world(photo)
        w.model = ModelUi.Missing(0, 1)
        val f = flow(w)
        assertTrue(f.press(photo, press, 0.5f, 0.5f))
        assertEquals(1, w.asked)
        assertEquals(listOf(LiftBuzz.PRESS), w.buzzes)
        w.notNow!!.invoke()
        assertTrue(w.declinedStore.declined)
        assertFalse("never asks again from a press", f.press(photo, press, 0.5f, 0.5f))
        assertEquals(1, w.asked)
    }

    @Test
    fun theEarlyStepWaitsForAPagerAtRestAndSkipsAKeptPassOne() {
        val w = world(photo)
        val f = flow(w)
        w.settled = false
        f.warm(photo)
        assertEquals("a pager that is moving", 0, w.decodes)
        w.settled = true
        f.warm(photo)
        assertEquals(1, w.decodes)
        assertEquals(1, w.keptPass1)
        // Pass 1 is kept now: another warm-up has nothing to read.
        f.warm(photo)
        assertEquals(1, w.decodes)
        // The press takes the preview the warm-up kept: no second read.
        f.press(photo, press, 0.5f, 0.5f)
        assertEquals("the kept preview was used", 1, w.decodes)
    }

    @Test
    fun dismissingStopsTheEarlyStepAndKeepsNothingOfIt() {
        val w = world(photo)
        val (_, dispatcher) = threadDispatcher()
        val f = flow(w, dispatcher)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        w.duringPass1 = {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        f.warm(photo)
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        f.dismiss()
        release.countDown()
        executors.single().submit { }.get(5, TimeUnit.SECONDS)
        assertTrue("the work was told to stop", w.sawCancel)
        assertEquals("the answer of a stopped step is thrown away", 0, w.keptPass1)
        // Nor is its preview parked: the press reads the photo itself.
        val before = w.decodes
        f.press(photo, press, 0.5f, 0.5f)
        executors.single().submit { }.get(5, TimeUnit.SECONDS)
        assertEquals(before + 1, w.decodes)
    }

    @Test
    fun dismissingWhileThePressWorksKeepsNothingOfIt() {
        val w = world(photo)
        val (_, dispatcher) = threadDispatcher()
        val f = flow(w, dispatcher)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        w.duringPass1 = {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        assertTrue(f.press(photo, press, 0.5f, 0.5f))
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        assertTrue("working", f.phase is LiftPhase.Working)
        f.dismiss()
        release.countDown()
        executors.single().submit { }.get(5, TimeUnit.SECONDS)
        assertTrue("the work was told to stop", w.sawCancel)
        assertFalse(f.active)
        assertEquals(0, w.keptPass1)
        assertEquals(0, w.keptSubjects)
        assertEquals(0, w.arts)
        assertEquals("no tick of success", listOf(LiftBuzz.PRESS), w.buzzes)
    }

    @Test
    fun aPageCoveredDuringTheEarlyStepStopsItAndForgetsThePhoto() {
        val w = world(photo)
        val (_, dispatcher) = threadDispatcher()
        val f = flow(w, dispatcher)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        w.duringPass1 = {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        f.warm(photo)
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        // The power button: the page is covered while pass 1 runs.
        w.coveredIds.add(photo.id)
        assertTrue("the early step is watched too", f.needsDrop())
        f.dropLost()
        release.countDown()
        executors.single().submit { }.get(5, TimeUnit.SECONDS)
        assertTrue("the early step was told to stop", w.sawCancel)
        assertEquals(0, w.keptPass1)
        assertEquals(listOf(photo.id), w.forgotten.distinct())
    }

    @Test
    fun theLiftForAScreenReaderCarriesAPointOnThePartToEdit() {
        val w = world(photo)
        w.withC = true
        val f = flow(w)
        assertTrue(f.liftMain(photo))
        val p = lifted(f)
        val anchor = p.press
        assertNotNull(anchor)
        val lab = p.result.labeling
        assertEquals("the point is on the C", 1, SubjectPicker.choose(lab, anchor!!.u * grid, anchor.v * grid, 1f, 1f, anchor.slopOfLong))
        f.edit()
        assertEquals(listOf<Pair<Long, PressPoint?>>(photo.id to anchor), w.edits)
        assertFalse("the lift is put away", f.active)
    }

    @Test
    fun aPressKeepsItsOwnPointForEdit() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        f.edit()
        assertEquals(press, w.edits.single().second)
    }

    @Test
    fun aSecondPressWhileLiftedIsNotTaken() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        assertFalse(f.press(photo, press, 0.5f, 0.5f))
    }

    @Test
    fun aPhotoTheFormatsRefuseIsNotLifted() {
        val w = world(photo)
        w.supported = false
        val f = flow(w)
        assertFalse(f.press(photo, press, 0.5f, 0.5f))
        f.warm(photo)
        assertEquals(0, w.decodes)
    }

    @Test
    fun trimmingKeepsTheModelsAnswerButNotThePictures() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        f.dismiss(immediate = true)
        f.trim()
        val runs = w.modelRuns
        f.press(photo, press, 0.5f, 0.5f)
        assertEquals("drawn again", 2, w.arts)
        assertEquals("the model did not run again", runs, w.modelRuns)
    }

    @Test
    fun releasingTheViewerFreesTheLiftAndItsPictures() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        f.release()
        assertFalse(f.active)
        f.press(photo, press, 0.5f, 0.5f)
        assertEquals("pictures made again", 2, w.arts)
    }

    @Test
    fun aKeptPictureGoesWithItsPhotoWhenThePhotoIsCovered() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        f.dismiss(immediate = true)
        // The picture is kept for the same subject again, but the page is covered now and uncovered later: it is forgotten at the cover.
        w.coveredIds.add(photo.id)
        assertTrue("the kept picture is watched", f.needsDrop())
        f.dropLost()
        w.coveredIds.remove(photo.id)
        assertFalse(f.needsDrop())
        val runs = w.modelRuns
        f.press(photo, press, 0.5f, 0.5f)
        assertEquals("drawn again", 2, w.arts)
        assertTrue("and the model's answer went with it", w.modelRuns > runs)
    }

    @Test
    fun anotherSubjectOfTheSamePhotoIsNotDrawnFromTheKeptPicture() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.2f, 0.2f)
        f.dismiss(immediate = true)
        w.label = 2
        f.press(photo, press, 0.8f, 0.8f)
        f.dismiss(immediate = true)
        assertEquals(2, w.arts)
        // The first subject again: the model kept both, but the picture kept is the second one's.
        w.label = 1
        val runs = w.modelRuns
        f.press(photo, press, 0.2f, 0.2f)
        assertEquals("its own picture is made again", 3, w.arts)
        assertEquals("art3", lifted(f).art)
        assertEquals("the model did not run for it", runs, w.modelRuns)
    }

    @Test
    fun aKeptPictureIsDroppedWithItsPhotoWhateverTheModelsMemoryDoes() {
        val w = world(photo)
        w.forgetClearsCache = false
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        f.dismiss(immediate = true)
        w.coveredIds.add(photo.id)
        f.dropLost()
        w.coveredIds.remove(photo.id)
        f.press(photo, press, 0.5f, 0.5f)
        assertEquals("the flow's own picture went with the cover", 2, w.arts)
    }

    @Test
    fun editAfterTheLiftedPhotoWasTrashedOpensNothing() {
        val w = world(photo)
        val f = flow(w)
        f.press(photo, press, 0.5f, 0.5f)
        w.library.remove(photo.id)
        f.edit()
        assertTrue(w.edits.isEmpty())
        assertFalse(f.active)
        assertEquals(listOf(photo.id), w.forgotten)
    }

    @Test
    fun aPhotoThatChangedWhileTheModelWorkedIsNotLifted() {
        val w = world(photo)
        val f = flow(w)
        w.duringPass1 = { w.version++ }
        assertTrue(f.press(photo, press, 0.5f, 0.5f))
        assertFalse("the picture of the old file is not shown", f.active)
        assertEquals(0, w.keptSubjects)
        assertEquals(listOf(photo.id), w.forgotten)
    }

    @Test
    fun aPageCoveredWhileThePressWorksIsWatchedAndStopsIt() {
        val w = world(photo)
        val (_, dispatcher) = threadDispatcher()
        val f = flow(w, dispatcher)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        w.duringPass1 = {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        assertTrue(f.press(photo, press, 0.5f, 0.5f))
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        w.coveredIds.add(photo.id)
        assertTrue("the press in flight is watched", f.needsDrop())
        f.dropLost()
        assertFalse("gone at once", f.active)
        release.countDown()
        executors.single().submit { }.get(5, TimeUnit.SECONDS)
        assertTrue(w.sawCancel)
        assertEquals(0, w.keptPass1)
        assertEquals(0, w.arts)
    }

    @Test
    fun aPhotoThatChangedWhileThePicturesAreMadeIsNotLifted() {
        val w = world(photo)
        val f = flow(w)
        w.duringArt = { w.version++ }
        assertTrue(f.press(photo, press, 0.5f, 0.5f))
        assertFalse(f.active)
        assertEquals(listOf(photo.id), w.forgotten)
        assertEquals("no tick of success", listOf(LiftBuzz.PRESS), w.buzzes)
    }

    @Test
    fun aPreviewReadForAnEarlierVersionOfThePhotoIsNotUsedForTheNewOne() {
        val w = world(photo)
        val f = flow(w)
        f.warm(photo)
        assertEquals(1, w.decodes)
        // Rotated by the app between the early step and the press.
        w.version++
        f.press(photo, press, 0.5f, 0.5f)
        assertEquals("read again", 2, w.decodes)
    }
}
