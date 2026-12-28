package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.cloud.library.ChunkSourceException
import com.markfoundry.gallery.backup.cloud.library.OpenWhy
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertTrue("the same id after a hold is prepared again, not started over: $bind", bind.contains("if (held && id != null && id == loaded && (handle != null || fromPhone))") && bind.contains("player.prepare()"))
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

    /**
     * Saved copies (docs/CLOUD_BACKUP.md 13.9): a part of a video not saved on this phone, offline or on mobile data not allowed, fails at once and
     * says why (no spinner while ExoPlayer tries again); any other failure is tried again as before. Try again and the mobile data tap go on from where
     * it stopped.
     */
    @Test
    fun aPartNotSavedFailsAtOnceAndTryAgainGoesOnFromWhereItStopped() {
        for (why in OpenWhy.entries) {
            val atOnce = why == OpenWhy.OFFLINE || why == OpenWhy.NEEDS_METERED
            assertEquals(why.name, atOnce, CloudVideoErrors.atOnce(IOException("load", ChunkSourceException(why))))
        }
        assertFalse(CloudVideoErrors.atOnce(IOException("another")))
        assertFalse(CloudVideoErrors.atOnce(null))
        val video = source("ui/cloudlib/CloudVideo.kt")
        assertTrue("the player's loads use that rule", video.contains("ProgressiveMediaSource.Factory(CloudVideoSource.Factory(sources)).setLoadErrorHandlingPolicy(CloudLoadErrors)"))
        assertTrue(video.contains("if (CloudVideoErrors.atOnce(loadErrorInfo.exception)) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)"))
        val retry = video.substring(video.indexOf("fun retry()")).substringBefore("\n    }")
        assertTrue("prepared again where it stopped, not loaded again: $retry", retry.contains("player.prepare()") && !retry.contains("bind("))
        val allow = video.substring(video.indexOf("fun allowMetered(id: String)")).substringBefore("\n    }")
        assertTrue(allow, allow.contains("val at = if (loaded == id) player.currentPosition.coerceAtLeast(0) else 0") && allow.contains("startMs = at"))
        val viewer = source("ui/cloudlib/CloudViewer.kt")
        assertTrue(viewer.contains("NoticeAction.TRY_AGAIN -> player.retry()") && viewer.contains("if (facts.isVideo) player.allowMetered(id)"))
        assertTrue("a video that played says so for the part", viewer.contains("CloudViewerModel.noticeFor(f.why, f.refused, f.needBytes, true, facts.sizeBytes, part = player.renderedId == id)"))
    }

    /** Saved copies: a video or photo whose own file is on this phone is shown from it, asked off the main thread before the bucket. */
    @Test
    fun aFileOnThisPhoneIsShownFromThePhonesOwnFile() {
        assertTrue(CloudVideoPhone.plays("content://media/external/video/media/12"))
        for (other in listOf(null, "", "file:///sdcard/a.mp4", "https://example.com/a.mp4", "content://com.other.provider/a", "cloudvid://ab")) {
            assertFalse(other.toString(), CloudVideoPhone.plays(other))
        }
        val video = source("ui/cloudlib/CloudVideo.kt")
        val bind = video.substring(video.indexOf("fun bind(")).substringBefore("\n    }")
        assertTrue("only the media library's address is played from the phone, through a content source", bind.contains("if (CloudVideoPhone.plays(phone)) {") && bind.contains("ProgressiveMediaSource.Factory { ContentDataSource(app) }"))
        val error = video.substring(video.indexOf("override fun onPlayerError(")).substringBefore("failure = CloudViewerModel.chunkFailure(error)")
        assertTrue("a phone file that fails plays the bucket's copy from the same place: $error", error.contains("if (fromPhone && id != null) {") &&
            error.contains("bind(id, allowMeteredNow, durationMs, phone = null, startMs = player.currentPosition.coerceAtLeast(0))") && error.contains("return"))
        val viewer = source("ui/cloudlib/CloudViewer.kt")
        val settled = viewer.substring(viewer.indexOf("if (target !== HELD) {")).substringBefore("\n            }")
        assertTrue(settled, settled.indexOf("library.originals.onPhone(it)") in 0 until settled.indexOf("player.bind(playing,"))
        assertTrue(settled, settled.contains("player.bind(playing, playing != null && playing in allowed.value, phone = phone)"))
        val photo = viewer.substring(viewer.indexOf("page = PhotoPage.Opening(0, facts.sizeBytes)\n"))
        val askPhone = photo.indexOf("library.originals.onPhone(id)?.let { uri -> decodePhone(context, uri, screenPx) }")
        assertTrue("the photo asks the phone before the bucket", askPhone in 0 until photo.indexOf("library.originals.photo(id, allow)"))
        assertTrue("decoded off the main thread", viewer.contains("private suspend fun decodePhone(context: android.content.Context, uri: String, screenPx: Int): ImageBitmap? = withContext(Dispatchers.IO) {"))
    }
}
