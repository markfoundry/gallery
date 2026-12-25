package com.markfoundry.gallery.ml.cutout

import com.markfoundry.gallery.ml.ModelLoadException
import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Test

class CutoutFailureTest {
    @Test
    fun eachKindOfProblemHasItsOwnWords() {
        assertEquals(CutoutFailure.ANIMATED, CutoutFailure.of(AnimatedPictureException()))
        assertEquals(CutoutFailure.MODEL, CutoutFailure.of(ModelLoadException("no file")))
        assertEquals(CutoutFailure.MODEL, CutoutFailure.of(UnsatisfiedLinkError("no ort")))
        assertEquals(CutoutFailure.MEMORY, CutoutFailure.of(OutOfMemoryError()))
        assertEquals(CutoutFailure.UNREADABLE, CutoutFailure.of(FileNotFoundException()))
        assertEquals(CutoutFailure.UNREADABLE, CutoutFailure.of(IllegalStateException("bad header")))
    }
}
