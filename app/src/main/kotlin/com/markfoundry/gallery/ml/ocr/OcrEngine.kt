package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.Tensor
import com.markfoundry.gallery.ml.TensorRunner
import com.markfoundry.gallery.perf.SizedPool

/** What a run finds and keeps; the defaults are [OcrTuning]. */
data class OcrConfig(
    val detMaxSide: Int = OcrTuning.DET_MAX_SIDE,
    val db: DbParams = DbParams(),
    val minLineScore: Float = OcrTuning.MIN_LINE_SCORE,
    val maxLines: Int = OcrTuning.MAX_LINES,
)

/**
 * PP-OCRv4 on two [TensorRunner]s: the DB detector and the CTC recogniser (docs/LIVE-TEXT.md). A photo is shrunk for the
 * detector ([DetPrep]), its probability map becomes boxes ([DbPost]), each box is cut out of the photo at full size and
 * straightened ([RecPrep.crop]), batches of similar width are read ([Ctc]), lines under the confidence floor are dropped and
 * the rest are put in reading order ([LineOrder]) with boxes as fractions of the photo. Not thread-safe: one photo at a time.
 * Pure Kotlin around the runners, so all of it runs on the JVM against fakes. [detInputs]: where the detector's input floats
 * (3 x 960 x 960 floats, 11 MB, one per photo) come from and go back to, so a pass does not make that much garbage per photo
 * (null: a new array each time). The pool is the caller's: one for the process, registered once for memory trims.
 */
class OcrEngine(
    private val detector: TensorRunner,
    private val recognizer: TensorRunner,
    private val alphabet: CtcAlphabet,
    private val config: OcrConfig = OcrConfig(),
    private val detInputs: SizedPool<FloatArray>? = null,
) : TextRecognizer {
    private val detInput = detector.inputShapes.keys.firstOrNull() ?: throw ModelLoadException("OCR: the detector has no input")
    private val recInput = recognizer.inputShapes.keys.firstOrNull() ?: throw ModelLoadException("OCR: the recognizer has no input")

    override fun recognize(image: ArgbImage, cancelled: () -> Boolean): OcrResult? {
        if (cancelled()) return null
        val plan = DetPrep.plan(image.width, image.height, config.detMaxSide)
        val input = detInputs?.take(DetPrep.size(plan))
        val detOut = try {
            detector.run(mapOf(detInput to Tensor(longArrayOf(1, 3, plan.dstHeight.toLong(), plan.dstWidth.toLong()), DetPrep.tensor(image, plan, input))))
        } finally {
            // The runner has copied what it needs by the time run() returns; the array is free for the next photo.
            if (input != null) detInputs?.give(input)
        }
        val map = detOut.values.firstOrNull() ?: throw ModelLoadException("OCR: the detector gave no output")
        if (map.data.size < plan.dstWidth * plan.dstHeight) throw ModelLoadException("OCR: the detector's map does not match its input")
        if (cancelled()) return null
        val boxes = DbPost.boxes(map.data, plan.dstWidth, plan.dstHeight, image.width, image.height, config.db)
            .sortedByDescending { it.quad.width * it.quad.height }
            .take(config.maxLines)
        if (boxes.isEmpty()) return OcrResult(emptyList())

        val crops = boxes.map { RecPrep.crop(image, it.quad) }
        val decoded = arrayOfNulls<Decoded>(crops.size)
        for (batch in RecPrep.batches(crops.map { it.width.toFloat() / it.height })) {
            if (cancelled()) return null
            val items = batch.map { crops[it] }
            val width = RecPrep.batchWidth(items)
            val out = recognizer.run(mapOf(recInput to Tensor(longArrayOf(items.size.toLong(), 3, RecPrep.HEIGHT.toLong(), width.toLong()), RecPrep.tensor(items, width))))
                .values.firstOrNull() ?: throw ModelLoadException("OCR: the recognizer gave no output")
            val steps = out.shape.getOrNull(1)?.toInt() ?: throw ModelLoadException("OCR: the recognizer's output has no steps")
            val classes = out.shape.getOrNull(2)?.toInt() ?: throw ModelLoadException("OCR: the recognizer's output has no classes")
            if (out.data.size < items.size * steps * classes) throw ModelLoadException("OCR: the recognizer's output is too short")
            batch.forEachIndexed { k, index -> decoded[index] = Ctc.decode(out.data, k * steps * classes, steps, classes, alphabet) }
        }
        val lines = boxes.indices.mapNotNull { i ->
            val d = decoded[i] ?: return@mapNotNull null
            if (d.text.isBlank() || d.score < config.minLineScore) return@mapNotNull null
            OcrLine(d.text, boxes[i].quad.scaled(1f / image.width, 1f / image.height), d.score)
        }
        return OcrResult(LineOrder.sort(lines))
    }

    override fun close() {
        detector.close()
        recognizer.close()
    }
}
