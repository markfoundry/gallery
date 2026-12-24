package com.markfoundry.gallery.ml

import android.content.Context
import android.util.Log
import java.io.File
import java.util.Random
import kotlin.math.min
import kotlin.math.sqrt

/**
 * DEBUG BUILDS ONLY (`src/debug`, never in a release APK). Fake face models so the People screens, the scan worker
 * and the "Scan now" notification can be checked on the emulator while the real models are not installed. They do
 * NOT detect faces: every photo gets one or two made-up "faces" at fixed places, with synthetic vectors for five
 * made-up people chosen from a hash of the photo's pixels. Face crops shown with them are just parts of the photo.
 *
 * Off unless the flag file exists:
 * `adb shell run-as com.markfoundry.gallery touch files/people-debug-fake-models`, then force-stop the app.
 * Remove it (or `pm clear`) to go back to the real "models not installed" state.
 */
object DebugFaceModels {
    const val FLAG = "people-debug-fake-models"

    @JvmStatic
    fun create(context: Context): ModelProvider? {
        if (!File(context.filesDir, FLAG).exists()) return null
        Log.w("PeopleDebug", "create: FAKE face models in use (debug flag file present); nothing here detects real faces")
        return FakeFaceModels()
    }
}

/** See [DebugFaceModels]. [delayMs] per photo keeps a scan running long enough to see its progress. */
class FakeFaceModels(private val delayMs: Long = 1200) : ModelProvider {
    override fun status() = ModelStatus.READY

    override fun fingerprint() = "debug-fake:1"

    override fun open(): FacePipeline {
        val pending = ArrayDeque<FloatArray>()
        val detector = object : FaceDetector {
            override fun detect(image: ArgbImage): List<DetectedFace> {
                Thread.sleep(delayMs)
                val h = pixelHash(image)
                val who = buildList {
                    add(h % PEOPLE)
                    if ((h / PEOPLE) % 3 == 0) add((h / 7 + 1) % PEOPLE)
                }.distinct()
                pending.clear()
                who.forEachIndexed { i, person ->
                    // About one photo in three has a weak first face. At 0.58 to the identity it scores about 0.55
                    // against the person's centroid: a match, but under the confident threshold, so it is a review suggestion.
                    val weak = i == 0 && (h / 11) % 3 == 0
                    pending += if (weak) lookalike(identity(person), 0.58f, h) else face(identity(person), h * 31 + i)
                }
                val side = min(image.width / (who.size + 1), image.height * 2 / 3).toFloat()
                return who.indices.map { i ->
                    val x = image.width * (i + 1f) / (who.size + 1) - side / 2
                    val y = (image.height - side) / 2
                    val l = Landmarks(
                        Pt(x + side * 0.3f, y + side * 0.4f), Pt(x + side * 0.7f, y + side * 0.4f), Pt(x + side * 0.5f, y + side * 0.6f),
                        Pt(x + side * 0.35f, y + side * 0.8f), Pt(x + side * 0.65f, y + side * 0.8f),
                    )
                    DetectedFace(Box(x, y, side, side), l, 0.99f)
                }
            }

            override fun close() {}
        }
        val embedder = object : FaceEmbedder {
            override val dimension = DIM
            override fun embed(alignedCrop: ArgbImage): FloatArray = pending.removeFirst()
            override fun close() {}
        }
        return FacePipeline(detector, embedder, QualityRules(minScore = 0.5f, minFaceSizePx = 8f), fingerprint = fingerprint())
    }

    private fun pixelHash(image: ArgbImage): Int {
        var h = 17
        val step = maxOf(1, image.pixels.size / 4096)
        for (i in image.pixels.indices step step) h = h * 31 + image.pixels[i]
        return h and Int.MAX_VALUE
    }

    private fun identity(person: Int): FloatArray {
        val r = Random(1000L + person)
        return Vec.normalized(FloatArray(DIM) { r.nextGaussian().toFloat() })
    }

    private fun face(identity: FloatArray, seed: Int): FloatArray {
        val r = Random(seed.toLong())
        return Vec.normalized(FloatArray(DIM) { identity[it] + 0.05f * r.nextGaussian().toFloat() })
    }

    private fun lookalike(base: FloatArray, similarity: Float, seed: Int): FloatArray {
        val r = Random(seed.toLong() xor 0x5f3759df)
        val v = Vec.normalized(FloatArray(DIM) { r.nextGaussian().toFloat() })
        val d = Vec.dot(v, base)
        val ortho = Vec.normalized(FloatArray(DIM) { v[it] - d * base[it] })
        val s = sqrt(1f - similarity * similarity)
        return Vec.normalized(FloatArray(DIM) { similarity * base[it] + s * ortho[it] })
    }

    private companion object {
        const val PEOPLE = 5
        const val DIM = 128
    }
}
