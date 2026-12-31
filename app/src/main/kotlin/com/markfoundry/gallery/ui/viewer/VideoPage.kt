package com.markfoundry.gallery.ui.viewer

import android.content.Context
import android.net.Uri
import android.view.TextureView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.RepeatOn
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.C
import androidx.media3.common.MediaItem as PlayerItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import coil3.compose.AsyncImage
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.ZoomMath
import com.markfoundry.gallery.ui.components.LocalOnlyPlayback
import com.markfoundry.gallery.ui.components.dot.DotSeekBar
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.OnBlack
import com.markfoundry.gallery.ui.components.dot.Slider
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dottedBorder
import com.markfoundry.gallery.ui.components.formatDuration
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.ViewerSizes
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import kotlinx.coroutines.delay

/** Playback speeds of the speed menu (design 5.8). */
internal val VIDEO_SPEEDS = listOf(0.5f, 1f, 1.5f, 2f)

/** Seek step of a double tap on the left or right third, and of the accessibility slider. */
internal const val SEEK_STEP_MS = 10_000L
internal const val SLIDER_STEP_MS = 5_000L

/**
 * How far the viewer's player reads ahead of a file on this phone. ExoPlayer's own target for one is about 33 MB (19.7 MB
 * of video and 13.1 MB of sound, up to 50 seconds), held for as long as the video is loaded; a file on the phone needs no
 * such lead. The start values are ExoPlayer's own, so a video starts as quickly as before.
 */
internal object ViewerVideoBuffer {
    const val MIN_MS = 1_000
    const val MAX_MS = 5_000
    const val START_MS = 1_000
    const val RESTART_MS = 1_000
    const val TARGET_BYTES = 16 * 1024 * 1024
}

/**
 * One video player for the whole viewer. Only the settled page's video (or a Motion Photo's clip) is loaded; every
 * other page shows its poster. Created on first use, released with the viewer.
 */
@Stable
internal class ViewerVideo(private val context: Context, muted: Boolean, loop: Boolean) {
    private var player: ExoPlayer? = null

    /** Id of the item loaded in the player, or null. */
    var loadedId by mutableStateOf<Long?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var ended by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
        private set
    /** Width / height of the decoded video, 0 until known. */
    var aspect by mutableFloatStateOf(0f)
        private set
    /** Id of the item whose first frame is on screen (the poster can go). */
    var renderedId by mutableStateOf<Long?>(null)
        private set
    var muted by mutableStateOf(muted)
        private set
    var loop by mutableStateOf(loop)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    /** Long press: plays at 2x while held, then returns to [speed]. */
    var holdingFast by mutableStateOf(false)
        private set

    private var scrubResume = false
    var scrubbing by mutableStateOf(false)
        private set

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            this@ViewerVideo.isPlaying = isPlaying
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            ended = playbackState == Player.STATE_ENDED
            player?.duration?.takeIf { it != C.TIME_UNSET }?.let { durationMs = it }
            if (ended) player?.duration?.takeIf { it != C.TIME_UNSET }?.let { positionMs = it }
        }

        override fun onPlayerError(error: PlaybackException) {
            failed = true
        }

        // formats: a video track that no decoder on this phone plays (10-bit HEVC, AV1, an old codec in an AVI):
        // media3 would play the sound alone over the poster. Stop and say so instead.
        override fun onTracksChanged(tracks: Tracks) {
            if (VideoTracks.unplayable(tracks.containsType(C.TRACK_TYPE_VIDEO), tracks.isTypeSupported(C.TRACK_TYPE_VIDEO, true))) {
                failed = true
                player?.pause()
            }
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

    @androidx.annotation.OptIn(UnstableApi::class) // DefaultLoadControl is media3's UnstableApi
    private fun ensurePlayer(): ExoPlayer = player ?: ExoPlayer.Builder(context)
        .setMediaSourceFactory(LocalOnlyPlayback.mediaSourceFactory(context))
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(ViewerVideoBuffer.MIN_MS, ViewerVideoBuffer.MAX_MS, ViewerVideoBuffer.START_MS, ViewerVideoBuffer.RESTART_MS)
                .setTargetBufferBytes(ViewerVideoBuffer.TARGET_BYTES)
                .build(),
        )
        .setAudioAttributes(VIDEO_AUDIO, AutoplayPolicy.takesAudioFocus(muted))
        .setHandleAudioBecomingNoisy(true)
        .build()
        .also {
            it.addListener(listener)
            player = it
        }

    /**
     * Loads [item] (or unloads when null), at [startMs]. Called when the settled page changes (through VideoAutoplay.kt);
     * the old one stops at once.
     */
    fun bind(item: MediaItem?, autoplay: Boolean, startMs: Long = 0L) {
        if (item?.id == loadedId) return
        load(item?.id, item?.uri, item?.let { if (it.width > 0 && it.height > 0) it.width.toFloat() / it.height else 0f } ?: 0f, item?.durationMs ?: 0, autoplay, repeat = loop, startMs)
    }

    /** Plays a Motion Photo's clip [file] once (never loops, design 5.9) under the still's [id]. */
    fun playClip(id: Long, file: Uri) {
        load(id, file, 0f, 0, autoplay = true, repeat = false)
    }

    private fun load(id: Long?, uri: Uri?, aspectHint: Float, durationHint: Long, autoplay: Boolean, repeat: Boolean, startMs: Long = 0L) {
        renderedId = null
        aspect = aspectHint
        positionMs = startMs
        durationMs = durationHint
        ended = false
        failed = false
        holdingFast = false
        if (id == null || uri == null) {
            player?.run {
                stop()
                clearMediaItems()
            }
            loadedId = null
            return
        }
        val p = ensurePlayer()
        loadedId = id
        p.setMediaItem(PlayerItem.Builder().setUri(uri).setMediaId(id.toString()).build())
        p.repeatMode = if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        p.volume = if (muted) 0f else 1f
        p.playbackParameters = PlaybackParameters(speed)
        if (startMs > 0) p.seekTo(startMs)
        p.playWhenReady = autoplay
        p.prepare()
    }

    fun unload(id: Long) {
        if (loadedId == id) load(null, null, 0f, 0, autoplay = false, repeat = false)
    }

    /**
     * A new surface (after a theme change or when the page is rebuilt) is blank until a frame is drawn on it: the
     * poster covers it until then, and a paused player is asked for the frame where it stands (an ended one shows
     * the poster).
     */
    fun attach(view: TextureView) {
        val p = player ?: return
        renderedId = null
        p.setVideoTextureView(view)
        if (p.playbackState == Player.STATE_READY && !p.playWhenReady) p.seekTo(p.currentPosition)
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
        val target = ms.coerceIn(0, durationMs.coerceAtLeast(0))
        positionMs = target
        if (ended && target < durationMs) ended = false
        player?.seekTo(target)
    }

    fun seekBy(deltaMs: Long) = seekTo(positionMs + deltaMs)

    /** Scrubbing (design 5.8): pause, show frames as the thumb moves (nearest key frame is fast), resume after. */
    @androidx.annotation.OptIn(UnstableApi::class) // SeekParameters is media3's UnstableApi
    fun scrubTo(ms: Long) {
        val p = player ?: return
        if (!scrubbing) {
            scrubbing = true
            scrubResume = p.isPlaying
            p.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            p.pause()
        }
        seekTo(ms)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    fun endScrub() {
        val p = player ?: return
        if (!scrubbing) return
        scrubbing = false
        p.setSeekParameters(SeekParameters.EXACT)
        p.seekTo(positionMs)
        if (scrubResume) p.play()
    }

    /** Told when the user taps mute (not when autoplay sets it): the viewer session keeps that choice (VideoAutoplay.kt). */
    var onUserMute: ((Boolean) -> Unit)? = null

    fun toggleMute() {
        applyMute(!muted)
        onUserMute?.invoke(muted)
    }

    /** Sound off also gives up audio focus, so another app's music keeps playing; sound on asks for it. */
    fun applyMute(value: Boolean) {
        // The player is built and loaded with [muted] already applied, so an unchanged value has nothing to do.
        if (value == muted) return
        muted = value
        player?.run {
            volume = if (value) 0f else 1f
            setAudioAttributes(VIDEO_AUDIO, AutoplayPolicy.takesAudioFocus(value))
        }
    }

    fun toggleLoop() {
        loop = !loop
        player?.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    fun changeSpeed(value: Float) {
        speed = value
        if (!holdingFast) player?.playbackParameters = PlaybackParameters(value)
    }

    fun holdFast(on: Boolean) {
        val p = player ?: return
        if (on == holdingFast) return
        holdingFast = on
        p.playbackParameters = PlaybackParameters(if (on) 2f else speed)
        if (on && !p.isPlaying) p.play()
    }

    /** Polled while playing: ExoPlayer has no position callback. */
    fun syncPosition() {
        player?.let {
            if (!scrubbing) positionMs = it.currentPosition.coerceAtLeast(0)
            it.duration.takeIf { d -> d != C.TIME_UNSET }?.let { d -> durationMs = d }
        }
    }

    /**
     * The app left the screen with a video loaded: the player lets go of its buffer and its decoders (they are the largest
     * thing the viewer holds, and a stopped app that keeps them is the first one the system ends). The video and its
     * place stay; [wake] makes it ready again. Leaving is already paused (VideoAutoplay.kt), so nothing was playing.
     */
    fun sleep() {
        player?.stop()
    }

    /** The app is back: the loaded video is prepared again where it stood, paused; the frame on the surface stays until its own is drawn. */
    fun wake() {
        if (loadedId != null && !failed) player?.prepare()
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
    // Stopped, not just paused: a pause (a dialog of another app, the shade) keeps the player ready.
    LifecycleStartEffect(video) {
        video.wake()
        onStopOrDispose { video.sleep() }
    }
    LaunchedEffect(video.isPlaying) {
        while (video.isPlaying) {
            video.syncPosition()
            delay(100)
        }
    }
    return video
}

/** The video surface for [id], sized to the video's aspect inside its box. Draws nothing until the player is ready. */
@Composable
internal fun VideoSurface(video: ViewerVideo, modifier: Modifier = Modifier) {
    var view by remember { mutableStateOf<TextureView?>(null) }
    AndroidView(factory = { TextureView(it).also { tv -> view = tv } }, modifier = modifier)
    DisposableEffect(view, video) {
        val tv = view
        if (tv != null) video.attach(tv)
        onDispose { if (tv != null) video.detach(tv) }
    }
}

/**
 * One video page (design 5.8): the poster until the first frame is drawn, the video while it is the loaded one.
 * Tap toggles the chrome and shows the play button for 1.2 s; a double tap on the left or right third jumps 10 s;
 * a long press plays at 2x while held.
 */
@Composable
internal fun VideoPage(
    item: MediaItem,
    video: ViewerVideo,
    alwaysShowControls: Boolean,
    description: String,
    pose: PagePose,
    dismissing: Boolean,
    tileCorner: Dp,
    shared: Boolean,
    onTap: () -> Unit,
    onOpenWith: () -> Unit,
    modifier: Modifier = Modifier,
    onShare: (() -> Unit)? = null,
) {
    val loaded = video.loadedId == item.id
    val tap by rememberUpdatedState(onTap)
    val motion = LocalMotion.current
    var pokes by remember { mutableIntStateOf(0) }
    var showButton by remember { mutableStateOf(false) }
    LaunchedEffect(pokes) {
        if (pokes == 0) return@LaunchedEffect
        showButton = true
        delay(PLAY_BUTTON_MS)
        showButton = false
    }
    // Which side of the last double tap (kept while the arc fades out), and a counter so repeated taps restart it.
    var seekSide by remember { mutableIntStateOf(1) }
    var seekTick by remember { mutableIntStateOf(0) }
    var seekShown by remember { mutableStateOf(false) }

    Box(
        modifier
            .fillMaxSize()
            .semantics { contentDescription = description }
            .pointerInput(item.id, loaded) {
                detectTapGestures(
                    onTap = {
                        pokes++
                        tap()
                    },
                    onDoubleTap = { p ->
                        if (!loaded) return@detectTapGestures
                        val third = size.width / 3f
                        when {
                            p.x < third -> {
                                video.seekBy(-SEEK_STEP_MS)
                                seekSide = -1
                                seekTick++
                                seekShown = true
                            }
                            p.x > size.width - third -> {
                                video.seekBy(SEEK_STEP_MS)
                                seekSide = 1
                                seekTick++
                                seekShown = true
                            }
                        }
                    },
                    onLongPress = { if (loaded) video.holdFast(true) },
                    onPress = {
                        tryAwaitRelease()
                        video.holdFast(false)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val aspect = (if (loaded) video.aspect else 0f).takeIf { it > 0f }
            ?: item.takeIf { it.width > 0 && it.height > 0 }?.let { it.width.toFloat() / it.height }
            ?: (16f / 9f)
        // The poster and the picture share one fitted box: it follows a dismiss drag and is the shared element.
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val (w, h) = ZoomMath.fit(aspect, 1f, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
            val density = LocalDensity.current
            Box(
                Modifier
                    .pose(pose, Size(w, h), dismissing)
                    .size(with(density) { w.toDp() }, with(density) { h.toDp() })
                    .viewerSharedBounds(item.id, enabled = shared, tileCorner = tileCorner, dragCorner = {
                        if (dismissing) DismissMath.cornerFraction(pose.drag.value.y, pose.height.value) else 0f
                    }),
            ) {
                if (loaded && !video.failed) VideoSurface(video, Modifier.fillMaxSize())
                // The poster also stands in once the video has ended: the surface may not keep its last frame.
                if (!loaded || video.renderedId != item.id || video.ended) {
                    AsyncImage(
                        model = MediaThumb.revealed(item, POSTER_PX),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        val failed = loaded && video.failed
        AnimatedVisibility(
            visible = failed,
            enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = POP_IN_SCALE),
            exit = fadeOut(motion.effectsFast()),
        ) { VideoError(onOpenWith, onShare) }
        val playing = loaded && video.isPlaying
        AnimatedVisibility(
            visible = !failed && (!playing || showButton || alwaysShowControls),
            enter = fadeIn(motion.effects()),
            exit = fadeOut(motion.effects()),
        ) {
            PlayButton(playing = playing, ended = loaded && video.ended, onClick = {
                if (loaded) video.togglePlay()
                pokes++
            })
        }
        AnimatedVisibility(seekShown, enter = fadeIn(motion.effectsFast()), exit = fadeOut(motion.effects())) {
            SeekArc(seekSide, seekTick) { seekShown = false }
        }
        AnimatedVisibility(
            visible = video.holdingFast && loaded,
            enter = fadeIn(motion.effectsFast()) + scaleIn(motion.spatialFast(), initialScale = POP_IN_SCALE),
            exit = fadeOut(motion.effectsFast()),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = Spacing.xxl * 2),
        ) { OverlayChip("2x", icon = null) }
    }
}

/** 72 dp circle, black 45% (design 5.8). The icon cross-fades and turns a quarter when it changes. */
@Composable
private fun PlayButton(playing: Boolean, ended: Boolean, onClick: () -> Unit) {
    val motion = LocalMotion.current
    val dot = LocalUiStyle.current.isDot
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(PLAY_BUTTON)
            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
            // Dot: dotted white outline, like the overlay chip.
            .then(if (dot) Modifier.dottedBorder(Color.White, CircleShape) else Modifier),
    ) {
        AnimatedContent(
            targetState = when {
                playing -> 1
                ended -> 2
                else -> 0
            },
            transitionSpec = {
                if (motion.reduced) {
                    fadeIn(motion.effectsFast()) togetherWith fadeOut(motion.effectsFast())
                } else {
                    fadeIn(motion.effects()) togetherWith fadeOut(motion.effectsFast())
                }
            },
            label = "playIcon",
        ) { s ->
            // The incoming icon turns in from a quarter turn while it fades (design 5.8).
            val turn by transition.animateFloat(transitionSpec = { motion.effects() }, label = "playTurn") {
                if (it == androidx.compose.animation.EnterExitState.Visible || motion.reduced) 0f else -90f
            }
            Icon(
                imageVector = when (s) {
                    1 -> Icons.Filled.Pause
                    2 -> Icons.Filled.Replay
                    else -> Icons.Filled.PlayArrow
                },
                contentDescription = if (s == 1) "Pause" else "Play",
                tint = Color.White,
                modifier = Modifier
                    .size(Spacing.xxl - Spacing.s)
                    .graphicsLayer { rotationZ = turn },
            )
        }
    }
}

/** The ripple arc and "10 s" of a double-tap seek, on the side that was tapped. */
@Composable
private fun SeekArc(side: Int, tick: Int, onDone: () -> Unit) {
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(tick) {
        delay(SEEK_ARC_MS)
        done()
    }
    Row(Modifier.fillMaxSize()) {
        if (side > 0) Spacer(Modifier.weight(2f))
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .drawBehind {
                    val r = size.height * 0.9f
                    val cx = if (side > 0) size.width + r * 0.55f else -r * 0.55f
                    drawCircle(Color.White.copy(alpha = 0.18f), radius = r, center = Offset(cx, size.height / 2f))
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(dotCase("10 s"), color = Color.White, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold))
        }
        if (side < 0) Spacer(Modifier.weight(2f))
    }
}

@Composable
private fun VideoError(onOpenWith: () -> Unit, onShare: (() -> Unit)?) {
    val dot = LocalUiStyle.current.isDot
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier
                .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                .then(if (dot) Modifier.dottedBorder(Color.White, CircleShape) else Modifier)
                .padding(horizontal = Spacing.m, vertical = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.VideocamOff, contentDescription = null, tint = Color.White, modifier = Modifier.size(OVERLAY_CHIP_ICON))
            // A sentence stays sans under Dot; only labels are mono.
            Text(
                VideoTracks.ERROR,
                color = Color.White,
                style = if (dot) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(start = Spacing.s),
            )
        }
        // The page is always black: the buttons get the Dot dark scheme, or they would be black on black in the light theme.
        OnBlack {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.s),
                modifier = Modifier.padding(top = Spacing.sm),
            ) {
                FilledTonalButton(onClick = onOpenWith) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(OVERLAY_CHIP_ICON))
                    Text(dotCase("Open with..."), modifier = Modifier.padding(start = Spacing.s))
                }
                if (onShare != null) {
                    FilledTonalButton(onClick = onShare) {
                        Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(OVERLAY_CHIP_ICON))
                        Text(dotCase("Share"), modifier = Modifier.padding(start = Spacing.s))
                    }
                }
            }
        }
    }
}

/**
 * The seek row and the control row (design 5.8), above the toolbar: elapsed and total in tabular labelLarge around
 * a slim slider (a 4 x 20 bar thumb that grows to 6 x 28 while dragged), then mute, speed and loop. Dot: the slider is a
 * [DotSeekBar], a row of dots with one red head.
 */
@Composable
internal fun VideoControls(video: ViewerVideo, colors: ViewerColors, modifier: Modifier = Modifier) {
    val duration = video.durationMs.coerceAtLeast(1L)
    val progress = (video.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    val slider = remember { SliderState(progress) }
    // The slider follows playback unless the user holds it.
    SideEffect { if (!video.scrubbing) slider.value = progress }
    val interaction = remember { MutableInteractionSource() }
    val dragged by interaction.collectIsDraggedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val motion = LocalMotion.current
    val thumbW by animateDpAsState(if (dragged || pressed) ViewerSizes.seekThumbWidthActive else ViewerSizes.seekThumbWidth, motion.spatialFast(), label = "thumbW")
    val thumbH by animateDpAsState(if (dragged || pressed) ViewerSizes.seekThumbHeightActive else ViewerSizes.seekThumbHeight, motion.spatialFast(), label = "thumbH")
    val tnum = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
    val dot = LocalUiStyle.current.isDot
    val sliderColors = SliderDefaults.colors(
        thumbColor = colors.content,
        activeTrackColor = colors.content,
        inactiveTrackColor = colors.content.copy(alpha = 0.3f),
    )
    val seekDescription = ViewerText.seekDescription(video.positionMs, video.durationMs)
    Column(modifier.fillMaxWidth().padding(horizontal = Spacing.m)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(formatDuration(video.positionMs), style = tnum, color = colors.content, modifier = Modifier.widthIn(min = Spacing.xl + Spacing.s))
            if (dot) {
                // Dot: a row of dots with one red head the finger moves (DESIGN-DOT 5), adjustable in 5 s steps with TalkBack.
                DotSeekBar(
                    // Read while drawing, from the state itself, so the lambda stays the same as playback moves.
                    value = { (video.positionMs.toFloat() / duration).coerceIn(0f, 1f) },
                    onValueChange = { video.scrubTo((it * duration).toLong()) },
                    onValueChangeFinished = video::endScrub,
                    description = seekDescription,
                    valueText = formatDuration(video.positionMs),
                    step = SLIDER_STEP_MS.toFloat() / duration,
                    lit = colors.content,
                    rest = colors.content.copy(alpha = 0.3f),
                    head = colors.heart,
                    modifier = Modifier.weight(1f).padding(horizontal = Spacing.s),
                    onAdjust = { video.seekTo((it * duration).toLong()) },
                )
            } else {
                Slider(
                    state = slider,
                    onValueChange = {
                        slider.value = it
                        video.scrubTo((it * duration).toLong())
                    },
                    onValueChangeFinished = video::endScrub,
                    colors = sliderColors,
                    interactionSource = interaction,
                    thumb = {
                        Box(
                            Modifier
                                .size(thumbW, thumbH)
                                .background(colors.content, RoundedCornerShape(50)),
                        )
                    },
                    track = {
                        SliderDefaults.Track(
                            sliderState = it,
                            modifier = Modifier.height(ViewerSizes.seekTrack),
                            colors = sliderColors,
                            drawStopIndicator = null,
                            thumbTrackGapSize = 0.dp,
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = Spacing.s)
                        .semantics {
                            contentDescription = seekDescription
                            stateDescription = formatDuration(video.positionMs)
                            progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo(progress, 0f..1f, steps = 0)
                            // Adjustable in 5 s steps with TalkBack (design 5.8).
                            setProgress { target ->
                                val step = SLIDER_STEP_MS.toFloat() / duration
                                val next = if (target > progress) progress + step else progress - step
                                video.seekTo((next.coerceIn(0f, 1f) * duration).toLong())
                                true
                            }
                        },
                )
            }
            Text(formatDuration(video.durationMs), style = tnum, color = colors.content, modifier = Modifier.widthIn(min = Spacing.xl + Spacing.s))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            // TalkBack hears the state as well as the action ("Unmute, sound off").
            IconButton(onClick = video::toggleMute, modifier = Modifier.semantics { stateDescription = if (video.muted) "Sound off" else "Sound on" }) {
                // Icon cross-fades on the fast effects tween (design 7.8).
                Crossfade(video.muted, animationSpec = motion.effectsFast(), label = "mute") { muted ->
                    Icon(
                        if (muted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                        contentDescription = if (muted) "Unmute" else "Mute",
                        tint = colors.content,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            SpeedButton(video, colors)
            val loopTint by animateColorAsState(if (video.loop) colors.content else colors.contentVariant, motion.effects(), label = "loopTint")
            IconButton(onClick = video::toggleLoop, modifier = Modifier.semantics { stateDescription = if (video.loop) "On" else "Off" }) {
                Crossfade(video.loop, animationSpec = motion.effectsFast(), label = "loop") { loop ->
                    Icon(
                        if (loop) Icons.Outlined.RepeatOn else Icons.Outlined.Repeat,
                        contentDescription = if (loop) "Loop, on" else "Loop, off",
                        tint = loopTint,
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeedButton(video: ViewerVideo, colors: ViewerColors) {
    var open by remember { mutableStateOf(false) }
    Box {
        val motion = LocalMotion.current
        TextButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = "Speed, ${ViewerText.speed(video.speed)}" }) {
            AnimatedContent(
                video.speed,
                transitionSpec = { fadeIn(motion.effectsFast()) togetherWith fadeOut(motion.effectsFast()) },
                label = "speed",
            ) { s ->
                Text(ViewerText.speed(s), style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = colors.content)
            }
        }
        val dot = LocalUiStyle.current.isDot
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            for (s in VIDEO_SPEEDS) {
                DropdownMenuItem(
                    // Dot: the digits are a label, so mono.
                    text = {
                        Text(
                            ViewerText.speed(s),
                            style = if (dot) MaterialTheme.typography.labelLarge else LocalTextStyle.current,
                            fontWeight = if (s == video.speed) FontWeight.SemiBold else null,
                        )
                    },
                    onClick = {
                        open = false
                        video.changeSpeed(s)
                    },
                )
            }
        }
    }
}

private val PLAY_BUTTON = ViewerSizes.playButton
/** Pills and chips pop in from this scale. */
private const val POP_IN_SCALE = 0.9f
private const val PLAY_BUTTON_MS = 1200L
private const val SEEK_ARC_MS = 650L
private const val POSTER_PX = 1024
