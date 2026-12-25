package com.markfoundry.gallery.ml

import kotlin.math.ln
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** YuNet and SFace tensor handling against fake runners: no ONNX here. */
class ModelIoTest {
    private fun yunetOutputs(padW: Int, padH: Int, hits: Map<Pair<Int, Int>, FloatArray> = emptyMap()): Map<String, FloatArray> {
        val out = HashMap<String, FloatArray>()
        for (s in YuNet.STRIDES) {
            val cells = (padW / s) * (padH / s)
            out["cls_$s"] = FloatArray(cells)
            out["obj_$s"] = FloatArray(cells)
            out["bbox_$s"] = FloatArray(cells * 4)
            out["kps_$s"] = FloatArray(cells * 10)
        }
        // hits: (stride, cell index) -> [cls, obj, dx, dy, logw, logh, 10 kps]
        for ((key, v) in hits) {
            val (s, i) = key
            out.getValue("cls_$s")[i] = v[0]
            out.getValue("obj_$s")[i] = v[1]
            for (k in 0 until 4) out.getValue("bbox_$s")[i * 4 + k] = v[2 + k]
            for (k in 0 until 10) out.getValue("kps_$s")[i * 10 + k] = v[6 + k]
        }
        return out
    }

    @Test
    fun padsDynamicInputsToMultiplesOf32AndLetterboxesFixedOnes() {
        assertEquals(32, YuNet.padTo32(1))
        assertEquals(32, YuNet.padTo32(32))
        assertEquals(64, YuNet.padTo32(33))
        val dyn = YuNet.plan(1600, 1200, null, null)
        assertEquals(0.4f, dyn.scale, 1e-6f)
        assertEquals(640, dyn.width)
        assertEquals(480, dyn.height)
        val small = YuNet.plan(300, 200, null, null)
        assertEquals(1f, small.scale, 0f)
        assertEquals(320, small.width)
        assertEquals(224, small.height)
        val fixed = YuNet.plan(1600, 800, 640, 640)
        assertEquals(640, fixed.width)
        assertEquals(0.4f, fixed.scale, 1e-6f)
    }

    @Test
    fun decodesOneAnchorLikeOpenCv() {
        // Stride 8, row 2, column 3 of a 64x64 input (8 columns).
        val idx = 2 * 8 + 3
        val kps = FloatArray(10) { if (it % 2 == 0) 0.5f else 0.25f }
        val out = yunetOutputs(64, 64, mapOf((8 to idx) to floatArrayOf(0.81f, 1f, 0.5f, 0.5f, ln(4f), ln(2f)) + kps))
        val faces = YuNet.decode(out, 64, 64, 0.5f)
        assertEquals(1, faces.size)
        val f = faces[0]
        assertEquals(0.9f, f.score, 1e-5f)
        // Centre ((3 + 0.5) * 8, (2 + 0.5) * 8) = (28, 20); size (32, 16).
        assertEquals(12f, f.box.x, 1e-4f)
        assertEquals(12f, f.box.y, 1e-4f)
        assertEquals(32f, f.box.w, 1e-4f)
        assertEquals(16f, f.box.h, 1e-4f)
        assertEquals(Pt(28f, 18f), f.landmarks.rightEye)
    }

    @Test
    fun scoreIsTheClampedGeometricMeanAndFiltersByThreshold() {
        val out = yunetOutputs(32, 32, mapOf((8 to 0) to floatArrayOf(1.5f, 0.25f) + FloatArray(14), (8 to 1) to floatArrayOf(-1f, 1f) + FloatArray(14)))
        val faces = YuNet.decode(out, 32, 32, 0.1f)
        // clamp(1.5) = 1, sqrt(1 * 0.25) = 0.5; the negative cls clamps to 0 and is dropped.
        assertEquals(listOf(0.5f), faces.map { it.score })
        assertTrue(YuNet.decode(out, 32, 32, 0.6f).isEmpty())
    }

    @Test
    fun nmsKeepsTheBestOfOverlappingBoxes() {
        val l = Landmarks(Pt(0f, 0f), Pt(1f, 0f), Pt(0f, 1f), Pt(0f, 2f), Pt(1f, 2f))
        val a = DetectedFace(Box(0f, 0f, 100f, 100f), l, 0.9f)
        val b = DetectedFace(Box(10f, 10f, 100f, 100f), l, 0.95f)
        val c = DetectedFace(Box(300f, 0f, 100f, 100f), l, 0.7f)
        assertEquals(listOf(0.95f, 0.7f), YuNet.nms(listOf(a, b, c)).map { it.score })
        assertEquals(1, YuNet.nms(listOf(a, b, c), topK = 1).size)
    }

    @Test
    fun detectorFeedsBgrAndMapsBoxesBackToThePhoto() {
        val runner = FakeRunner(
            mapOf("input" to longArrayOf(1, 3, -1, -1)),
            YuNet.OUTPUT_NAMES.associateWith { longArrayOf(1, -1, 1) },
        ) { inputs ->
            val t = inputs.getValue("input")
            val padW = t.shape[3].toInt()
            val padH = t.shape[2].toInt()
            // One face at stride 32, cell 0: centre (16, 16), size 32 x 32 in input pixels.
            yunetOutputs(padW, padH, mapOf((32 to 0) to floatArrayOf(1f, 1f, 0.5f, 0.5f, 0f, 0f) + FloatArray(10)))
                .mapValues { Tensor(longArrayOf(1, it.value.size.toLong()), it.value) }
        }
        val red = 0xFFFF0000.toInt()
        val image = ArgbImage(1280, 960, IntArray(1280 * 960) { red })
        val faces = YuNetDetector(runner).detect(image)
        val input = runner.calls.single().getValue("input")
        assertEquals(listOf(1L, 3L, 480L, 640L), input.shape.toList())
        // Channel 0 is blue (0), channel 2 is red (255).
        assertEquals(0f, input.data[0], 0f)
        assertEquals(255f, input.data[2 * 480 * 640], 0f)
        // Scale 0.5: the 32 px box at (0, 0) is 64 px in the photo.
        assertEquals(Box(0f, 0f, 64f, 64f), faces.single().box)
    }

    @Test
    fun aModelWithOtherOutputsIsRefusedNotCrashed() {
        val wrong = FakeRunner(mapOf("input" to longArrayOf(1, 3, 640, 640)), mapOf("loc" to longArrayOf(1)), { emptyMap() })
        try {
            YuNetDetector(wrong)
            fail("expected ModelLoadException")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!.contains("missing"))
        }
        val wrongInput = FakeRunner(mapOf("a" to longArrayOf(1, 1, 112, 112)), mapOf("o" to longArrayOf(1, 128)), { emptyMap() })
        try {
            SFaceEmbedder(wrongInput)
            fail("expected ModelLoadException")
        } catch (_: ModelLoadException) {
        }
        val wrongOutput = FakeRunner(mapOf("a" to longArrayOf(1, 3, 112, 112)), mapOf("o" to longArrayOf(1, 512)), { emptyMap() })
        try {
            SFaceEmbedder(wrongOutput)
            fail("expected ModelLoadException")
        } catch (_: ModelLoadException) {
        }
    }

    @Test
    fun sfaceFeedsRgbAndReturnsAUnitVector() {
        val runner = FakeRunner(mapOf("data" to longArrayOf(1, 3, 112, 112)), mapOf("fc1" to longArrayOf(1, 128))) {
            mapOf("fc1" to Tensor(longArrayOf(1, 128), FloatArray(128) { i -> if (i == 0) 3f else if (i == 1) 4f else 0f }))
        }
        val blue = 0xFF0000FF.toInt()
        val e = SFaceEmbedder(runner).embed(ArgbImage(112, 112, IntArray(112 * 112) { blue }))
        val input = runner.calls.single().getValue("data")
        assertEquals(listOf(1L, 3L, 112L, 112L), input.shape.toList())
        assertEquals(0f, input.data[0], 0f) // R
        assertEquals(255f, input.data[2 * 112 * 112], 0f) // B
        assertEquals(0.6f, e[0], 1e-6f)
        assertEquals(0.8f, e[1], 1e-6f)
        assertEquals(1f, Vec.norm(e), 1e-6f)
    }

    @Test
    fun runtimeShapeMismatchIsAModelError() {
        try {
            YuNet.decode(yunetOutputs(32, 32), 64, 64)
            fail("expected ModelLoadException")
        } catch (_: ModelLoadException) {
        }
    }

    @Test
    fun modelFilesRejectLfsPointersAndTinyFilesAndWrongChecksums() {
        val pointer = "version https://git-lfs.github.com/spec/v1\noid sha256:abc\nsize 1\n".toByteArray()
        assertEquals(ModelStatus.BROKEN, ModelFiles.inspect(pointer, pointer.size.toLong(), null) { "" })
        assertEquals(ModelStatus.BROKEN, ModelFiles.inspect(ByteArray(8) { 8 }, 100, null) { "" })
        // Review 25 Dec (P1 12): a sane-looking file with no approved checksum is not a model People may run.
        assertEquals(ModelStatus.MISSING, ModelFiles.inspect(ByteArray(64) { 8 }, 300_000, null) { "" })
        assertEquals(ModelStatus.BROKEN, ModelFiles.inspect(ByteArray(64) { 8 }, 300_000, "aa") { "bb" })
        assertEquals(ModelStatus.READY, ModelFiles.inspect(ByteArray(64) { 8 }, 300_000, "AA") { "aa" })
        assertEquals(64, ModelFiles.sha256Hex(ByteArray(3)).length)
    }

    @Test
    fun theApprovedModelsArePinnedAndAnUnpinnedFileIsNeverTrusted() {
        assertTrue(ModelFiles.approved)
        assertEquals(64, ModelFiles.DETECTOR_SHA256!!.length)
        assertEquals(64, ModelFiles.RECOGNIZER_SHA256!!.length)
        val both = setOf(ModelFiles.DETECTOR, ModelFiles.RECOGNIZER)
        // With a null pin (not approved) nothing is read or trusted, whatever is dropped into assets.
        val unpinned = linkedMapOf<String, String?>(ModelFiles.DETECTOR to null, ModelFiles.RECOGNIZER to null)
        assertEquals(ModelStatus.MISSING, ModelFiles.status(both, unpinned) { fail("read $it"); ByteArray(0) })
    }

    /** The files in `assets/models/` are exactly the approved ones: a swapped or damaged file fails the build, not People at run time. */
    @Test
    fun theBundledFilesMatchTheirPins() {
        for ((name, pin) in ModelFiles.pins()) {
            val file = java.io.File("src/main/assets/${ModelFiles.DIR}/$name")
            assertTrue("$name is missing from assets/models", file.isFile)
            assertEquals("$name does not match its pin", pin, ModelFiles.sha256Hex(file.readBytes()))
        }
    }

    /** "Cut out subject" bundles U-2-Net small beside People's files: pinned the same way, but kept out of People's list. */
    @Test
    fun theCutoutModelIsPinnedLikeTheOthersButIsNotPartOfPeoplesStatus() {
        assertEquals(64, ModelFiles.CUTOUT_SHA256.length)
        val file = java.io.File("src/main/assets/${ModelFiles.DIR}/${ModelFiles.CUTOUT}")
        assertTrue("${ModelFiles.CUTOUT} is missing from assets/models", file.isFile)
        val bytes = file.readBytes()
        assertEquals(ModelFiles.CUTOUT_BYTES, bytes.size.toLong())
        assertEquals(ModelFiles.CUTOUT_SHA256, ModelFiles.sha256Hex(bytes))
        // Through the same checks People's files go through: the real file is READY, a changed one is BROKEN.
        val pins = mapOf<String, String?>(ModelFiles.CUTOUT to ModelFiles.CUTOUT_SHA256)
        assertEquals(ModelStatus.READY, ModelFiles.status(setOf(ModelFiles.CUTOUT), pins) { bytes })
        assertEquals(ModelStatus.BROKEN, ModelFiles.status(setOf(ModelFiles.CUTOUT), pins) { bytes.copyOf().also { it[100] = (it[100] + 1).toByte() } })
        // People's status reads only People's two files: a damaged cut-out model must not turn People BROKEN.
        assertFalse(ModelFiles.pins().containsKey(ModelFiles.CUTOUT))
        assertEquals(setOf(ModelFiles.DETECTOR, ModelFiles.RECOGNIZER), ModelFiles.pins().keys)
    }

    @Test
    fun pinnedFilesMustBePresentAndMatch() {
        val files = mapOf(ModelFiles.DETECTOR to ByteArray(20_000) { 1 }, ModelFiles.RECOGNIZER to ByteArray(30_000) { 2 })
        val pins = files.mapValues { ModelFiles.sha256Hex(it.value) }
        assertEquals(ModelStatus.READY, ModelFiles.status(files.keys, pins) { files.getValue(it) })
        assertEquals(ModelStatus.MISSING, ModelFiles.status(setOf(ModelFiles.DETECTOR), pins) { files.getValue(it) })
        val other = pins + (ModelFiles.RECOGNIZER to "00")
        assertEquals(ModelStatus.BROKEN, ModelFiles.status(files.keys, other) { files.getValue(it) })
    }
}
