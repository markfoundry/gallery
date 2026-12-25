package com.markfoundry.gallery.ui.audio

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem as PlayerItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.markfoundry.gallery.ui.components.LocalOnlyPlayback
import kotlinx.coroutines.delay

/** The speeds the audio player offers. */
internal val AUDIO_SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

/** Jump size of the back and forward buttons. */
internal const val AUDIO_SKIP_MS = 10_000L

/**
 * One audio file in media3's ExoPlayer (the same player the viewer uses for video), for the audio player screen. No
 * service and no notification: playback is tied to the screen ([rememberAudioPlayback] pauses when the app leaves the
 * foreground and releases the player with the screen), so nothing plays on in the background.
 */
@Stable
internal class AudioPlayback(private val context: Context) {
    private var player: ExoPlayer? = null

    var isPlaying by mutableStateOf(false)
        private set
    var ended by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var loop by mutableStateOf(false)
        private set

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            this@AudioPlayback.isPlaying = isPlaying
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            ended = playbackState == Player.STATE_ENDED
            sync()
        }

        override fun onPlayerError(error: PlaybackException) {
            failed = true
        }
    }

    /** Loads [uri] ([durationHint] until the player knows), playing at once when [autoplay]. */
    fun load(uri: Uri, durationHint: Long, autoplay: Boolean) {
        val p = player ?: ExoPlayer.Builder(context)
            .setMediaSourceFactory(LocalOnlyPlayback.mediaSourceFactory(context))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also {
                it.addListener(listener)
                player = it
            }
        failed = false
        ended = false
        positionMs = 0
        durationMs = durationHint
        p.setMediaItem(PlayerItem.fromUri(uri))
        p.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        p.playbackParameters = PlaybackParameters(speed)
        p.playWhenReady = autoplay
        p.prepare()
    }

    fun toggle() {
        val p = player ?: return
        when {
            ended -> {
                p.seekTo(0)
                p.play()
            }
            p.isPlaying -> p.pause()
            else -> p.play()
        }
    }

    fun pause() {
        player?.pause()
    }

    fun seekTo(ms: Long) {
        val target = ms.coerceIn(0, durationMs.coerceAtLeast(0))
        positionMs = target
        if (ended && target < durationMs) ended = false
        player?.seekTo(target)
    }

    fun seekBy(deltaMs: Long) = seekTo(positionMs + deltaMs)

    fun changeSpeed(value: Float) {
        speed = value
        player?.playbackParameters = PlaybackParameters(value)
    }

    fun toggleLoop() {
        loop = !loop
        player?.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    /** Polled while playing: ExoPlayer has no position callback. */
    fun sync() {
        player?.let {
            it.duration.takeIf { d -> d != C.TIME_UNSET && d > 0 }?.let { d -> durationMs = d }
            // An MP3 without a seek table has an estimated length; the position never reads past it.
            positionMs = it.currentPosition.coerceIn(0, durationMs.takeIf { d -> d > 0 } ?: Long.MAX_VALUE)
        }
    }

    fun release() {
        player?.run {
            removeListener(listener)
            release()
        }
        player = null
        isPlaying = false
    }
}

/** An [AudioPlayback] for this screen: paused when the app goes to the background, released when the screen goes. */
@Composable
internal fun rememberAudioPlayback(): AudioPlayback {
    val context = LocalContext.current
    val playback = remember { AudioPlayback(context.applicationContext) }
    DisposableEffect(playback) { onDispose { playback.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { playback.pause() }
    LaunchedEffect(playback.isPlaying) {
        while (playback.isPlaying) {
            playback.sync()
            delay(POLL_MS)
        }
    }
    return playback
}

private const val POLL_MS = 200L
