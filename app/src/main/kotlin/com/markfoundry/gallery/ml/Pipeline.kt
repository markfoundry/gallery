package com.markfoundry.gallery.ml

import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.SizedPool
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A float tensor: [shape] (NCHW for images) and its values, row-major. */
class Tensor(val shape: LongArray, val data: FloatArray)

/**
 * The seam to the model runtime: named float tensors in, named float tensors out. [inputShapes] and
 * [outputShapes] come from the model; -1 marks a dynamic dimension. The ONNX Runtime implementation is
 * [OrtTensorRunner]; tests use fakes, so all pre- and post-processing runs on the JVM.
 */
interface TensorRunner : AutoCloseable {
    val inputShapes: Map<String, LongArray>
    val outputShapes: Map<String, LongArray>
    fun run(inputs: Map<String, Tensor>): Map<String, Tensor>
}

object ImageOps {
    /** Bilinear resize with pixel-centre alignment. */
    fun resize(src: ArgbImage, w: Int, h: Int): ArgbImage {
        if (w == src.width && h == src.height) return src
        val sx = src.width.toFloat() / w
        val sy = src.height.toFloat() / h
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val fy = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, (src.height - 1).toFloat())
            for (x in 0 until w) {
                val fx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, (src.width - 1).toFloat())
                out[y * w + x] = Alignment.sample(src, fx, fy)
            }
        }
        return ArgbImage(w, h, out)
    }

    /** [src] scaled by [scale] into the top-left of a black [w] x [h] canvas (the rest is padding). */
    fun letterbox(src: ArgbImage, w: Int, h: Int, scale: Float): ArgbImage {
        val rw = (src.width * scale).roundToInt().coerceIn(1, w)
        val rh = (src.height * scale).roundToInt().coerceIn(1, h)
        val resized = resize(src, rw, rh)
        if (rw == w && rh == h) return resized
        val out = IntArray(w * h) { 0xFF shl 24 }
        for (y in 0 until rh) System.arraycopy(resized.pixels, y * rw, out, y * w, rw)
        return ArgbImage(w, h, out)
    }

    /** NCHW floats in 0..255, channels B, G, R when [bgr] else R, G, B. No mean, no scaling. [into]: an array of exactly 3 x pixels to fill instead of a new one. */
    fun toPlanar(img: ArgbImage, bgr: Boolean, into: FloatArray? = null): FloatArray {
        val n = img.width * img.height
        val out = into?.takeIf { it.size == 3 * n } ?: FloatArray(3 * n)
        val (c0, c2) = if (bgr) 0 to 16 else 16 to 0
        for (i in 0 until n) {
            val p = img.pixels[i]
            out[i] = ((p shr c0) and 0xFF).toFloat()
            out[n + i] = ((p shr 8) and 0xFF).toFloat()
            out[2 * n + i] = ((p shr c2) and 0xFF).toFloat()
        }
        return out
    }
}

/**
 * YuNet (face_detection_yunet_2023mar) pre- and post-processing, ported from how OpenCV's
 * `FaceDetectorYN` drives the model. Details marked UNVERIFIED are listed in docs/models.md.
 */
object YuNet {
    val STRIDES = intArrayOf(8, 16, 32)

    /** UNVERIFIED: the 12 output names of the 2023mar model, as OpenCV's FaceDetectorYN reads them. */
    val OUTPUT_NAMES: List<String> = listOf("cls", "obj", "bbox", "kps").flatMap { k -> STRIDES.map { "${k}_$it" } }

    const val SCORE_THRESHOLD = 0.6f
    const val NMS_THRESHOLD = 0.3f
    const val TOP_K = 5000
    /** Longest side fed to a model with a dynamic input size. */
    const val MAX_INPUT_SIDE = 640

    /** The model input size for an image and the scale from image pixels to input pixels. */
    data class InputPlan(val width: Int, val height: Int, val scale: Float)

    fun padTo32(v: Int): Int = ((v - 1) / 32 + 1) * 32

    /** A fixed-size model letterboxes into its size; a dynamic one shrinks to [maxSide] and pads to 32. */
    fun plan(imageW: Int, imageH: Int, fixedW: Int?, fixedH: Int?, maxSide: Int = MAX_INPUT_SIDE): InputPlan {
        if (fixedW != null && fixedH != null) {
            return InputPlan(fixedW, fixedH, min(fixedW.toFloat() / imageW, fixedH.toFloat() / imageH))
        }
        val scale = min(1f, maxSide.toFloat() / max(imageW, imageH))
        val w = max(1, (imageW * scale).roundToInt())
        val h = max(1, (imageH * scale).roundToInt())
        return InputPlan(padTo32(w), padTo32(h), scale)
    }

    /**
     * Turns the raw outputs for a [padW] x [padH] input into faces in input pixels. Per stride s and
     * cell (r, c): score = sqrt(clamp(cls) * clamp(obj)); centre = ((c, r) + bbox[0..1]) * s;
     * size = exp(bbox[2..3]) * s; landmark k = ((c, r) + kps[2k..2k+1]) * s.
     */
    fun decode(outputs: Map<String, FloatArray>, padW: Int, padH: Int, scoreThreshold: Float = SCORE_THRESHOLD): List<DetectedFace> {
        val faces = ArrayList<DetectedFace>()
        for (s in STRIDES) {
            val cols = padW / s
            val rows = padH / s
            val cells = rows * cols
            val cls = outputs["cls_$s"] ?: throw ModelLoadException("YuNet: missing output cls_$s")
            val obj = outputs["obj_$s"] ?: throw ModelLoadException("YuNet: missing output obj_$s")
            val bbox = outputs["bbox_$s"] ?: throw ModelLoadException("YuNet: missing output bbox_$s")
            val kps = outputs["kps_$s"] ?: throw ModelLoadException("YuNet: missing output kps_$s")
            if (cls.size < cells || obj.size < cells || bbox.size < cells * 4 || kps.size < cells * 10) {
                throw ModelLoadException("YuNet: stride $s outputs do not match a ${padW}x$padH input")
            }
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val i = r * cols + c
                    val score = kotlin.math.sqrt(cls[i].coerceIn(0f, 1f) * obj[i].coerceIn(0f, 1f))
                    if (score < scoreThreshold) continue
                    val cx = (c + bbox[i * 4]) * s
                    val cy = (r + bbox[i * 4 + 1]) * s
                    val w = kotlin.math.exp(bbox[i * 4 + 2]) * s
                    val h = kotlin.math.exp(bbox[i * 4 + 3]) * s
                    val pts = List(5) { k -> Pt((kps[i * 10 + 2 * k] + c) * s, (kps[i * 10 + 2 * k + 1] + r) * s) }
                    faces += DetectedFace(Box(cx - w / 2f, cy - h / 2f, w, h), Landmarks(pts[0], pts[1], pts[2], pts[3], pts[4]), score)
                }
            }
        }
        return faces
    }

    /** Greedy non-maximum suppression over the [topK] best scores. */
    fun nms(faces: List<DetectedFace>, iouThreshold: Float = NMS_THRESHOLD, topK: Int = TOP_K): List<DetectedFace> {
        val sorted = faces.sortedByDescending { it.score }.take(topK)
        val kept = ArrayList<DetectedFace>()
        for (f in sorted) if (kept.none { it.box.iou(f.box) > iouThreshold }) kept += f
        return kept
    }
}

/** YuNet on a [TensorRunner]. Checks the model's inputs and outputs once, at construction. */
class YuNetDetector(
    private val runner: TensorRunner,
    private val scoreThreshold: Float = YuNet.SCORE_THRESHOLD,
) : FaceDetector {
    private val inputName: String
    private val fixedW: Int?
    private val fixedH: Int?

    init {
        val input = runner.inputShapes.entries.singleOrNull()
            ?: throw ModelLoadException("YuNet: expected one input, found ${runner.inputShapes.keys}")
        val shape = input.value
        if (shape.size != 4 || (shape[1] != 3L && shape[1] != -1L)) {
            throw ModelLoadException("YuNet: input ${input.key} has shape ${shape.toList()}, expected [1, 3, H, W]")
        }
        val missing = YuNet.OUTPUT_NAMES - runner.outputShapes.keys
        if (missing.isNotEmpty()) throw ModelLoadException("YuNet: outputs $missing missing (model has ${runner.outputShapes.keys})")
        inputName = input.key
        fixedH = shape[2].takeIf { it > 0 }?.toInt()
        fixedW = shape[3].takeIf { it > 0 }?.toInt()
    }

    override fun detect(image: ArgbImage): List<DetectedFace> {
        val p = YuNet.plan(image.width, image.height, fixedW, fixedH)
        val input = ImageOps.letterbox(image, p.width, p.height, p.scale)
        val data = planar.take(3 * input.width * input.height)
        val out = try {
            runner.run(mapOf(inputName to Tensor(longArrayOf(1, 3, p.height.toLong(), p.width.toLong()), ImageOps.toPlanar(input, bgr = true, into = data))))
        } finally {
            planar.give(data)
        }
        val faces = YuNet.nms(YuNet.decode(out.mapValues { it.value.data }, p.width, p.height, scoreThreshold))
        val w = image.width.toFloat()
        val h = image.height.toFloat()
        return faces.map { f ->
            val b = f.box
            DetectedFace(
                Box(b.x / p.scale, b.y / p.scale, b.w / p.scale, b.h / p.scale).clipped(w, h),
                f.landmarks.map { Pt(it.x / p.scale, it.y / p.scale) },
                f.score,
            )
        }.filter { it.box.area > 0f }
    }

    override fun close() = runner.close()

    private companion object {
        /**
         * The model's input for one photo, reused: 3.7 MB at 640 x 480, and a scan makes one per photo. One pool for the process
         * (the detector is opened again after every long pause), emptied on a memory trim.
         */
        val planar = SizedPool<FloatArray>(maxKept = 2, maxBytes = 16L shl 20, bytesPer = 4, create = { FloatArray(it) }, size = { it.size })
            .also { Perf.onShortage(it::clear) }
    }
}

/** SFace (face_recognition_sface_2021dec) constants from the OpenCV Zoo demo. UNVERIFIED for the int8 file. */
object SFace {
    const val DIMENSION = 128
    /** Same person when the cosine similarity is at least this (OpenCV Zoo demo value, fp32 model). */
    const val COSINE_SAME_PERSON = 0.363f
    /** Same person when the L2 distance of unit vectors is at most this. */
    const val L2_SAME_PERSON = 1.128f
}

/** SFace on a [TensorRunner]: RGB, 0..255, NCHW 1 x 3 x 112 x 112 in, 128 floats out, then L2-normalised. */
class SFaceEmbedder(private val runner: TensorRunner) : FaceEmbedder {
    override val dimension = SFace.DIMENSION
    private val inputName: String

    init {
        val input = runner.inputShapes.entries.singleOrNull()
            ?: throw ModelLoadException("SFace: expected one input, found ${runner.inputShapes.keys}")
        val s = input.value
        val ok = s.size == 4 && (s[1] == 3L || s[1] == -1L) && (s[2] == ALIGNED_SIZE.toLong() || s[2] == -1L) && (s[3] == ALIGNED_SIZE.toLong() || s[3] == -1L)
        if (!ok) throw ModelLoadException("SFace: input ${input.key} has shape ${s.toList()}, expected [1, 3, 112, 112]")
        val output = runner.outputShapes.values.singleOrNull()
            ?: throw ModelLoadException("SFace: expected one output, found ${runner.outputShapes.keys}")
        val size = output.filter { it > 0 }.fold(1L) { a, b -> a * b }
        if (size != SFace.DIMENSION.toLong()) throw ModelLoadException("SFace: output has shape ${output.toList()}, expected 128 values")
        inputName = input.key
    }

    override fun embed(alignedCrop: ArgbImage): FloatArray {
        require(alignedCrop.width == ALIGNED_SIZE && alignedCrop.height == ALIGNED_SIZE) { "SFace: crop must be 112x112" }
        val out = runner.run(mapOf(inputName to Tensor(longArrayOf(1, 3, 112, 112), ImageOps.toPlanar(alignedCrop, bgr = false))))
        val v = out.values.singleOrNull()?.data ?: throw ModelLoadException("SFace: no output")
        if (v.size != SFace.DIMENSION) throw ModelLoadException("SFace: output has ${v.size} values")
        return Vec.normalized(v)
    }

    override fun close() = runner.close()
}

/** One accepted face: [box] in 0..1 of the (orientation-corrected) photo, and its unit embedding. */
class FaceResult(val box: Box, val score: Float, val yaw: Float, val embedding: FloatArray)

/** Detect, gate, align, embed. Holds both models; close it when the scan ends. */
class FacePipeline(
    private val detector: FaceDetector,
    private val embedder: FaceEmbedder,
    private val rules: QualityRules = QualityRules(),
    private val maxFacesPerPhoto: Int = 20,
    /** Identifies the embedding model, so vectors from another model are never mixed in. */
    val fingerprint: String = "",
) : AutoCloseable {
    class Analysis(val faces: List<FaceResult>, val rejected: Map<Rejection, Int>)

    fun analyze(image: ArgbImage): Analysis {
        val rejected = HashMap<Rejection, Int>()
        val faces = ArrayList<FaceResult>()
        // Largest first, so a crowd photo keeps its main faces.
        for (f in detector.detect(image).sortedByDescending { it.box.area }) {
            val why = FaceQuality.check(f, rules)
            if (why != null) {
                rejected.merge(why, 1, Int::plus)
                continue
            }
            if (faces.size >= maxFacesPerPhoto) break
            val e = Vec.normalized(embedder.embed(Alignment.alignedCrop(image, f)))
            faces += FaceResult(f.box.normalized(image.width, image.height), f.score, FaceQuality.yawDegrees(f.landmarks), e)
        }
        return Analysis(faces, rejected)
    }

    override fun close() {
        detector.close()
        embedder.close()
    }
}
