package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.cloud.library.ChunkSourceException
import com.markfoundry.gallery.backup.cloud.library.OpenWhy
import androidx.media3.common.PlaybackException
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        assertTrue("a video that played says so for the part", viewer.contains("CloudViewerModel.videoNotice(player.failure, player.unplayable, player.phoneFailed, facts.sizeBytes, part = player.renderedId == id)"))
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
        val error = video.substring(video.indexOf("override fun onPlayerError(")).substringBefore("override fun onVideoSizeChanged(")
        assertTrue("the player follows CloudVideoErrors.after: $error", error.contains("when (val step = CloudVideoErrors.after(fromPhone && id != null, error.errorCode, error)) {") &&
            error.contains("bind(id, allowMeteredNow, durationMs, phone = null, startMs = player.currentPosition.coerceAtLeast(0))") && error.contains("unplayable = step.unplayable") && error.contains("phoneFailed = true"))
        val viewer = source("ui/cloudlib/CloudViewer.kt")
        val settled = viewer.substring(viewer.indexOf("if (target !== HELD) {")).substringBefore("\n            }")
        assertTrue(settled, settled.indexOf("library.originals.onPhone(it)") in 0 until settled.indexOf("player.bind(playing,"))
        assertTrue(settled, settled.contains("player.bind(playing, playing != null && playing in allowed.value, phone = phone)"))
        val photo = viewer.substring(viewer.indexOf("page = PhotoPage.Opening(0, facts.sizeBytes)\n"))
        val askPhone = photo.indexOf("val phoneUri = library.originals.onPhone(id)\n        phoneUri?.let { uri -> decodePhone(context, uri, screenPx) }")
        assertTrue("the photo asks the phone before the bucket", askPhone in 0 until photo.indexOf("library.originals.photo(id, allow)"))
        assertTrue("decoded through the off-main helper", viewer.contains("private suspend fun decodePhone(context: android.content.Context, uri: String, screenPx: Int): ImageBitmap? = decodedOffMain {"))
        assertTrue("a phone copy that did not decode is said as such offline", photo.contains("phoneCopy = phoneUri != null"))
    }

    /**
     * docs/CLOUD_BACKUP.md 13.10: only a phone file that could not be READ (Media3's I/O codes) plays the bucket's copy; one the player cannot decode
     * stops with "cannot play" and asks the bucket nothing (the same bytes would fail the same way, and "damaged" would be wrong for a fine file).
     */
    @Test
    fun aPhoneFileThatCannotBeReadPlaysTheBucketsCopyAndOneThatCannotBeDecodedStops() {
        val reads = listOf(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
        )
        val decodes = listOf(
            PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        )
        for (code in reads) {
            assertEquals("$code", VideoStep.FromBucket, CloudVideoErrors.after(true, code, IOException("gone")))
            assertEquals("the bucket's own read error stops as before: $code", VideoStep.Stop(null, unplayable = false), CloudVideoErrors.after(false, code, IOException("x")))
        }
        for (code in decodes) {
            assertEquals("$code", VideoStep.Stop(null, unplayable = true), CloudVideoErrors.after(true, code, null))
            assertEquals("$code", VideoStep.Stop(null, unplayable = true), CloudVideoErrors.after(false, code, null))
        }
        val offline = ChunkSourceException(OpenWhy.OFFLINE)
        assertEquals("a part not saved says its reason", VideoStep.Stop(offline, unplayable = false), CloudVideoErrors.after(false, PlaybackException.ERROR_CODE_IO_UNSPECIFIED, IOException("load", offline)))
        val viewer = source("ui/cloudlib/CloudViewer.kt")
        assertTrue(viewer.contains("CloudViewerModel.videoNotice(player.failure, player.unplayable, player.phoneFailed, facts.sizeBytes, part = player.renderedId == id)"))
    }

    /** The phone's own photo is decoded on an I/O thread, never the caller's, and a file that fails in any way is no picture (the bucket's copy then). */
    @Test
    fun aPhoneFileIsDecodedOffTheCallersThreadAndAFailureIsNoPicture() = runBlocking {
        val caller = Thread.currentThread()
        val ran = decodedOffMain { Thread.currentThread() }
        assertTrue("ran on ${ran?.name}", ran != null && ran !== caller && ran.name.contains("DefaultDispatcher"))
        for (e in listOf(IOException("x"), IllegalArgumentException("x"), SecurityException("x"), IllegalStateException("x"))) {
            assertNull(e.javaClass.simpleName, decodedOffMain<String> { throw e })
        }
        assertNull(decodedOffMain<String> { throw OutOfMemoryError() })
        assertEquals("a", decodedOffMain { "a" })
    }
}
