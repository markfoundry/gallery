package com.markfoundry.gallery.ml

/**
 * IEEE 754 half precision, written by hand so it runs on the JVM in tests (android.util.Half does not,
 * and Float.floatToFloat16 needs Java 20). A 128-float embedding becomes 256 bytes, little-endian.
 */
object Float16 {
    /** Rounds to the nearest half, ties to even. Overflow gives infinity, tiny values give zero. */
    fun fromFloat(f: Float): Short {
        val bits = f.toRawBits()
        val sign = (bits ushr 16) and 0x8000
        val exp = (bits ushr 23) and 0xFF
        val mant = bits and 0x7FFFFF
        if (exp == 0xFF) return (sign or 0x7C00 or (if (mant != 0) 0x200 or (mant ushr 13) else 0)).toShort()
        val e = exp - 127 + 15
        if (e >= 0x1F) return (sign or 0x7C00).toShort()
        if (e <= 0) {
            if (e < -10) return sign.toShort()
            val full = mant or 0x800000
            val shift = 14 - e
            var half = full ushr shift
            val rem = full and ((1 shl shift) - 1)
            val halfway = 1 shl (shift - 1)
            if (rem > halfway || (rem == halfway && (half and 1) != 0)) half++
            return (sign or half).toShort()
        }
        var half = (e shl 10) or (mant ushr 13)
        val rem = mant and 0x1FFF
        // A carry out of the mantissa correctly bumps the exponent (up to infinity).
        if (rem > 0x1000 || (rem == 0x1000 && (half and 1) != 0)) half++
        return (sign or half).toShort()
    }

    fun toFloat(h: Short): Float {
        val bits = h.toInt() and 0xFFFF
        val sign = (bits and 0x8000) shl 16
        val exp = (bits ushr 10) and 0x1F
        val mant = bits and 0x3FF
        val out = when (exp) {
            0 -> if (mant == 0) sign else {
                var m = mant
                var e = -14
                while (m and 0x400 == 0) {
                    m = m shl 1
                    e--
                }
                sign or ((e + 127) shl 23) or ((m and 0x3FF) shl 13)
            }
            0x1F -> sign or 0x7F800000 or (mant shl 13)
            else -> sign or ((exp - 15 + 127) shl 23) or (mant shl 13)
        }
        return Float.fromBits(out)
    }

    fun encode(v: FloatArray): ByteArray {
        val out = ByteArray(v.size * 2)
        for (i in v.indices) {
            val h = fromFloat(v[i]).toInt()
            out[2 * i] = (h and 0xFF).toByte()
            out[2 * i + 1] = ((h ushr 8) and 0xFF).toByte()
        }
        return out
    }

    fun decode(b: ByteArray): FloatArray {
        require(b.size % 2 == 0) { "Float16.decode: odd byte count ${b.size}" }
        return FloatArray(b.size / 2) { i ->
            toFloat(((b[2 * i].toInt() and 0xFF) or ((b[2 * i + 1].toInt() and 0xFF) shl 8)).toShort())
        }
    }
}
