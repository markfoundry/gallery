package com.markfoundry.gallery.vault

import java.io.InputStream

/** The largest power-of-two sample size that keeps the shorter side at or above [targetPx]. */
fun sampleSizeFor(width: Int, height: Int, targetPx: Int): Int {
    if (width <= 0 || height <= 0 || targetPx <= 0) return 1
    var sample = 1
    val shorter = minOf(width, height)
    while (shorter / (sample * 2) >= targetPx) sample *= 2
    return sample
}

/**
 * The rest of the stream in one array sized from [expected], the item's recorded size. `readBytes()` grows a
 * buffer and then copies it, so a 60 MB photo peaks near three times its size on the heap; this peaks at one.
 * A stream that is shorter or longer than recorded is still returned whole.
 */
fun InputStream.readSized(expected: Long): ByteArray {
    if (expected <= 0 || expected > MAX_ARRAY) return readBytes()
    val out = ByteArray(expected.toInt())
    var filled = 0
    while (filled < out.size) {
        val n = read(out, filled, out.size - filled)
        if (n < 0) return out.copyOf(filled)
        filled += n
    }
    val next = read()
    return if (next < 0) out else out + next.toByte() + readBytes()
}

private const val MAX_ARRAY = Int.MAX_VALUE - 8L
