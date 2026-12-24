package com.markfoundry.gallery.ml

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityTest {
    private fun face(noseX: Float = 100f, size: Float = 200f, score: Float = 0.95f, eyeGap: Float = 80f) = DetectedFace(
        Box(0f, 0f, size, size),
        Landmarks(Pt(100f - eyeGap / 2, 80f), Pt(100f + eyeGap / 2, 80f), Pt(noseX, 120f), Pt(70f, 160f), Pt(130f, 160f)),
        score,
    )

    @Test
    fun frontalFaceHasNoYawAndPasses() {
        assertEquals(0f, FaceQuality.yawDegrees(face().landmarks), 1e-3f)
        assertNull(FaceQuality.check(face()))
    }

    @Test
    fun yawGrowsWithTheNoseOffsetAndKeepsItsSign() {
        val right = FaceQuality.yawDegrees(face(noseX = 120f).landmarks)
        val left = FaceQuality.yawDegrees(face(noseX = 80f).landmarks)
        assertTrue(right > 20f)
        assertEquals(-right, left, 1e-3f)
        // Nose over an eye: about 45 degrees with the default depth ratio.
        assertEquals(45f, FaceQuality.yawDegrees(face(noseX = 140f).landmarks), 0.5f)
    }

    @Test
    fun rollDoesNotChangeYaw() {
        val l = face(noseX = 115f).landmarks
        val a = 0.6
        val rolled = l.map { Pt((it.x * cos(a) - it.y * sin(a)).toFloat(), (it.x * sin(a) + it.y * cos(a)).toFloat()) }
        assertEquals(FaceQuality.yawDegrees(l), FaceQuality.yawDegrees(rolled), 1e-3f)
    }

    @Test
    fun rejectsWithTheRightReason() {
        assertEquals(Rejection.LOW_SCORE, FaceQuality.check(face(score = 0.5f)))
        assertEquals(Rejection.TOO_SMALL, FaceQuality.check(face(size = 100f)))
        assertEquals(Rejection.TURNED_AWAY, FaceQuality.check(face(noseX = 150f)))
        assertEquals(Rejection.BAD_LANDMARKS, FaceQuality.check(face(eyeGap = 0f)))
    }

    @Test
    fun sizeIsTheShorterSideAgainstTheConfiguredMinimum() {
        val tall = DetectedFace(Box(0f, 0f, 111f, 400f), face().landmarks, 0.95f)
        assertEquals(Rejection.TOO_SMALL, FaceQuality.check(tall))
        assertNull(FaceQuality.check(tall, QualityRules(minFaceSizePx = 100f)))
    }
}
