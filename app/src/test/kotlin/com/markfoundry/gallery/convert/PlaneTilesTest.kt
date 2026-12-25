package com.markfoundry.gallery.convert

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The per-photo check looks at the worst 64 x 64 tile too, not only at the averages: a face smeared flat, a patch of
 * sky banded or a colour that bled into one corner passes the mean SSIM and the mean chroma difference of a whole photo.
 */
class PlaneTilesTest {
    private val w = 1024
    private val h = 1024

    /** A textured luma plane with flat chroma: foliage, say. */
    private fun frame(seed: Long = 1): ByteArray {
        val r = Random(seed)
        val f = ByteArray(w * h * 3 / 2)
        for (i in 0 until w * h) f[i] = (96 + r.nextInt(64)).toByte()
        for (i in w * h until f.size) f[i] = 128.toByte()
        return f
    }

    private fun lumaTile(f: ByteArray, tx: Int, ty: Int, side: Int = 64, set: (Int) -> Int) {
        for (y in ty * side until (ty + 1) * side) for (x in tx * side until (tx + 1) * side) f[y * w + x] = set(f[y * w + x].toInt() and 255).toByte()
    }

    @Test
    fun theSameFrameIsPerfectOnEveryMeasure() {
        val a = frame()
        val m = PlaneCompare.fidelity(a, a.copyOf(), w, h)
        assertEquals(1.0, m.ssim, 1e-9)
        assertEquals(1.0, m.worstTileSsim, 1e-9)
        assertEquals(0.0, m.worstTileChroma, 1e-9)
        assertTrue(m.looksTheSame(QualityPreset.HIGH))
        assertEquals(1.0, m.score(QualityPreset.HIGH), 1e-9)
    }

    @Test
    fun aLocallySmearedTilePassesTheAverageButNotTheTileCheck() {
        val a = frame()
        val b = a.copyOf()
        // One 64 x 64 tile of 256 goes flat: the structure in it is gone.
        lumaTile(b, 5, 7) { 128 }
        val m = PlaneCompare.fidelity(a, b, w, h)
        assertTrue("the mean still reads fine: ${m.ssim}", m.ssim >= QualityPreset.HIGH.floor)
        assertTrue("the worst tile does not: ${m.worstTileSsim}", m.worstTileSsim < 0.2)
        assertFalse(m.looksTheSame(QualityPreset.HIGH))
        assertFalse(m.looksTheSame(QualityPreset.SMALLER))
        // The score the estimate and the run compare with the floor is held under it.
        assertTrue(m.score(QualityPreset.HIGH) < QualityPreset.HIGH.floor)
        assertTrue(m.score(QualityPreset.SMALLER) < QualityPreset.SMALLER.floor)
    }

    @Test
    fun aColourThatBledIntoOneCornerPassesTheMeanChromaButNotTheTile() {
        val a = frame()
        val b = a.copyOf()
        val cw = w / 2
        // A 32 x 32 patch of the U plane (the same 64 x 64 of the picture) is 40 steps off.
        for (y in 0 until 32) for (x in 0 until 32) b[w * h + y * cw + x] = (128 + 40).toByte()
        val m = PlaneCompare.fidelity(a, b, w, h)
        assertTrue("the mean chroma difference is small: ${PlaneCompare.meanAbsDiff(a, b, w * h, w * h + cw * (h / 2))}", PlaneCompare.meanAbsDiff(a, b, w * h, w * h + cw * (h / 2)) < PhotoConverter.MAX_CHROMA_DIFF)
        assertEquals(40.0, m.worstTileChroma, 1e-9)
        assertFalse(m.looksTheSame(QualityPreset.HIGH))
        assertTrue(m.score(QualityPreset.HIGH) < QualityPreset.HIGH.floor)
    }

    @Test
    fun theVPlaneIsWatchedToo() {
        val a = frame()
        val b = a.copyOf()
        val cw = w / 2
        val vAt = w * h + cw * (h / 2)
        for (y in 96 until 128) for (x in 192 until 224) b[vAt + y * cw + x] = (128 - 30).toByte()
        assertEquals(30.0, PlaneCompare.fidelity(a, b, w, h).worstTileChroma, 1e-9)
    }

    @Test
    fun anOrdinaryEncodersNoiseEverywhereKeepsEveryTileInside() {
        val a = frame()
        val r = Random(9)
        val b = ByteArray(a.size) { i -> if (i < w * h) ((a[i].toInt() and 255) + r.nextInt(3) - 1).coerceIn(0, 255).toByte() else (((a[i].toInt() and 255) + r.nextInt(3) - 1)).toByte() }
        val m = PlaneCompare.fidelity(a, b, w, h)
        assertTrue("${m.worstTileSsim}", m.worstTileSsim > 0.9)
        assertTrue("${m.worstTileChroma}", m.worstTileChroma < 2.0)
        assertTrue(m.looksTheSame(QualityPreset.HIGH))
        assertEquals(m.ssim, m.score(QualityPreset.HIGH), 1e-12)
    }

    @Test
    fun aFailingMeanStaysTheMeanWhateverTheTiles() {
        // A frame that is bad everywhere: the score is the mean (already under the floor), not a made-up number.
        val a = frame()
        val r = Random(3)
        val b = ByteArray(a.size) { i -> if (i < w * h) (r.nextInt(256)).toByte() else a[i] }
        val m = PlaneCompare.fidelity(a, b, w, h)
        assertTrue(m.ssim < 0.5)
        assertEquals(m.ssim, m.score(QualityPreset.HIGH), 1e-12)
    }

    @Test
    fun aFrameSmallerThanATileIsJudgedAsOneTile() {
        val sw = 48
        val sh = 32
        val a = ByteArray(sw * sh * 3 / 2) { 100 }
        val b = a.copyOf()
        val m = PlaneCompare.fidelity(a, b, sw, sh)
        assertEquals(1.0, m.worstTileSsim, 1e-9)
        assertEquals(0.0, m.worstTileChroma, 1e-9)
        assertEquals(1.0, PlaneCompare.fidelity(ByteArray(8 * 8 * 3 / 2), ByteArray(8 * 8 * 3 / 2), 8, 8).ssim, 1e-9)
    }

    @Test
    fun theMeanSsimIsUnchangedByTheRefactor() {
        val a = frame(4)
        val r = Random(5)
        val b = ByteArray(a.size) { i -> ((a[i].toInt() and 255) + r.nextInt(7) - 3).coerceIn(0, 255).toByte() }
        assertEquals(PlaneCompare.ssim(a, b, w, h), PlaneCompare.fidelity(a, b, w, h).ssim, 1e-12)
    }

    @Test
    fun theDecodedBackFrameIsScoredByTheMeanAndTheTilesAndRefusedWhenTheColourMoved() {
        val a = frame()
        assertEquals(1.0, FrameCheck.score(a, a.copyOf(), w, h, QualityPreset.HIGH)!!, 1e-9)
        // A smeared tile: the score is held under the floor, and the hook hears about it.
        val smeared = a.copyOf().also { lumaTile(it, 2, 3) { 128 } }
        var heard: Fidelity? = null
        val score = FrameCheck.score(a, smeared, w, h, QualityPreset.HIGH) { heard = it }!!
        assertTrue("$score", score < QualityPreset.HIGH.floor)
        assertTrue(heard != null && heard!!.worstTileSsim < 0.2)
        // A fine frame does not call the hook.
        var called = false
        FrameCheck.score(a, a.copyOf(), w, h, QualityPreset.HIGH) { called = true }
        assertFalse(called)
        // The whole chroma plane moved by 5: the mean difference is over the limit, so there is no score at all.
        val shifted = a.copyOf().also { for (i in w * h until it.size) it[i] = (128 + 5).toByte() }
        assertEquals(null, FrameCheck.score(a, shifted, w, h, QualityPreset.HIGH))
    }
}
