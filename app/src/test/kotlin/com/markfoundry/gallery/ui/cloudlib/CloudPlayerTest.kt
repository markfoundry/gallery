package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The viewer while the screen goes off and comes back: the cloud player reads close to what is watched and nothing while the screen is off (ExoPlayer
 * itself buffers about 50 seconds ahead and goes on loading while paused), and a photo whose open was cut short opens again. ExoPlayer and the
 * lifecycle do not run on the JVM: the rules are read from the source, as the guards of the other players are.
 */
class CloudPlayerTest {
    private fun source(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)

    @Test
    fun thePlayerReadsOnlyAFewSecondsAhead() {
        assertTrue(CloudVideoBuffer.MAX_MS <= 15_000 && CloudVideoBuffer.MIN_MS <= CloudVideoBuffer.MAX_MS)
        assertTrue(CloudVideoBuffer.START_MS <= CloudVideoBuffer.MIN_MS && CloudVideoBuffer.RESTART_MS <= CloudVideoBuffer.MIN_MS)
        val text = source("ui/cloudlib/CloudVideo.kt")
        assertTrue(text.contains(".setBufferDurationsMs(CloudVideoBuffer.MIN_MS, CloudVideoBuffer.MAX_MS, CloudVideoBuffer.START_MS, CloudVideoBuffer.RESTART_MS)"))
        val builder = text.substring(text.indexOf("ExoPlayer.Builder(")).substringBefore(".build()")
        assertTrue("the player is built with that load control: $builder", builder.contains(".setLoadControl(loadControl)"))
    }

    /** The screen going off stops the player (its source let go of, its place kept); it is prepared again only when the page is asked again. */
    @Test
    fun theScreenGoingOffStopsThePlayerAndKeepsItsPlace() {
        val video = source("ui/cloudlib/CloudVideo.kt")
        val hold = video.substring(video.indexOf("fun hold()")).substringBefore("\n    }")
        assertTrue(hold, hold.contains("held = true") && hold.contains("player.pause()") && hold.contains("player.stop()"))
        val bind = video.substring(video.indexOf("fun bind(")).substringBefore("held = false\n        // The player lets go")
        assertTrue("the same id after a hold is prepared again, not started over: $bind", bind.contains("if (held && id != null && id == loaded && handle != null)") && bind.contains("player.prepare()"))
        val viewer = source("ui/cloudlib/CloudViewer.kt")
        assertTrue(Regex("""LifecycleEventEffect\(Lifecycle\.Event\.ON_STOP\) \{\s*started\.value = false\s*player\.hold\(\)""").containsMatchIn(viewer))
    }

    /**
     * Going to the background closes the visit's session, so a photo still opening ends as CLOSED, which says nothing: without a new try it stayed on
     * its "Opening" pill. Each return to the screen after it went off asks again for a photo that is not open yet, and nothing is asked while it is off.
     */
    @Test
    fun aPhotoWhoseOpenWasCutShortByTheScreenGoingOffOpensWhenItComesBack() {
        val viewer = source("ui/cloudlib/CloudViewer.kt")
        assertTrue(Regex("""LifecycleEventEffect\(Lifecycle\.Event\.ON_START\) \{\s*if \(!started\.value\) \{\s*started\.value = true\s*returns\+\+""").containsMatchIn(viewer))
        assertTrue("the open re-runs on each return", viewer.contains("LaunchedEffect(id, allow, tries, isCurrent, facts.lost, returns) {"))
        assertTrue("and opens nothing while the screen is off", viewer.contains("if (!isCurrent || image != null || !awake()) return@LaunchedEffect"))
        assertTrue("the page is given the count", viewer.contains("CloudPhotoPage(library, loader, id, facts, isCurrent, allow, returns, awake,"))
    }
}
