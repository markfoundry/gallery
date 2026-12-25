package com.markfoundry.gallery.domain

import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagSuggestTest {
    private val dim = 8

    /** A unit vector pointing mostly along axis [axis] with a little [other]: cosine to the pure axis is about [along]. */
    private fun unit(axis: Int, along: Float = 1f, other: Int = (axis + 1) % dim): FloatArray {
        val v = FloatArray(dim)
        v[axis] = along
        v[other] = sqrt(1f - along * along)
        return v
    }

    private fun label(name: String, axis: Int) = LabelVector(name, unit(axis))

    private val labels = listOf(label("beach", 0), label("sunset", 1), label("food", 2), label("dog", 3), label("document", 4))

    // --- Ranking ---

    @Test
    fun theTopThreeAboveTheFloorBestFirst() {
        // Close to beach, then sunset, then dog, then food; document is orthogonal.
        val photo = FloatArray(dim).also { it[0] = 0.8f; it[1] = 0.5f; it[3] = 0.3f; it[2] = 0.1f }.let { v -> val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat(); FloatArray(dim) { v[it] / n } }
        val got = TagSuggestions.rank(photo, labels, emptySet(), floor = 0.05f)
        assertEquals(listOf("beach", "sunset", "dog"), got.map { it.name })
        assertTrue(got[0].score > got[1].score && got[1].score > got[2].score)
    }

    @Test
    fun nothingBelowTheFloorIsOffered() {
        val photo = unit(0, along = 0.2f, other = 5)
        assertTrue(TagSuggestions.rank(photo, labels, emptySet(), floor = 0.25f).isEmpty())
        // The floor itself counts.
        val exactly = TagSuggestions.rank(unit(0), labels, emptySet(), floor = 1f)
        assertEquals(listOf("beach"), exactly.map { it.name })
    }

    @Test
    fun whatThePhotoAlreadyHasIsNotOffered() {
        val photo = unit(0, along = 0.9f, other = 1)
        val got = TagSuggestions.rank(photo, labels, setOf("beach"), floor = 0.1f)
        assertTrue(got.none { it.name == "beach" })
        assertEquals("sunset", got.first().name)
        // Compared without regard to case: the tag on the photo is "Beach".
        assertTrue(TagSuggestions.rank(photo, labels, setOf(TagNames.key("Beach")), floor = 0.1f).none { it.name == "beach" })
    }

    @Test
    fun atMostThreeAndTiesGoByName() {
        val same = listOf("b", "a", "c", "d").map { LabelVector(it, unit(0)) }
        val got = TagSuggestions.rank(unit(0), same, emptySet(), floor = 0.5f)
        assertEquals(listOf("a", "b", "c"), got.map { it.name })
        assertEquals(SuggestTuning.MAX, got.size)
    }

    @Test
    fun aVectorOfTheWrongSizeOffersNothing() {
        assertTrue(TagSuggestions.rank(FloatArray(3), labels, emptySet(), floor = 0f).isEmpty())
    }

    @Test
    fun theDefaultsCutAtTheFloorAndAtTheMaximumWhateverTheirValues() {
        // The tuning is UNVERIFIED on real photos (docs/TAGS.md) and will change: this holds for any value.
        val above = TagSuggestions.rank(unit(0, along = SuggestTuning.FLOOR + 0.02f, other = 5), labels, emptySet())
        assertEquals(listOf("beach"), above.map { it.name })
        assertTrue(TagSuggestions.rank(unit(0, along = SuggestTuning.FLOOR - 0.02f, other = 5), labels, emptySet()).isEmpty())
        val many = (1..SuggestTuning.MAX + 3).map { LabelVector("l$it", unit(0)) }
        assertEquals(SuggestTuning.MAX, TagSuggestions.rank(unit(0), many, emptySet()).size)
    }

    // --- The vocabulary ---

    @Test
    fun theVocabularyIsAboutSixtyDistinctEverydayLabels() {
        val names = TagVocabulary.LABELS.map { it.name }
        assertTrue("size ${names.size}", names.size in 55..65)
        assertEquals(names.size, names.map { TagNames.key(it) }.toSet().size)
        assertTrue(names.all { it == TagNames.clean(it) && it == it.lowercase() && it.length <= TagNames.MAX })
        assertTrue(TagVocabulary.LABELS.all { it.phrase.isNotBlank() })
        for (needed in listOf("beach", "food", "document", "receipt", "screenshot", "pet", "sunset")) assertTrue(needed, needed in names)
    }

    // --- The cache of label vectors ---

    private val modelId = "583fd1110a514667812fee7d684952aaf82a99b959760c8d7dca7e0ab9839299"

    @Test
    fun theCachedVectorsComeBackExactly() {
        val bytes = LabelCache.encode(modelId, 1, dim, labels)
        val back = LabelCache.decode(bytes, modelId, 1, dim)
        assertNotNull(back)
        assertEquals(labels.map { it.name }, back!!.map { it.name })
        for (i in labels.indices) assertTrue(labels[i].vector.contentEquals(back[i].vector))
    }

    @Test
    fun aCacheForAnotherModelVersionOrSizeIsNotUsed() {
        val bytes = LabelCache.encode(modelId, 1, dim, labels)
        assertNull(LabelCache.decode(bytes, "another", 1, dim))
        assertNull(LabelCache.decode(bytes, modelId, 2, dim))
        assertNull(LabelCache.decode(bytes, modelId, 1, dim + 1))
    }

    @Test
    fun aDamagedCacheIsNotUsed() {
        val bytes = LabelCache.encode(modelId, 1, dim, labels)
        assertNull(LabelCache.decode(bytes.copyOf(bytes.size - 3), modelId, 1, dim))
        assertNull(LabelCache.decode(ByteArray(0), modelId, 1, dim))
        val flipped = bytes.copyOf().also { it[bytes.size / 2] = (it[bytes.size / 2].toInt() xor 0x40).toByte() }
        assertNull(LabelCache.decode(flipped, modelId, 1, dim))
        assertNull(LabelCache.decode("not a cache at all".toByteArray(), modelId, 1, dim))
    }
}
