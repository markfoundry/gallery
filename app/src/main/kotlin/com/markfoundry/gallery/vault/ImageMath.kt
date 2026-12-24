package com.markfoundry.gallery.vault

/** The largest power-of-two sample size that keeps the shorter side at or above [targetPx]. */
fun sampleSizeFor(width: Int, height: Int, targetPx: Int): Int {
    if (width <= 0 || height <= 0 || targetPx <= 0) return 1
    var sample = 1
    val shorter = minOf(width, height)
    while (shorter / (sample * 2) >= targetPx) sample *= 2
    return sample
}
