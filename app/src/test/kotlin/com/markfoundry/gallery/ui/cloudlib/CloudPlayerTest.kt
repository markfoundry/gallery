package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkSourceException
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import androidx.media3.common.PlaybackException
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
        assertTrue("the page is given the count", viewer.contains("CloudPhotoPage(library, loader, id, facts, isCurrent, onScreen, allow, returns, awake,"))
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
        assertTrue("only the media library's address is played from the phone, through a content source", bind.contains("if (flags.fromPhone) {") && bind.contains("ProgressiveMediaSource.Factory { ContentDataSource(app) }"))
        val error = video.substring(video.indexOf("override fun onPlayerError(")).substringBefore("override fun onVideoSizeChanged(")
        assertTrue("the player follows VideoFlags.after: $error", error.contains("val next = flags.after(error.errorCode, error)") &&
            error.contains("bind(id, allowMeteredNow, durationMs, phone = null, startMs = player.currentPosition.coerceAtLeast(0), then = next.flags)") && error.contains("flags = next.flags"))
        val viewer = source("ui/cloudlib/CloudViewer.kt")
        assertTrue("the settled page's video asks the phone first", viewer.contains("bindEach(snapshotFlow { if (!started.value) HELD else video?.takeUnless { veil.covers(it, isPrivate) } }, library.originals::onPhone) { playing, phone ->\n                player.bind(playing, playing != null && playing in allowed.value, phone = phone)"))
        val photo = viewer.substring(viewer.indexOf("page = PhotoPage.Opening(0, facts.sizeBytes)\n"))
        val askPhone = photo.indexOf("val phoneUri = library.originals.onPhone(id)\n        phoneUri?.let { uri -> decodePhone(context, uri, screenPx) }")
        assertTrue("the photo asks the phone before the bucket", askPhone in 0 until photo.indexOf("library.originals.photo(id, allow)"))
        assertTrue("decoded through the off-main helper", viewer.contains("private suspend fun decodePhone(context: android.content.Context, uri: String, screenPx: Int): ImageBitmap? = decodedOffMain {"))
        assertTrue("a phone copy that did not decode is said as such offline", photo.contains("phoneCopy = phoneUri != null"))
    }

    /**
     * docs/CLOUD_BACKUP.md 13.10 (review of 29 Dec): only a failure of the file's own format (parsing, decoding the stream) is "cannot play", from
     * the phone or the bucket, and asks the bucket nothing; anything else from the phone's file (I/O, a decoder the phone could not make or took back,
     * the audio track, the rest) plays the bucket's copy from the same place, and from the bucket stops with no reason of the source's.
     */
    @Test
    fun onlyAFormatTheFileHasIsCannotPlayAndAnythingElseFromThePhonePlaysTheBucketsCopy() {
        val format = listOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )
        val other = listOf(
            PlaybackException.ERROR_CODE_UNSPECIFIED, PlaybackException.ERROR_CODE_TIMEOUT, PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED, PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
            PlaybackException.ERROR_CODE_DRM_UNSPECIFIED, PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED,
        )
        val phone = VideoFlags.bound("content://media/external/video/media/12")
        val bucket = VideoFlags.bound(null)
        assertTrue(phone.fromPhone)
        assertFalse(bucket.fromPhone)
        for (code in format) {
            assertTrue("$code", CloudVideoErrors.isFormat(code))
            assertEquals("$code", VideoNext(phone.copy(failed = true, unplayable = true), fromBucket = false), phone.after(code, null))
            assertEquals("$code", VideoNext(bucket.copy(failed = true, unplayable = true), fromBucket = false), bucket.after(code, null))
        }
        for (code in other) {
            assertFalse("$code", CloudVideoErrors.isFormat(code))
            assertEquals("$code", VideoNext(VideoFlags(fromPhone = false, phoneFailed = true), fromBucket = true), phone.after(code, IOException("x")))
            assertEquals("the bucket's own stops, no reason of the source's: $code", VideoNext(bucket.copy(failed = true), fromBucket = false), bucket.after(code, IOException("x")))
        }
        val offline = ChunkSourceException(OpenWhy.OFFLINE)
        assertEquals("a part not saved says its reason", VideoNext(bucket.copy(failed = true, failure = offline), false), bucket.after(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, IOException("load", offline)))
        val viewer = source("ui/cloudlib/CloudViewer.kt")
        assertTrue(viewer.contains("CloudViewerModel.videoNotice(player.failure, player.unplayable, player.phoneFailed, facts.sizeBytes, part = player.renderedId == id)"))
    }

    /**
     * The phone's file failing then the bucket's being offline: the flags the fallback binds with keep "the phone's did not play" through the bind,
     * so the page says the phone's copy cannot be played (not "not saved"); Try again keeps it; a new video starts clean.
     */
    @Test
    fun theFallbackKeepsThePhonesFailureThroughItsBindAndTheNoticeSaysSo() {
        val phone = VideoFlags.bound("content://media/external/video/media/12")
        val next = phone.after(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, IOException("gone"))
        assertTrue(next.fromBucket)
        assertTrue("bound with the error's flags", next.flags.phoneFailed && !next.flags.fromPhone)
        val stopped = next.flags.after(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, IOException("load", ChunkSourceException(OpenWhy.OFFLINE))).flags
        assertTrue(stopped.failed && stopped.phoneFailed)
        assertEquals(CloudViewerText.PHONE_VIDEO_OFFLINE, CloudViewerModel.videoNotice(stopped.failure, stopped.unplayable, stopped.phoneFailed, 1, part = false)!!.text)
        assertEquals("Try again keeps where it plays from", VideoFlags(fromPhone = false, phoneFailed = true), stopped.again())
        assertEquals("a new video starts clean", VideoFlags(), VideoFlags.bound(null))
        assertFalse("an address of another app is not played from the phone", VideoFlags.bound("content://com.other/a").fromPhone)
        val video = source("ui/cloudlib/CloudVideo.kt")
        assertTrue("the player binds with exactly those flags", video.contains("then = next.flags)") && video.contains("flags = then ?: VideoFlags.bound(phone)"))
    }

    /**
     * Review of 29 Dec: a page covered while its phone file is being asked is never bound (a private video did not start for a moment behind its
     * cover): the next target drops the old one. A held player is left as it is.
     */
    @Test
    fun aPageCoveredWhileItsPhoneFileIsAskedIsNeverBound() = runBlocking {
        val targets = kotlinx.coroutines.flow.MutableStateFlow<Any?>("v")
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<String?>()
        val calledOff = CompletableDeferred<Unit>()
        val binds = java.util.concurrent.CopyOnWriteArrayList<Pair<String?, String?>>()
        val job = launch(Dispatchers.Default) {
            val onPhone: suspend (String) -> String? = {
                asked.complete(Unit)
                try {
                    answer.await()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    calledOff.complete(Unit)
                    throw e
                }
            }
            bindEach(targets, onPhone) { playing, phone -> binds += playing to phone }
        }
        asked.await()
        targets.value = null
        // The cover came during the wait: the covered page's ask is called off before the phone answers.
        withTimeout(5_000) { calledOff.await() }
        answer.complete("content://media/external/video/media/1")
        withTimeout(5_000) { while (binds.isEmpty()) delay(10) }
        delay(100)
        assertEquals("only the cover's empty bind", listOf<Pair<String?, String?>>(null to null), binds.toList())
        targets.value = HELD
        delay(100)
        assertEquals("held: nothing bound", 1, binds.size)
        job.cancel()
    }

    /**
     * Review of 29 Dec: the bucket's source gives a reason for every failure of its own, damage included, so a stop with none is a failure inside
     * the player (a decoder, an audio track): "could not be played just now" with Try again, from the bucket and after a fine phone file fell back
     * to it and failed the same way. The words for damage only when the source says damage.
     */
    @Test
    fun aFailureInsideThePlayerIsNotDamageAndCanBeTriedAgain() {
        fun notice(f: VideoFlags) = CloudViewerModel.videoNotice(f.failure, f.unplayable, f.phoneFailed, sizeBytes = 1, part = false)!!
        val inside = listOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED, PlaybackException.ERROR_CODE_UNSPECIFIED,
            PlaybackException.ERROR_CODE_REMOTE_ERROR, PlaybackException.ERROR_CODE_TIMEOUT, PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        )
        val phone = VideoFlags.bound("content://media/external/video/media/12")
        for (code in inside) {
            val error = IllegalStateException("decoder")
            val bucket = VideoFlags.bound(null).after(code, error)
            assertFalse("$code", bucket.fromBucket)
            assertEquals("$code", ViewerNotice(CloudViewerText.NOT_PLAYED_NOW, NoticeAction.TRY_AGAIN), notice(bucket.flags))
            val fell = phone.after(code, error)
            assertTrue("$code", fell.fromBucket)
            val same = fell.flags.after(code, error)
            assertEquals("a fine phone file that fell back and failed the same way: $code", ViewerNotice(CloudViewerText.NOT_PLAYED_NOW, NoticeAction.TRY_AGAIN), notice(same.flags))
            assertEquals("Try again clears it and plays the bucket's copy again: $code", VideoFlags(phoneFailed = true), same.flags.again())
        }
        val damaged = VideoFlags.bound(null).after(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, IOException("load", ChunkSourceException(OpenWhy.DAMAGED)))
        assertEquals("damage only when the source says so", ViewerNotice(CloudViewerText.DAMAGED), notice(damaged.flags))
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
