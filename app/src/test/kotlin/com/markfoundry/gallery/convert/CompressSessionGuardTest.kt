package com.markfoundry.gallery.convert

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Compress sheet's decoded picture (up to 64 megapixels) must not stay with the app in the background, where it made the
 * app the first one Android ends for memory (review 12-31, C6). The session needs a real Bitmap, so the wiring is pinned here.
 */
class CompressSessionGuardTest {
    @Test
    fun theSheetLetsGoOfThePictureWhenTheAppLeavesTheScreen() {
        val sheet = SourceScan.code(File(SourceScan.main, "ui/viewer/convert/CompressSheet.kt"))
        assertTrue("LifecycleEventEffect(Lifecycle.Event.ON_STOP) { session?.release() }" in sheet)
    }

    @Test
    fun aReleaseAskedDuringAnEstimateIsDoneWhenTheEstimateEnds() {
        val src = SourceScan.code(File(SourceScan.main, "convert/SingleCompressor.kt"))
        val release = src.substringAfter("fun release() {").substringBefore("override fun close()")
        assertTrue("the ask is noted before the lock is tried", release.indexOf("releaseAsked = true") in 0 until release.indexOf("mutex.tryLock()"))
        assertTrue("if (closed || releaseAsked) drop()" in src)
    }
}
