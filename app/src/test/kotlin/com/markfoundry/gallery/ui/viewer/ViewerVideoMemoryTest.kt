package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The viewer's player in a stopped app: ExoPlayer's own buffer for a file on the phone is about 33 MB, kept with the
 * decoders for as long as the video is loaded, and a stopped app that holds them is the first the system ends for memory.
 */
class ViewerVideoMemoryTest {
    private val page = SourceScan.code(SourceScan.files().first { it.first == "ui/viewer/VideoPage.kt" }.second)

    @Test
    fun thePlayerReadsOnlyAFewSecondsAndAFewMegabytesAhead() {
        assertTrue(ViewerVideoBuffer.TARGET_BYTES <= 16 * 1024 * 1024)
        assertTrue(ViewerVideoBuffer.MAX_MS <= 10_000 && ViewerVideoBuffer.MIN_MS <= ViewerVideoBuffer.MAX_MS)
        // ExoPlayer refuses a start or restart lead longer than the least it keeps.
        assertTrue(ViewerVideoBuffer.START_MS <= ViewerVideoBuffer.MIN_MS && ViewerVideoBuffer.RESTART_MS <= ViewerVideoBuffer.MIN_MS)
        val builder = page.substring(page.indexOf("ExoPlayer.Builder(")).substringBefore(".also {")
        assertTrue(builder, builder.contains(".setLoadControl("))
        assertTrue(builder, builder.contains(".setBufferDurationsMs(ViewerVideoBuffer.MIN_MS, ViewerVideoBuffer.MAX_MS, ViewerVideoBuffer.START_MS, ViewerVideoBuffer.RESTART_MS)"))
        assertTrue(builder, builder.contains(".setTargetBufferBytes(ViewerVideoBuffer.TARGET_BYTES)"))
    }

    @Test
    fun aStoppedAppStopsThePlayerAndComingBackPreparesItAgain() {
        val sleep = page.substring(page.indexOf("fun sleep()")).substringBefore("\n    }")
        assertTrue(sleep, sleep.contains("player?.stop()"))
        val wake = page.substring(page.indexOf("fun wake()")).substringBefore("\n    }")
        assertTrue(wake, wake.contains("if (loadedId != null && !failed) player?.prepare()"))
        // On stop, not on every pause: a pause alone keeps the player ready.
        val remembered = page.substring(page.indexOf("fun rememberViewerVideo(")).substringBefore("\n}")
        assertTrue(remembered, remembered.contains("LifecycleStartEffect(video)") && remembered.contains("video.wake()") && remembered.contains("onStopOrDispose { video.sleep() }"))
    }
}
