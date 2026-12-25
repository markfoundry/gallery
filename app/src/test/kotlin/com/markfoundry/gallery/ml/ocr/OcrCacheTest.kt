package com.markfoundry.gallery.ml.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class OcrCacheTest {
    private fun result(text: String) = OcrResult(listOf(OcrLine(text, Quad(com.markfoundry.gallery.ml.Pt(0f, 0f), com.markfoundry.gallery.ml.Pt(1f, 0f), com.markfoundry.gallery.ml.Pt(1f, 1f), com.markfoundry.gallery.ml.Pt(0f, 1f)), 0.9f)))

    @Test
    fun aPhotoComesBackWhileItIsUnchanged() {
        val cache = OcrCache(capacity = 4)
        val r = result("hello")
        cache.put(7L, 100L, r)
        assertSame(r, cache.get(7L, 100L))
    }

    @Test
    fun aPhotoEditedSinceIsNotServedFromTheOldRead() {
        val cache = OcrCache(capacity = 4)
        cache.put(7L, 100L, result("old"))
        assertNull(cache.get(7L, 101L))
    }

    @Test
    fun theLeastRecentlyUsedPhotoGoesFirst() {
        val cache = OcrCache(capacity = 2)
        cache.put(1L, 1L, result("a"))
        cache.put(2L, 1L, result("b"))
        cache.get(1L, 1L) // a is now the most recent
        cache.put(3L, 1L, result("c"))
        assertNull(cache.get(2L, 1L))
        assertEquals("a", cache.get(1L, 1L)?.text)
        assertEquals("c", cache.get(3L, 1L)?.text)
    }

    @Test
    fun aPhotoWithNoTextIsRememberedToo() {
        val cache = OcrCache(capacity = 2)
        cache.put(1L, 1L, OcrResult(emptyList()))
        assertEquals(true, cache.get(1L, 1L)?.isEmpty)
    }

    @Test
    fun clearForgetsEverything() {
        val cache = OcrCache(capacity = 2)
        cache.put(1L, 1L, result("a"))
        cache.clear()
        assertNull(cache.get(1L, 1L))
    }
}
