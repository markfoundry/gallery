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

    @Test
    fun theAppsOwnVersionOfAFileIsPartOfItsKey() {
        val c = SubjectCache()
        val r = result()
        c.putPass1(SubjectKey(1, 100, 5000, version = 0), r)
        assertNull("rotated by the app: same size, same time, a new version", c.pass1(SubjectKey(1, 100, 5000, version = 1)))
        assertSame(r, c.pass1(SubjectKey(1, 100, 5000, version = 0)))
    }

    @Test
    fun anAnswerMadeOnAPictureOfAnotherShapeIsAMiss() {
        val c = SubjectCache()
        val r = CutoutResult(1600, 1200, FloatArray(CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE), 1f, 0.5f)
        c.putPass1(a, r)
        assertSame(r, c.pass1(a, 1600, 1200))
        assertNull("the photo was turned a quarter: 1200 x 1600 now", c.pass1(a, 1200, 1600))
        assertNull(c.pass1(a, 1600, 1199))
    }

    @Test
    fun keepingTheSameAnswerAgainKeepsItsPickedSubjects() {
        val c = SubjectCache()
        val r = result()
        c.putPass1(a, r)
        c.putSubject(a, 2, result())
        c.putPass1(a, r)
        assertNotNull(c.subject(a, 2))
        c.putPass1(a, result())
        assertNull("a new answer starts again", c.subject(a, 2))
    }

    @Test
    fun forgetTakesAPhotoOutWhateverItsKeyAndRetainKeepsWhatItIsTold() {
        val c = SubjectCache()
        c.putPass1(SubjectKey(1, 1, 1, 0), result())
        c.putPass1(SubjectKey(1, 2, 1, 0), result())
        c.putPass1(SubjectKey(1, 1, 1, 7), result())
        c.putPass1(SubjectKey(2, 1, 1, 0), result())
        c.forget(1)
        assertEquals(1, c.size)
        assertNotNull(c.pass1(SubjectKey(2, 1, 1, 0)))
        c.putPass1(SubjectKey(3, 1, 1, 0), result())
        c.retain { it.id == 3L }
        assertEquals(1, c.size)
        assertNull(c.pass1(SubjectKey(2, 1, 1, 0)))
    }
}
