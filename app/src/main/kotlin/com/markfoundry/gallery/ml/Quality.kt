package com.markfoundry.gallery.ml

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.hypot

/**
 * Which detected faces are good enough to embed. Small, turned-away or doubtful faces give poor vectors
 * and are the main source of wrong groupings, so they are skipped rather than clustered.
 *
 * [minFaceSizePx] is measured on the shorter side of the box, in the pixels of the image the crop is
 * warped from (so a face that passes is not upscaled much into the 112 px crop).
 */
data class QualityRules(
    val minScore: Float = 0.9f,
    val minFaceSizePx: Float = 112f,
    val maxYawDegrees: Float = 40f,
)

enum class Rejection { LOW_SCORE, TOO_SMALL, TURNED_AWAY, BAD_LANDMARKS }

object FaceQuality {
    /**
     * How far the nose tip sits in front of the eye line, as a fraction of half the eye distance.
     * About 1 for adult faces; a calibration constant, not a measured one (see docs/models.md).
     */
    const val NOSE_DEPTH_RATIO = 1.0f

    /**
     * Rough head turn (yaw) in degrees from the landmarks: 0 when the nose is midway between the eyes,
     * positive when it moves towards the image's right. Roll does not change it (the nose is projected
     * on the eye line). A weak-perspective estimate, good enough to drop profiles.
     */
    fun yawDegrees(l: Landmarks): Float {
        val ex = l.leftEye.x - l.rightEye.x
        val ey = l.leftEye.y - l.rightEye.y
        val len2 = ex * ex + ey * ey
        if (len2 < 1e-6f) return 90f
        val t = ((l.nose.x - l.rightEye.x) * ex + (l.nose.y - l.rightEye.y) * ey) / len2
        val offset = 2f * (t - 0.5f)
        return Math.toDegrees(atan((offset / NOSE_DEPTH_RATIO).toDouble())).toFloat()
    }

    /** Null when the face passes, else the first reason it does not. */
    fun check(face: DetectedFace, rules: QualityRules = QualityRules()): Rejection? {
        val l = face.landmarks
        val eyes = hypot(l.leftEye.x - l.rightEye.x, l.leftEye.y - l.rightEye.y)
        return when {
            face.score.isNaN() || face.score < rules.minScore -> Rejection.LOW_SCORE
            l.toList().any { it.x.isNaN() || it.y.isNaN() } || eyes < 2f -> Rejection.BAD_LANDMARKS
            face.box.shortSide < rules.minFaceSizePx -> Rejection.TOO_SMALL
            abs(yawDegrees(l)) > rules.maxYawDegrees -> Rejection.TURNED_AWAY
            else -> null
        }
    }
}
