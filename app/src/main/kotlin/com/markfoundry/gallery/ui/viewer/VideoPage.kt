package com.markfoundry.gallery.ui.viewer

import android.content.Context
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.RepeatOne
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import coil3.compose.AsyncImage
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.components.formatDuration
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import kotlinx.coroutines.delay
import androidx.media3.common.MediaItem as PlayerItem

/**
 * The viewer's one video player. Only the settled page's video is loaded; everything else shows a
 * poster. Created on the first video, released with the viewer.
 */
@Stable
internal class ViewerVideo(private val context: Context, muted: Boolean, loop: Boolean) {
    private var player: ExoPlayer? = null

    /** Id of the video loaded in the player, or null. */
    var loadedId by mutableStateOf<Long?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var ended by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
        private set
    /** Width / height of the decoded video, 0 until known. */
    var aspect by mutableFloatStateOf(0f)
        private set
    /** Id of the video whose first frame is on screen (the poster can go). */
    var renderedId by mutableStateOf<Long?>(null)
        private set
    var muted by mutableStateOf(muted)
        private set
    var loop by mutableStateOf(loop)
        private set

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            this@ViewerVideo.isPlaying = isPlaying
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            ended = playbackState == Player.STATE_ENDED
            buffering = playbackState == Player.STATE_BUFFERING
            player?.duration?.takeIf { it != C.TIME_UNSET }?.let { durationMs = it }
            if (ended) player?.duration?.takeIf { it != C.TIME_UNSET }?.let { positionMs = it }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                // Media3 applies the container's rotation itself, so the size is already as shown.
                aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            }
        }

        override fun onRenderedFirstFrame() {
            renderedId = loadedId
        }
    }

    private fun ensurePlayer(): ExoPlayer = player ?: ExoPlayer.Builder(context)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()
        .also {
            it.addListener(listener)
            player = it
        }

    /** Loads [item] (or unloads when null). Called when the settled page changes. */
    fun bind(item: MediaItem?, autoplay: Boolean) {
        if (item?.id == loadedId) return
        renderedId = null
        aspect = item?.let { if (it.width > 0 && it.height > 0) it.width.toFloat() / it.height else 0f } ?: 0f
        positionMs = 0
        durationMs = item?.durationMs ?: 0
        ended = false
        if (item == null) {
            player?.run {
                stop()
                clearMediaItems()
            }
            loadedId = null
            return
        }
        val p = ensurePlayer()
        loadedId = item.id
        p.setMediaItem(PlayerItem.Builder().setUri(item.uri).setMediaId(item.id.toString()).build())
        p.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        p.volume = if (muted) 0f else 1f
        p.playWhenReady = autoplay
        p.prepare()
    }

    fun attach(view: TextureView) {
        player?.setVideoTextureView(view)
    }

    fun detach(view: TextureView) {
        player?.clearVideoTextureView(view)
    }

    fun togglePlay() {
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
        positionMs = ms
        player?.seekTo(ms)
    }

    fun toggleMute() {
        muted = !muted
        player?.volume = if (muted) 0f else 1f
    }

    fun toggleLoop() {
        loop = !loop
        player?.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    /** Polled while playing: ExoPlayer has no position callback. */
    fun syncPosition() {
        player?.let {
            positionMs = it.currentPosition.coerceAtLeast(0)
            it.duration.takeIf { d -> d != C.TIME_UNSET }?.let { d -> durationMs = d }
        }
    }

    fun release() {
        player?.run {
            removeListener(listener)
            release()
        }
        player = null
        loadedId = null
    }
}

@Composable
internal fun rememberViewerVideo(muted: Boolean, loop: Boolean): ViewerVideo {
    val context = LocalContext.current
    val video = remember { ViewerVideo(context.applicationContext, muted, loop) }
    DisposableEffect(video) { onDispose { video.release() } }
    LaunchedEffect(video.isPlaying) {
        while (video.isPlaying) {
            video.syncPosition()
            delay(200)
        }
    }
    return video
}

/** One video page: the poster until the first frame is drawn, the video surface while it is the loaded one. */
@Composable
internal fun VideoPage(
    item: MediaItem,
    video: ViewerVideo,
    controlsVisible: Boolean,
    onTap: () -> Unit,
) {
    val loaded = video.loadedId == item.id
    val tap by rememberUpdatedState(onTap)
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures(onTap = { tap() }) },
        contentAlignment = Alignment.Center,
    ) {
        val aspect = (if (loaded) video.aspect else 0f).takeIf { it > 0f }
            ?: item.takeIf { it.width > 0 && it.height > 0 }?.let { it.width.toFloat() / it.height }
            ?: (16f / 9f)
        if (loaded) {
            var view by remember { mutableStateOf<TextureView?>(null) }
            AndroidView(
                factory = { TextureView(it).also { tv -> view = tv } },
                modifier = Modifier.aspectRatio(aspect),
            )
            DisposableEffect(view, video) {
                val tv = view
                if (tv != null) video.attach(tv)
                onDispose { if (tv != null) video.detach(tv) }
            }
        }
        if (!loaded || video.renderedId != item.id) {
            AsyncImage(
                model = MediaThumb(item.uri, POSTER_PX),
                contentDescription = item.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (loaded && video.buffering) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(40.dp))
        }
        AnimatedVisibility(
            visible = controlsVisible || !loaded || (!video.isPlaying && !video.buffering),
            enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.85f),
            exit = fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.85f),
        ) {
            val playing = loaded && video.isPlaying
            IconButton(
                onClick = { if (loaded) video.togglePlay() },
                modifier = Modifier
                    .size(72.dp)
                    .background(Color.Black.copy(alpha = 0.45f), CircleShape),
            ) {
                Icon(
                    imageVector = when {
                        playing -> Icons.Filled.Pause
                        loaded && video.ended -> Icons.Filled.Replay
                        else -> Icons.Filled.PlayArrow
                    },
                    contentDescription = if (playing) "Pause" else "Play",
                    tint = Color.White,
                    modifier = Modifier.size(40.dp),
                )
            }
        }
    }
}

/** Seek bar with times, mute and loop: sits in the bottom chrome above the actions. */
@Composable
internal fun VideoControls(video: ViewerVideo, content: Color, modifier: Modifier = Modifier) {
    var scrub by remember { mutableStateOf<Float?>(null) }
    val duration = video.durationMs.coerceAtLeast(1L)
    val progress = scrub ?: (video.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    val slider = remember { SliderState(progress) }
    val interaction = remember { MutableInteractionSource() }
    // The slider follows playback unless the user holds it.
    SideEffect { if (scrub == null) slider.value = progress }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            formatDuration((progress * duration).toLong()),
            style = MaterialTheme.typography.labelMedium,
            color = content,
            modifier = Modifier.widthIn(min = 40.dp),
        )
        val colors = SliderDefaults.colors(
            thumbColor = content,
            activeTrackColor = content,
            inactiveTrackColor = content.copy(alpha = 0.3f),
        )
        // A slim scrubber: a thin track and a small round thumb, so it sits lightly over the video.
        Slider(
            state = slider,
            onValueChange = {
                slider.value = it
                scrub = it
                video.seekTo((it * duration).toLong())
            },
            onValueChangeFinished = { scrub = null },
            colors = colors,
            interactionSource = interaction,
            thumb = { SliderDefaults.Thumb(interactionSource = interaction, colors = colors, thumbSize = DpSize(16.dp, 16.dp)) },
            track = {
                SliderDefaults.Track(
                    sliderState = it,
                    modifier = Modifier.height(4.dp),
                    colors = colors,
                    drawStopIndicator = null,
                    thumbTrackGapSize = 0.dp,
                )
            },
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = "Seek" },
        )
        Text(
            formatDuration(video.durationMs),
            style = MaterialTheme.typography.labelMedium,
            color = content,
            modifier = Modifier.widthIn(min = 40.dp),
        )
        IconButton(onClick = video::toggleMute) {
            Icon(
                if (video.muted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                contentDescription = if (video.muted) "Unmute" else "Mute",
                tint = content,
            )
        }
        IconToggleButton(checked = video.loop, onCheckedChange = { video.toggleLoop() }) {
            Icon(
                if (video.loop) Icons.Outlined.RepeatOne else Icons.Outlined.Repeat,
                contentDescription = if (video.loop) "Loop on" else "Loop off",
                tint = if (video.loop) content else content.copy(alpha = 0.6f),
            )
        }
    }
}

private const val POSTER_PX = 1024
