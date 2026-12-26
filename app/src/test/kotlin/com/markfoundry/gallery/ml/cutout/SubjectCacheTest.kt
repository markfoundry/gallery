package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SubjectCacheTest {
    private fun result() = CutoutResult(10, 10, FloatArray(CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE), 1f, 0.5f)
    private val a = SubjectKey(1, 100, 5000)

    @Test
    fun aPhotoIsFoundByItsIdItsModifiedTimeAndItsSize() {
        val c = SubjectCache()
        val r = result()
        c.putPass1(a, r)
        assertSame(r, c.pass1(a))
        assertNull("another photo", c.pass1(SubjectKey(2, 100, 5000)))
        assertNull("edited since", c.pass1(SubjectKey(1, 101, 5000)))
        assertNull("replaced by a file of another size", c.pass1(SubjectKey(1, 100, 5001)))
    }

    @Test
    fun theLeastRecentlyUsedPhotoGoesWhenTheFourthComesIn() {
        val c = SubjectCache(capacity = 3)
        val keys = (1L..4L).map { SubjectKey(it, 1, 1) }
        c.putPass1(keys[0], result())
        c.putPass1(keys[1], result())
        c.putPass1(keys[2], result())
        c.pass1(keys[0]) // looked at again: now the newest
        c.putPass1(keys[3], result())
        assertEquals(3, c.size)
        assertNotNull(c.pass1(keys[0]))
        assertNull("the one nobody asked about", c.pass1(keys[1]))
        assertNotNull(c.pass1(keys[2]))
        assertNotNull(c.pass1(keys[3]))
    }

    @Test
    fun aPickedSubjectIsKeptPerPhotoAndPerPart() {
        val c = SubjectCache()
        c.putPass1(a, result())
        val one = result()
        val two = result()
        c.putSubject(a, 1, one)
        c.putSubject(a, 2, two)
        assertSame(one, c.subject(a, 1))
        assertSame(two, c.subject(a, 2))
        assertNull(c.subject(a, 3))
        assertNull("a photo that is not cached holds no picks", c.subject(SubjectKey(9, 1, 1), 1))
    }

    @Test
    fun aPhotoHoldsAFewPicksAndDropsTheOldestOfThem() {
        val c = SubjectCache(picksPerPhoto = 2)
        c.putPass1(a, result())
        c.putSubject(a, 1, result())
        c.putSubject(a, 2, result())
        c.subject(a, 1)
        c.putSubject(a, 3, result())
        assertNotNull(c.subject(a, 1))
        assertNull(c.subject(a, 2))
        assertNotNull(c.subject(a, 3))
    }

    @Test
    fun aNewAnswerForAPhotoReplacesItsPicks() {
        val c = SubjectCache()
        c.putPass1(a, result())
        c.putSubject(a, 1, result())
        c.putPass1(a, result())
        assertNull(c.subject(a, 1))
    }

    @Test
    fun clearEmptiesEverything() {
        val c = SubjectCache()
        c.putPass1(a, result())
        c.putSubject(a, 1, result())
        c.clear()
        assertEquals(0, c.size)
        assertNull(c.pass1(a))
        assertNull(c.subject(a, 1))
    }
}
