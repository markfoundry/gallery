package com.markfoundry.gallery.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LabelCacheTest {
    @Test
    fun aCountIsFormattedAndMeasuredOnceNoMatterHowManyFramesAskForIt() {
        var formatted = 0
        var measured = 0
        val cache = LabelCache(label = { formatted++; MapDots.label(it) }, measure = { measured++; "layout of $it" })
        val first = cache.of(42)
        repeat(5_000) { assertSame(first, cache.of(42)) }
        assertEquals("layout of 42", first)
        assertEquals(1, formatted)
        assertEquals(1, measured)
        assertEquals("layout of 1.2k", cache.of(1_204))
        assertEquals(2, formatted)
    }

    @Test
    fun aSinglePhotoHasNoLabel() {
        val cache = LabelCache(label = MapDots::label, measure = { it })
        assertNull(cache.of(1))
        assertNull(cache.of(0))
    }

    @Test
    fun theCacheStaysSmall() {
        var measured = 0
        val cache = LabelCache(label = MapDots::label, measure = { measured++; it }, limit = 50)
        for (count in 2..400) cache.of(count)
        // Past the limit it starts over rather than growing with every count ever seen.
        assertEquals("400", cache.of(400))
        assertEquals(true, cache.size <= 51)
    }
}
