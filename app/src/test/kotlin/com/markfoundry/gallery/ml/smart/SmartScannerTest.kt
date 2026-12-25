package com.markfoundry.gallery.ml.smart

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.testItem
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmartScannerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** A fake image model: each image's vector is its mean red, green and blue (so a red image points "red"). */
    private class FakeModel(val failAfter: Int = Int.MAX_VALUE) : ImageModel {
        var runs = 0
        var closed = false
        override fun embed(pixels: FloatArray, n: Int): FloatArray {
            if (++runs > failAfter) throw IllegalStateException("ONNX: boom")
            val out = FloatArray(n * SmartVectors.DIM)
            val plane = ClipPreprocess.SIZE * ClipPreprocess.SIZE
            for (i in 0 until n) for (c in 0 until 3) {
                var s = 0f
                for (p in 0 until plane) s += pixels[i * ClipPreprocess.FLOATS + c * plane + p]
                out[i * SmartVectors.DIM + c] = s / plane + 3f
            }
            return out
        }
        override fun close() {
            closed = true
        }
    }

    private fun store() = (EmbeddingStore.open(File(tmp.root, "index.bin"), SmartModelFiles.MODEL_ID, ClipPreprocess.VERSION) as EmbeddingStore.Opened.Ready).store

    private fun image(argb: Int) = ArgbImage(8, 8, IntArray(64) { argb })

    private fun scanner(
        items: List<MediaItem>,
        index: EmbeddingStore = store(),
        model: FakeModel = FakeModel(),
        thumbs: ThumbSource = ThumbSource { image(if (it.id % 2 == 0L) 0xFFFF0000.toInt() else 0xFF0000FF.toInt()) },
        enabled: () -> Boolean = { true },
        ready: Boolean = true,
        lib: SmartLibrary? = SmartLibrary(items),
        checkpoint: Int = 3,
    ) = SmartScanner(enabled, { true }, { ready }, { index }, { lib }, thumbs, { model }, checkpoint = checkpoint)

    @Test
    fun aPassEmbedsEverythingInCheckpointsAndReportsProgress() {
        val items = (1..7).map { testItem(it.toLong()) }
        val index = store()
        val model = FakeModel()
        val seen = ArrayList<SmartProgress>()
        assertEquals(SmartOutcome.DONE, scanner(items, index, model).run(manual = true, onProgress = { seen += it }))
        assertEquals(7, index.vectorCount)
        assertTrue(model.closed)
        // Running then done; counts only go up; three groups of up to three.
        assertEquals(SmartPhase.RUNNING, seen.first().phase)
        assertEquals(listOf(0, 3, 6, 7, 7), seen.map { it.done })
        assertEquals(SmartPhase.DONE, seen.last().phase)
        assertTrue(seen.all { it.total == 7 && it.manual })
        // A second pass finds nothing to do and never opens the model.
        val again = FakeModel()
        assertEquals(SmartOutcome.DONE, scanner(items, index, again).run())
        assertEquals(0, again.runs)
    }

    @Test
    fun aStopKeepsWhatIsDoneAndTheNextPassResumes() {
        val items = (1..9).map { testItem(it.toLong()) }
        val index = store()
        var groups = 0
        val out = scanner(items, index).run(shouldStop = { groups++ >= 2 })
        assertEquals(SmartOutcome.STOPPED, out)
        assertEquals(6, index.vectorCount)
        val model = FakeModel()
        assertEquals(SmartOutcome.DONE, scanner(items, index, model).run())
        assertEquals(9, index.vectorCount)
        assertEquals(3, model.runs)
    }

    @Test
    fun unreadablePhotosAreMarkedNotRetriedAndCounted() {
        val items = (1..4).map { testItem(it.toLong()) }
        val index = store()
        val thumbs = ThumbSource { if (it.id == 2L) null else if (it.id == 3L) throw OutOfMemoryError() else image(0xFF00FF00.toInt()) }
        assertEquals(SmartOutcome.DONE, scanner(items, index, thumbs = thumbs).run())
        assertEquals(2, index.vectorCount)
        assertFalse(index.meta()[2L]!!.hasVector)
        assertFalse(index.meta()[3L]!!.hasVector)
        val model = FakeModel()
        var last: SmartProgress? = null
        scanner(items, index, model, thumbs = thumbs).run(onProgress = { last = it })
        assertEquals(0, model.runs)
        assertEquals(4, last!!.done)
    }

    @Test
    fun theModelFailingStopsWithAnErrorStateAndKeepsEarlierGroups() {
        val items = (1..9).map { testItem(it.toLong()) }
        val index = store()
        val model = FakeModel(failAfter = 3)
        assertEquals(SmartOutcome.MODEL_FAILED, scanner(items, index, model, checkpoint = 3).run())
        assertEquals(3, index.vectorCount)
        assertTrue(model.closed)
    }

    @Test
    fun nothingRunsWithoutConsentModelsOrALibrary() {
        val items = listOf(testItem(1))
        val model = FakeModel()
        assertEquals(SmartOutcome.NOT_ENABLED, scanner(items, model = model, enabled = { false }).run())
        assertEquals(SmartOutcome.MODEL_MISSING, scanner(items, model = model, ready = false).run())
        assertEquals(SmartOutcome.LIBRARY_UNREADABLE, scanner(items, model = model, lib = null).run())
        assertEquals(0, model.runs)
        val newer = SmartScanner({ true }, { true }, { true }, { null }, { SmartLibrary(items) }, { null }, { model })
        assertEquals(SmartOutcome.INDEX_NEWER, newer.run())
    }

    @Test
    fun turningTheFeatureOffMidPassStops() {
        val items = (1..9).map { testItem(it.toLong()) }
        var on = true
        var groups = 0
        val index = store()
        val s = SmartScanner({ on }, { true }, { true }, { index }, { SmartLibrary(items) }, { image(0xFF123456.toInt()) }, { FakeModel() }, checkpoint = 3)
        assertEquals(SmartOutcome.STOPPED, s.run(onProgress = { if (it.phase == SmartPhase.RUNNING && ++groups == 2) on = false }))
        assertEquals(3, index.vectorCount)
    }

    @Test
    fun aDeletedPhotosVectorGoesOnlyAfterItsGrace() {
        val index = store()
        val items = (1..3).map { testItem(it.toLong()) }
        scanner(items, index).run()
        // Photo 3 deleted: kept, with a mark.
        scanner(items.take(2), index).run()
        assertEquals(3, index.vectorCount)
        assertTrue(index.meta()[3L]!!.missingSinceMs > 0)
    }

    @Test
    fun theEncoderNormalisesEachImageAndTheTextEncoderEnsembles() {
        val enc = ImageEncoder(FakeModel(), modelBatch = 2)
        val v = enc.encode(listOf(image(0xFFFF0000.toInt()), image(0xFF0000FF.toInt()), image(0xFF00FF00.toInt())))
        assertEquals(3, v.size)
        assertTrue(v.all { kotlin.math.abs(SmartVectors.norm(it!!) - 1f) < 1e-5f })
        // Red points more along the red axis than blue does.
        assertTrue(v[0]!![0] > v[1]!![0])

        val runs = ArrayList<Int>()
        val text = object : TextModel {
            override fun embed(ids: LongArray, n: Int): FloatArray {
                runs += n
                assertEquals(n * ClipTokenizer.CONTEXT, ids.size)
                return FloatArray(n * SmartVectors.DIM) { i -> if (i % SmartVectors.DIM == i / SmartVectors.DIM) 2f else 0f }
            }
            override fun close() = Unit
        }
        val vocab = HashMap<String, Int>()
        ClipTokenizer.byteChars().forEachIndexed { i, c -> vocab[c.toString()] = i; vocab["$c</w>"] = 256 + i }
        val te = TextEncoder(ClipTokenizer(vocab, emptyList()), text)
        val q = te.encode("bike")!!
        // Two prompts in one run: rows (2, 0, ...) and (0, 2, ...) -> unit, mean, unit = (0.707, 0.707).
        assertEquals(listOf(2), runs)
        assertEquals(0.70710677f, q[0], 1e-5f)
        assertEquals(0.70710677f, q[1], 1e-5f)
        org.junit.Assert.assertNull(te.encode("   "))
    }

    @Test
    fun noticesSayCountsAndTimeOnly() {
        val p = SmartProgress(SmartPhase.RUNNING, 1240, 6252, perSecond = 6f)
        assertEquals("Indexed 1,240 of 6,252", SmartNotices.counted(p, Locale.US))
        assertEquals("About 14 minutes left", SmartNotices.timeLeft(p))
        assertEquals("Less than a minute left", SmartNotices.timeLeft(p.copy(done = 6200)))
        assertEquals(null, SmartNotices.timeLeft(p.copy(perSecond = 0f)))
        assertEquals("About 3 hours left", SmartNotices.timeLeft(p.copy(done = 0, total = 60_000)))
        val n = SmartNotices.notice(p, Locale.US)
        assertEquals("Indexed 1,240 of 6,252. About 14 minutes left", n.text)
        assertEquals(6252, n.total)
        assertEquals("Getting ready", SmartNotices.notice(SmartProgress(SmartPhase.RUNNING)).text)
        assertEquals("about 17 to 52 minutes", SmartNotices.estimate(6252, slow = 2f, fast = 6f))
        assertEquals("about a minute", SmartNotices.estimate(30, slow = 2f, fast = 6f))
        assertEquals("about 25 minutes to 2 hours", SmartNotices.estimate(60_000, slow = 8f, fast = 40f))
        assertEquals("about 3 to 8 hours", SmartNotices.estimate(60_000, slow = 2f, fast = 6f))
    }

    // --- Pacing (perf/): the phone-friendly layer must never change what a pass writes ---

    private fun storeAt(name: String) = (EmbeddingStore.open(File(tmp.root, name), SmartModelFiles.MODEL_ID, ClipPreprocess.VERSION) as EmbeddingStore.Opened.Ready).store

    private fun pacedScanner(
        items: List<MediaItem>,
        index: EmbeddingStore,
        model: () -> ImageModel,
        pacing: com.markfoundry.gallery.perf.Pacing,
        thumbs: ThumbSource = ThumbSource { image(if (it.id % 2 == 0L) 0xFFFF0000.toInt() else 0xFF0000FF.toInt()) },
        clock: () -> Long = { 1_700_000_000_000L },
        nanos: () -> Long = System::nanoTime,
        minOpenMs: Long = 0L,
    ) = SmartScanner(
        { true }, { true }, { true }, { index }, { SmartLibrary(items) }, thumbs, model, now = clock, nanos = nanos, checkpoint = 3,
        pacing = pacing, minOpenMs = minOpenMs,
    )

    @Test
    fun aThrottledPassWritesExactlyTheIndexAnUnthrottledPassWrites() {
        val items = (1..11).map { testItem(it.toLong()) }
        val a = storeAt("unpaced.bin")
        assertEquals(SmartOutcome.DONE, pacedScanner(items, a, { FakeModel() }, com.markfoundry.gallery.perf.Pacing.NONE).run())

        // A real pacer on a fake clock: every photo costs 20 ms of wall time and 40 ms of CPU, the budget is 0.4 core.
        var wall = 0L
        var cpu = 0L
        val sleeps = ArrayList<Long>()
        val pacer = com.markfoundry.gallery.perf.ScanPacer(
            job = com.markfoundry.gallery.perf.ScanJob("Smart search", com.markfoundry.gallery.perf.JobPriority.AUTOMATIC),
            state = { com.markfoundry.gallery.perf.DeviceState() }, now = { wall }, cpuMs = { cpu },
            sleep = { ms ->
                sleeps += ms
                wall += ms
            },
        )
        val b = storeAt("paced.bin")
        val work = ThumbSource {
            wall += 20
            cpu += 40
            image(if (it.id % 2 == 0L) 0xFFFF0000.toInt() else 0xFF0000FF.toInt())
        }
        assertEquals(SmartOutcome.DONE, pacedScanner(items, b, { FakeModel() }, pacer, work).run())

        assertTrue("the pacer never slept", sleeps.sum() > 11 * 20)
        assertEquals(11, b.vectorCount)
        assertEquals(a.meta(), b.meta())
        // Byte for byte the same file: same vectors, same order, same checksums.
        assertTrue(File(tmp.root, "unpaced.bin").readBytes().contentEquals(File(tmp.root, "paced.bin").readBytes()))
    }

    @Test
    fun aPacerThatStopsThePassKeepsEveryPhotoDoneAndTheNextPassResumes() {
        val items = (1..9).map { testItem(it.toLong()) }
        val index = storeAt("resume.bin")
        var seen = 0
        val stopAfterFour = object : com.markfoundry.gallery.perf.Pacing {
            override fun between(whenPaused: (com.markfoundry.gallery.perf.Reason, Long) -> Unit) = ++seen < 4
        }
        assertEquals(SmartOutcome.STOPPED, pacedScanner(items, index, { FakeModel() }, stopAfterFour).run())
        // One photo into the second group: it is in the index, not lost with the group.
        assertEquals(4, index.vectorCount)
        val model = FakeModel()
        assertEquals(SmartOutcome.DONE, pacedScanner(items, index, { model }, com.markfoundry.gallery.perf.Pacing.NONE).run())
        assertEquals(9, index.vectorCount)
        assertEquals(5, model.runs)
    }

    @Test
    fun theImageModelIsLetGoOfAfterALongPauseOrLowMemoryAndOpenedAgain() {
        val items = (1..9).map { testItem(it.toLong()) }
        val models = ArrayList<FakeModel>()
        var photo = 0
        val pacing = object : com.markfoundry.gallery.perf.Pacing {
            override fun between(whenPaused: (com.markfoundry.gallery.perf.Reason, Long) -> Unit): Boolean {
                photo++
                when (photo) {
                    // Paused for heat, but only 10 s: the model stays.
                    2 -> whenPaused(com.markfoundry.gallery.perf.Reason.THERMAL, 10_000)
                    // Paused for heat for a minute: gone.
                    4 -> whenPaused(com.markfoundry.gallery.perf.Reason.THERMAL, 60_000)
                    // Low memory: gone at once.
                    7 -> whenPaused(com.markfoundry.gallery.perf.Reason.LOW_MEMORY, 0)
                }
                return true
            }
        }
        val index = storeAt("pause.bin")
        assertEquals(SmartOutcome.DONE, pacedScanner(items, index, { FakeModel().also { models += it } }, pacing).run())
        assertEquals(9, index.vectorCount)
        assertEquals(3, models.size)
        assertTrue(models.all { it.closed })
        assertEquals(listOf(4, 3, 2), models.map { it.runs })
    }

    @Test
    fun aModelThatCannotBeOpenedAgainStopsThePassToTryLaterAndKeepsEarlierPhotos() {
        val items = (1..6).map { testItem(it.toLong()) }
        var opens = 0
        val index = storeAt("reopen.bin")
        val pacing = object : com.markfoundry.gallery.perf.Pacing {
            var photo = 0
            override fun between(whenPaused: (com.markfoundry.gallery.perf.Reason, Long) -> Unit): Boolean {
                if (++photo == 2) whenPaused(com.markfoundry.gallery.perf.Reason.LOW_MEMORY, 0)
                return true
            }
        }
        val seen = ArrayList<SmartProgress>()
        val out = pacedScanner(items, index, { if (++opens > 1) throw IllegalStateException("ONNX: out of memory") else FakeModel() }, pacing).run(onProgress = { seen += it })
        // Memory was short a moment ago: a reopen that fails is a reason to try again later, not a broken model.
        assertEquals(SmartOutcome.STOPPED, out)
        assertEquals(2, index.vectorCount)
        assertTrue(seen.none { it.phase == SmartPhase.MODEL_FAILED })
        // The next pass opens the model again and finishes.
        val model = FakeModel()
        assertEquals(SmartOutcome.DONE, pacedScanner(items, index, { model }, com.markfoundry.gallery.perf.Pacing.NONE).run())
        assertEquals(6, index.vectorCount)
    }

    @Test
    fun aModelThatCannotBeOpenedTheFirstTimeIsBrokenNotRetried() {
        val items = (1..4).map { testItem(it.toLong()) }
        val index = storeAt("first.bin")
        val out = pacedScanner(items, index, { throw IllegalStateException("ONNX: no such file") }, com.markfoundry.gallery.perf.Pacing.NONE).run()
        assertEquals(SmartOutcome.MODEL_FAILED, out)
    }

    @Test
    fun aMemoryBlipRightAfterTheModelOpenedDoesNotCloseAndReopenIt() {
        val items = (1..12).map { testItem(it.toLong()) }
        val models = ArrayList<FakeModel>()
        var wall = 0L
        var photo = 0
        val pacing = object : com.markfoundry.gallery.perf.Pacing {
            override fun between(whenPaused: (com.markfoundry.gallery.perf.Reason, Long) -> Unit): Boolean {
                wall += 3_000 // three seconds pass between one memory blip and the next
                if (++photo % 2 == 0) whenPaused(com.markfoundry.gallery.perf.Reason.LOW_MEMORY, 0)
                return true
            }
        }
        val index = storeAt("blip.bin")
        val out = pacedScanner(items, index, { FakeModel().also { models += it } }, pacing, clock = { wall }, minOpenMs = 60_000).run()
        assertEquals(SmartOutcome.DONE, out)
        assertEquals("opened once, not every blip", 1, models.size)
        assertEquals(12, index.vectorCount)
    }

    @Test
    fun theSpeedLeavesOutTheTimeThePassWasPausedSoTheTimeLeftIsHonest() {
        val items = (1..3).map { testItem(it.toLong()) }
        var t = 0L
        var pausedMs = 0L
        val pacing = object : com.markfoundry.gallery.perf.Pacing {
            override val pausedMs: Long get() = pausedMs
            override fun between(whenPaused: (com.markfoundry.gallery.perf.Reason, Long) -> Unit): Boolean {
                t += 30_000_000_000L // a 30 s pause in the process
                pausedMs += 30_000
                return true
            }
        }
        val thumbs = ThumbSource {
            t += 1_000_000_000L // a second of work per photo
            image(0xFFFF0000.toInt())
        }
        val seen = ArrayList<SmartProgress>()
        pacedScanner(items, storeAt("rate.bin"), { FakeModel() }, pacing, thumbs, nanos = { t }).run(onProgress = { seen += it })
        // 3 photos in 3 s of work (the 30 s of pause does not count): about 1 a second, not 0.09.
        val rate = seen.last { it.phase == SmartPhase.RUNNING }.perSecond
        assertEquals(1f, rate, 0.05f)
    }
}
