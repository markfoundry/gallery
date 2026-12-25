package com.markfoundry.gallery.log

import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogTest {
    private val path = "/storage/emulated/0/DCIM/Camera/IMG_20260101_120000.jpg"

    @Test
    fun aThrowableIsDescribedWithoutItsMessage() {
        val text = Log.describe(FileNotFoundException("$path: open failed: ENOENT"))
        assertTrue(text, text.startsWith("java.io.FileNotFoundException at "))
        assertFalse(text, text.contains("IMG_2026"))
        assertFalse(text, text.contains("/storage"))
        assertFalse(text, text.contains("ENOENT"))
    }

    @Test
    fun theCausesAreNamedByClassOnly() {
        val error = IllegalStateException("outer $path", SecurityException("Permission Denial: content://media/external/images/media/42 $path"))
        val text = Log.describe(error)
        assertTrue(text, text.contains(", caused by java.lang.SecurityException"))
        assertFalse(text, text.contains("content://"))
        assertFalse(text, text.contains("Permission Denial"))
    }

    @Test
    fun aThrowableWithNoFramesAndNoCauseIsJustItsClass() {
        val error = RuntimeException("x").apply { stackTrace = emptyArray() }
        assertEquals("java.lang.RuntimeException", Log.describe(error))
    }

    @Test
    fun aCauseLoopEndsInsteadOfRunningForever() {
        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        val text = Log.describe(a)
        assertTrue(text, text.length < 600)
    }

    @Test
    fun debugAndVerboseAreSilentUntilTheAppSaysItIsDebuggable() {
        Log.debuggable = false
        assertEquals(0, Log.d("T", "m"))
        assertEquals(0, Log.v("T", "m"))
    }
}
