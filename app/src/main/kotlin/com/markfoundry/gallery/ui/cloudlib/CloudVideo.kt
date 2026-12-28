package com.markfoundry.gallery.ui.cloudlib

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem as PlayerItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.markfoundry.gallery.backup.cloud.library.ChunkSource
import com.markfoundry.gallery.backup.cloud.library.ChunkSourceException
import com.markfoundry.gallery.backup.cloud.library.CloudLibrary
import com.markfoundry.gallery.backup.cloud.library.OpenWhy
import com.markfoundry.gallery.backup.cloud.library.VideoHandle
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/** A read at a position past the end of the file (a seek the file cannot satisfy). */
class PositionOutOfRangeException : IOException("the position is past the end of the file")

/**
 * What the cloud video source does with the numbers a player asks for, over a [ChunkSource] and with no Media3 type, so it is tested on the JVM. The
 * player opens and closes its source on every seek (each open is a new window of the same file); none of that ends the video. [open] asks the source
 * for the file's authenticated length once, answers what is left from the position (or the part asked for), and [read] gives bytes at the running
 * position until that is used up. The file ending before the length it carries is damage, never a short file; a failure of the source passes as it is
 * (an interrupted wait stays an [java.io.InterruptedIOException]).
 */
class ChunkReading(private val source: ChunkSource) {
    private var position = 0L
    private var remaining = 0L
    private var opened = false

    /** The authenticated length of the file once [open] has answered, else -1. */
    var length = -1L
        private set

    /** Opens at [from] for [requested] bytes ([UNSET]: to the end of the file); returns how many bytes this open will deliver. */
    fun open(from: Long, requested: Long): Long {
        require(from >= 0) { "negative position" }
        val total = source.open()
        length = total
        if (from > total) throw PositionOutOfRangeException()
        val left = total - from
        position = from
        remaining = if (requested == UNSET) left else min(requested, left)
        opened = true
        return remaining
    }

    /** Up to [count] bytes into [buffer] at [offset]; 0 for a request of none, [END] when this open has delivered what it was to. */
    fun read(buffer: ByteArray, offset: Int, count: Int): Int {
        if (count == 0) return 0
        if (!opened) throw IOException("the video is not open")
        if (remaining <= 0L) return END
        val n = source.read(position, buffer, offset, min(count.toLong(), remaining).toInt())
        // The source answers the end of the file as -1; the length said there was more, so a short file is a damaged one.
        if (n < 0) throw ChunkSourceException(OpenWhy.DAMAGED)
        position += n
        remaining -= n
        return n
    }

    fun close() {
        opened = false
    }

    companion object {
        /** Media3's `C.RESULT_END_OF_INPUT` and `C.LENGTH_UNSET`, kept here so this class needs no Media3 type. */
        const val END = -1
        const val UNSET = -1L
    }
}

/**
 * How far ahead the cloud player reads, in milliseconds of video: at least [MIN_MS] and at most [MAX_MS] ahead of the playhead, [START_MS] before
 * playback starts and [RESTART_MS] after it waited for data. A chunk is 1 MiB and a window 4 of them, so this is a window or two for most phone videos.
 */
object CloudVideoBuffer {
    const val MIN_MS = 4_000
    const val MAX_MS = 10_000
    const val START_MS = 1_000
    const val RESTART_MS = 2_000
}

/**
 * What the player does with a failure to load (docs/CLOUD_BACKUP.md 13.9): a part not saved on this phone while it is offline, or on mobile data
 * not allowed, fails at once (the engine says so in under a second), so the page says why instead of a spinner while ExoPlayer tries again; what
 * was loaded before it still plays. Any other failure is tried again as ExoPlayer does.
 */
object CloudVideoErrors {
    fun atOnce(error: Throwable?): Boolean = CloudViewerModel.chunkFailure(error)?.why.let { it == OpenWhy.OFFLINE || it == OpenWhy.NEEDS_METERED }

    /** A failure to read the file: Media3's I/O codes (`PlaybackException.ERROR_CODE_IO_*`, 2000 to 2999), not its parsing or decoding ones. */
    fun isRead(errorCode: Int): Boolean = errorCode in 2000..2999

    /**
     * What the player does after [error] (its [errorCode]): the phone's own file that could not be read (it went or changed) plays from the bucket
     * at the same place; anything else stops with its reason. A decoding or format failure is the file's own, from the phone or checked from the
     * bucket: it is "cannot play", never damage, and the bucket is not asked for the same bytes again.
     */
    fun after(fromPhone: Boolean, errorCode: Int, error: Throwable?): VideoStep {
        if (fromPhone && isRead(errorCode)) return VideoStep.FromBucket
        val failure = CloudViewerModel.chunkFailure(error)
        return VideoStep.Stop(failure, unplayable = failure == null && !isRead(errorCode))
    }
}

/** What the cloud player does after an error ([CloudVideoErrors.after]). */
sealed interface VideoStep {
    data object FromBucket : VideoStep

    data class Stop(val failure: ChunkSourceException?, val unplayable: Boolean) : VideoStep
}

/** The phone's own file of a video (docs/CLOUD_BACKUP.md 13.9): only a content address of the phone's media library is played from the phone. */
object CloudVideoPhone {
    fun plays(uri: String?): Boolean = uri != null && uri.startsWith("content://media/")
}

@androidx.annotation.OptIn(UnstableApi::class)
private object CloudLoadErrors : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (CloudVideoErrors.atOnce(loadErrorInfo.exception)) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
}

/** The sources of the videos that are open: a handle's address to its [ChunkSource]. The player asks for its source by the address it was given. */
class CloudVideoSources {
    private val sources = ConcurrentHashMap<String, ChunkSource>()

    fun add(handle: VideoHandle) {
        sources[handle.uri] = handle.source
    }

    fun remove(handle: VideoHandle) {
        sources.remove(handle.uri)
    }

    fun find(uri: String): ChunkSource? = sources[uri]

    companion object {
        const val SCHEME = "cloudvid"
    }
}

/**
 * Plays an original from the bucket in ExoPlayer: `cloudvid://<session>` is the media address, and the bytes come only from the handle's
 * [ChunkSource], which decrypts and checks the chunks a read touches. No other source is used, and the address is refused unless it names a video
 * that is open: the default source (http, udp) is not in this one. Use with `ProgressiveMediaSource.Factory(CloudVideoSource.Factory(sources))`.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class CloudVideoSource(private val sources: CloudVideoSources) : BaseDataSource(true) {
    private var reading: ChunkReading? = null
    private var uri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        if (dataSpec.uri.scheme != CloudVideoSources.SCHEME) throw IOException("not a cloud video address")
        val source = sources.find(dataSpec.uri.toString()) ?: throw IOException("that video is not open")
        val r = ChunkReading(source)
        val deliver = try {
            r.open(dataSpec.position, dataSpec.length)
        } catch (e: PositionOutOfRangeException) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        reading = r
        uri = dataSpec.uri
        transferStarted(dataSpec)
        return deliver
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val r = reading ?: throw IOException("the video is not open")
        val n = r.read(buffer, offset, length)
        if (n > 0) bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        reading?.close()
        reading = null
        if (uri != null) {
            uri = null
            transferEnded()
        }
    }

    class Factory(private val sources: CloudVideoSources) : DataSource.Factory {
        override fun createDataSource(): DataSource = CloudVideoSource(sources)
    }
}

/**
 * The viewer's one player, reading through [CloudVideoSource]: the original is decrypted as ExoPlayer reads it, a chunk at a time, into the engine's
 * own cache, with a client of its own per video that is closed with the handle. Only the settled page's video is loaded. A failure of the source
 * (a chunk that does not pass its check, an offline phone, mobile data not allowed) ends playback with its reason in [failure]; what played stays played.
 * A video whose own file is on this phone plays from that file ([ContentDataSource], a content address of the media library only), asking nothing of
 * the bucket; if that file cannot be read, the bucket's copy plays from the same place (a format the player cannot decode stops, the bucket not asked).
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Stable
class CloudPlayer(context: Context, private val library: CloudLibrary) {
    private val app = context.applicationContext
    private val sources = CloudVideoSources()

    /** A short read-ahead (ExoPlayer's own is about 50 seconds): what is loaded stays close to what is watched, on mobile data too. */
    private val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(CloudVideoBuffer.MIN_MS, CloudVideoBuffer.MAX_MS, CloudVideoBuffer.START_MS, CloudVideoBuffer.RESTART_MS)
        .build()
    private val player: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(ProgressiveMediaSource.Factory(CloudVideoSource.Factory(sources)).setLoadErrorHandlingPolicy(CloudLoadErrors))
        .setLoadControl(loadControl)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .build()
    private var handle: VideoHandle? = null

    /** The object id loaded now, or null. */
    var loaded by mutableStateOf<String?>(null)
        private set
    var renderedId by mutableStateOf<String?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
        private set

    /** Why playback ended, when it did: the reason the source gave, or null for another failure (the words for a damaged copy then). */
    var failure by mutableStateOf<ChunkSourceException?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var aspect by mutableFloatStateOf(0f)
        private set

    /** The video plays from the phone's own file, not the bucket. */
    var fromPhone by mutableStateOf(false)
        private set

    /** The phone's own file of the loaded video could not be read, so it plays from the bucket ([CloudViewerText.PHONE_VIDEO_OFFLINE] when that cannot be read either). */
    var phoneFailed by mutableStateOf(false)
        private set

    /** The player cannot decode the loaded video (its format): it stopped, and the bucket was not asked again. */
    var unplayable by mutableStateOf(false)
        private set

    /** The loaded video's own tap for mobile data. */
    private var allowMeteredNow = false

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING
                player.duration.takeIf { it != C.TIME_UNSET }?.let { durationMs = it }
                if (playbackState == Player.STATE_ENDED) positionMs = durationMs
            }

            override fun onPlayerError(error: PlaybackException) {
                val id = loaded
                when (val step = CloudVideoErrors.after(fromPhone && id != null, error.errorCode, error)) {
                    // The phone's own file could not be read (it went or changed meanwhile): the bucket's copy, from the same place.
                    VideoStep.FromBucket -> if (id != null) {
                        bind(id, allowMeteredNow, durationMs, phone = null, startMs = player.currentPosition.coerceAtLeast(0))
                        phoneFailed = true
                    }
                    is VideoStep.Stop -> {
                        failure = step.failure
                        unplayable = step.unplayable
                        failed = true
                        buffering = false
                    }
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            }

            override fun onRenderedFirstFrame() {
                renderedId = loaded
            }
        })
    }

    /** The player let go of its source when the screen went off ([hold]); binding the same id again goes on from there. */
    private var held = false

    /**
     * Loads [id] (null: nothing) and starts it at [startMs]; [allowMetered] is this video's own tap; [phone]: the content address of the same file on
     * this phone ([CloudVideoPhone.plays]), played instead of the bucket's copy. Loading the same id again starts it over, except after [hold]: then
     * the video is prepared again where it was, paused as it was left.
     */
    fun bind(id: String?, allowMetered: Boolean, knownDurationMs: Long = 0, phone: String? = null, startMs: Long = 0) {
        // A video from the phone's own file has no handle: it too goes on from its place.
        if (held && id != null && id == loaded && (handle != null || fromPhone)) {
            held = false
            failed = false
            failure = null
            unplayable = false
            player.prepare()
            return
        }
        held = false
        // The player lets go of the old source before the handle behind it is closed, so a read cut short cannot arrive as this video's error.
        player.stop()
        player.clearMediaItems()
        closeHandle()
        renderedId = null
        failed = false
        failure = null
        unplayable = false
        phoneFailed = false
        buffering = false
        aspect = 0f
        positionMs = 0
        durationMs = knownDurationMs
        loaded = id
        fromPhone = false
        allowMeteredNow = allowMetered
        if (id == null) return
        if (CloudVideoPhone.plays(phone)) {
            fromPhone = true
            val local = ProgressiveMediaSource.Factory { ContentDataSource(app) }.createMediaSource(PlayerItem.fromUri(Uri.parse(phone)))
            player.setMediaSource(local)
        } else {
            val h = library.originals.video(id, allowMetered)
            handle = h
            sources.add(h)
            player.setMediaItem(PlayerItem.fromUri(h.uri))
        }
        if (startMs > 0) {
            positionMs = startMs
            player.seekTo(startMs)
        }
        player.playWhenReady = true
        player.prepare()
    }

    /** Try again after a failure: the same video is prepared again where it stopped (what is saved plays with no request). */
    fun retry() {
        if (loaded == null || !failed) return
        failed = false
        failure = null
        unplayable = false
        player.prepare()
    }

    /** "Open on mobile data" for [id]: loaded again with this video's tap, from where it stopped when it is the one that stopped. */
    fun allowMetered(id: String) {
        val at = if (loaded == id) player.currentPosition.coerceAtLeast(0) else 0
        bind(id, true, if (loaded == id) durationMs else 0, startMs = at)
    }

    fun attach(view: android.view.TextureView) = player.setVideoTextureView(view)

    fun detach(view: android.view.TextureView) = player.clearVideoTextureView(view)

    fun toggle() {
        when {
            player.playbackState == Player.STATE_ENDED -> {
                player.seekTo(0)
                player.play()
            }
            player.isPlaying -> player.pause()
            else -> player.play()
        }
    }

    fun seekTo(ms: Long) {
        positionMs = ms.coerceIn(0, durationMs.coerceAtLeast(0))
        player.seekTo(positionMs)
    }

    fun sync() {
        positionMs = player.currentPosition.coerceAtLeast(0)
        player.duration.takeIf { it != C.TIME_UNSET }?.let { durationMs = it }
    }

    /**
     * The screen went off: the video pauses and the player lets go of its source, so nothing more is read or buffered (ExoPlayer would otherwise go
     * on loading ahead while paused). Its place is kept for the next [bind] of the same id.
     */
    fun hold() {
        if (loaded == null) return
        held = true
        positionMs = player.currentPosition.coerceAtLeast(0)
        player.pause()
        player.stop()
        buffering = false
    }

    private fun closeHandle() {
        val h = handle ?: return
        handle = null
        sources.remove(h)
        h.close()
    }

    fun release() {
        closeHandle()
        player.release()
    }
}
