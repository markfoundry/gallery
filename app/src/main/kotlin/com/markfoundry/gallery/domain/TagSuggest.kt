package com.markfoundry.gallery.domain

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.CRC32

/**
 * Suggested tags (docs/TAGS.md): when Smart search is ready, a photo's stored CLIP vector is compared with the vectors
 * of a fixed vocabulary of everyday labels and the best few are offered as one-tap chips. Nothing is applied by itself
 * and no image is looked at again: the photo's vector is already in the Smart search index.
 *
 * Every constant here was set without a real library to test on. UNVERIFIED: see docs/TAGS.md for the check on the phone.
 */
object SuggestTuning {
    /**
     * A label is offered only when its cosine to the photo is at least this. Smart search's own floor for a typed query is
     * 0.25 (docs/SMART-SEARCH.md section 7: matches scored 0.26 to 0.32, non-matches 0.21 to 0.23 on the emulator's synthetic
     * photos); the same number is used here until real photos say otherwise.
     */
    const val FLOOR = 0.25f

    /** At most this many chips. */
    const val MAX = 3
}

/** One word the photo may be tagged with, and the phrase CLIP is asked about (a few read better as a sentence). */
class VocabularyLabel(val name: String, val phrase: String = name)

object TagVocabulary {
    /** Bump when [LABELS] or a phrase changes: the cached vectors are made again. */
    const val VERSION = 1

    val LABELS: List<VocabularyLabel> = listOf(
        VocabularyLabel("beach"),
        VocabularyLabel("sunset"),
        VocabularyLabel("sunrise"),
        VocabularyLabel("night sky", "the night sky with stars"),
        VocabularyLabel("mountain"),
        VocabularyLabel("forest"),
        VocabularyLabel("lake"),
        VocabularyLabel("river"),
        VocabularyLabel("waterfall"),
        VocabularyLabel("snow"),
        VocabularyLabel("flower"),
        VocabularyLabel("garden"),
        VocabularyLabel("field", "a green field"),
        VocabularyLabel("clouds"),
        VocabularyLabel("rain"),
        VocabularyLabel("city", "a city skyline"),
        VocabularyLabel("street", "a street"),
        VocabularyLabel("building"),
        VocabularyLabel("bridge"),
        VocabularyLabel("temple"),
        VocabularyLabel("monument"),
        VocabularyLabel("road", "a road"),
        VocabularyLabel("car"),
        VocabularyLabel("bike", "a bicycle"),
        VocabularyLabel("bus"),
        VocabularyLabel("train"),
        VocabularyLabel("airplane"),
        VocabularyLabel("boat"),
        VocabularyLabel("selfie", "a selfie of a person"),
        VocabularyLabel("group photo", "a group of people posing together"),
        VocabularyLabel("baby"),
        VocabularyLabel("kids", "children"),
        VocabularyLabel("party", "a party with people"),
        VocabularyLabel("birthday", "a birthday celebration"),
        VocabularyLabel("wedding"),
        VocabularyLabel("concert"),
        VocabularyLabel("festival"),
        VocabularyLabel("fireworks"),
        VocabularyLabel("sports", "people playing sports"),
        VocabularyLabel("gym", "a gym with exercise equipment"),
        VocabularyLabel("pet", "a pet animal"),
        VocabularyLabel("dog"),
        VocabularyLabel("cat"),
        VocabularyLabel("bird"),
        VocabularyLabel("animal"),
        VocabularyLabel("food"),
        VocabularyLabel("drink", "a drink"),
        VocabularyLabel("dessert"),
        VocabularyLabel("cake"),
        VocabularyLabel("coffee"),
        VocabularyLabel("restaurant", "the inside of a restaurant"),
        VocabularyLabel("document", "a printed document"),
        VocabularyLabel("receipt", "a paper receipt"),
        VocabularyLabel("screenshot", "a screenshot of a phone screen"),
        VocabularyLabel("whiteboard", "a whiteboard with writing"),
        VocabularyLabel("book"),
        VocabularyLabel("poster"),
        VocabularyLabel("painting"),
        VocabularyLabel("handwriting", "handwritten notes"),
        VocabularyLabel("map", "a map"),
    )
}

/** A label's unit vector from the CLIP text model. */
class LabelVector(val name: String, val vector: FloatArray)

/** A label offered for a photo, with its cosine. */
data class Suggested(val name: String, val score: Float)

object TagSuggestions {
    /**
     * The best [max] labels for [photo] (a unit vector), each scoring at least [floor], best first (equal scores by name).
     * Labels in [skip] (lower-cased names the photo has already) are left out. A label whose vector is not the photo's
     * size is ignored.
     */
    fun rank(
        photo: FloatArray,
        labels: List<LabelVector>,
        skip: Set<String>,
        floor: Float = SuggestTuning.FLOOR,
        max: Int = SuggestTuning.MAX,
    ): List<Suggested> {
        val out = ArrayList<Suggested>()
        for (l in labels) {
            if (l.vector.size != photo.size || TagNames.key(l.name) in skip) continue
            var s = 0f
            for (i in photo.indices) s += photo[i] * l.vector[i]
            if (s >= floor) out += Suggested(l.name, s)
        }
        return out.sortedWith(compareByDescending<Suggested> { it.score }.thenBy { it.name }).take(max)
    }
}

/**
 * The vocabulary's vectors kept in one small file, so the text model runs once for all of them and not on every photo.
 * A file made for another model, vocabulary version or vector size, or one that is damaged, is not used (the vectors
 * are made again).
 */
object LabelCache {
    private const val MAGIC = 0x54474C56 // "TGLV"

    fun encode(modelId: String, version: Int, dim: Int, labels: List<LabelVector>): ByteArray {
        val body = ByteArrayOutputStream()
        DataOutputStream(body).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(version)
            out.writeUTF(modelId)
            out.writeInt(dim)
            out.writeInt(labels.size)
            for (l in labels) {
                out.writeUTF(l.name)
                for (x in l.vector) out.writeFloat(x)
            }
        }
        val bytes = body.toByteArray()
        val crc = CRC32().apply { update(bytes) }.value
        return bytes + ByteArray(8) { i -> (crc shr (56 - 8 * i)).toByte() }
    }

    /** The labels, or null when the file is not a cache for exactly this [modelId], [version] and [dim], or is damaged. */
    fun decode(bytes: ByteArray, modelId: String, version: Int, dim: Int): List<LabelVector>? {
        if (bytes.size < 8 + 4) return null
        val body = bytes.copyOf(bytes.size - 8)
        var stored = 0L
        for (i in 0 until 8) stored = (stored shl 8) or (bytes[bytes.size - 8 + i].toLong() and 0xff)
        if (CRC32().apply { update(body) }.value != stored) return null
        return try {
            DataInputStream(ByteArrayInputStream(body)).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != version || input.readUTF() != modelId || input.readInt() != dim) return null
                val n = input.readInt()
                if (n !in 0..MAX_LABELS) return null
                List(n) { LabelVector(input.readUTF(), FloatArray(dim) { input.readFloat() }) }
            }
        } catch (_: java.io.IOException) {
            null
        }
    }

    private const val MAX_LABELS = 1_000
}
