package com.markfoundry.gallery.ml

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// Pure Kotlin: no Android, no ONNX. Everything here runs in JVM unit tests.

/** A point in image pixels (pixel centres at integer coordinates). */
data class Pt(val x: Float, val y: Float)

/** An axis-aligned box: left, top, width, height. Pixels, or 0..1 of the image when normalised. */
data class Box(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
    val area: Float get() = max(0f, w) * max(0f, h)
    val shortSide: Float get() = min(w, h)

    fun iou(o: Box): Float {
        val iw = min(right, o.right) - max(x, o.x)
        val ih = min(bottom, o.bottom) - max(y, o.y)
        if (iw <= 0f || ih <= 0f) return 0f
        val inter = iw * ih
        val union = area + o.area - inter
        return if (union <= 0f) 0f else inter / union
    }

    /** This box (pixels of a [width] x [height] image) as fractions of the image. */
    fun normalized(width: Int, height: Int) = Box(x / width, y / height, w / width, h / height)

    /** Clipped to a [width] x [height] image. */
    fun clipped(width: Float, height: Float): Box {
        val l = x.coerceIn(0f, width)
        val t = y.coerceIn(0f, height)
        return Box(l, t, right.coerceIn(0f, width) - l, bottom.coerceIn(0f, height) - t)
    }
}

/**
 * The five landmarks YuNet returns, in its order. "Right" and "left" are the subject's, so for a face
 * looking at the camera the right eye is on the image's left.
 */
data class Landmarks(val rightEye: Pt, val leftEye: Pt, val nose: Pt, val rightMouth: Pt, val leftMouth: Pt) {
    fun toList(): List<Pt> = listOf(rightEye, leftEye, nose, rightMouth, leftMouth)

    fun map(f: (Pt) -> Pt) = Landmarks(f(rightEye), f(leftEye), f(nose), f(rightMouth), f(leftMouth))
}

/** One face from a detector, in the pixels of the image it was given. */
data class DetectedFace(val box: Box, val landmarks: Landmarks, val score: Float)

/** An image as packed ARGB ints, row-major. The only image type the pure pipeline knows. */
class ArgbImage(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height) { "ArgbImage: bad size ${width}x$height for ${pixels.size}" }
    }

    operator fun get(x: Int, y: Int): Int = pixels[y * width + x]
}

/** Finds faces. Implementations: [YuNetDetector] (ONNX) and fakes in tests. */
interface FaceDetector : AutoCloseable {
    fun detect(image: ArgbImage): List<DetectedFace>
}

/** Turns an aligned [ALIGNED_SIZE] square face crop into a unit-length vector of [dimension] floats. */
interface FaceEmbedder : AutoCloseable {
    val dimension: Int
    fun embed(alignedCrop: ArgbImage): FloatArray
}

/** The side of the aligned crop the embedder takes (SFace: 112). */
const val ALIGNED_SIZE = 112

/** Thrown when a model file is present but cannot be used (wrong file, wrong inputs or outputs). */
class ModelLoadException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Small vector helpers for unit-length embeddings. */
object Vec {
    fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    fun norm(a: FloatArray): Float = sqrt(dot(a, a))

    /** A unit-length copy; an all-zero vector stays zero. */
    fun normalized(a: FloatArray): FloatArray {
        val n = norm(a)
        return if (n == 0f || n.isNaN()) FloatArray(a.size) else FloatArray(a.size) { a[it] / n }
    }

    /** Cosine similarity of two vectors of any length. */
    fun cosine(a: FloatArray, b: FloatArray): Float {
        val d = norm(a) * norm(b)
        return if (d == 0f) 0f else dot(a, b) / d
    }

    fun addInto(sum: FloatArray, v: FloatArray, sign: Float = 1f) {
        for (i in sum.indices) sum[i] += sign * v[i]
    }
}
