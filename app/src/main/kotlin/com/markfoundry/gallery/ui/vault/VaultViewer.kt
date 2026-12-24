package com.markfoundry.gallery.ui.vault

import android.content.Context
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animate
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem as PlayerItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ViewerToolbar
import com.markfoundry.gallery.ui.components.formatDuration
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.viewer.DismissMath
import com.markfoundry.gallery.ui.viewer.ZoomLimits
import com.markfoundry.gallery.ui.viewer.ZoomState
import com.markfoundry.gallery.ui.viewer.rememberZoomState
import com.markfoundry.gallery.ui.viewer.zoomGestures
import com.markfoundry.gallery.vault.VaultItem
import com.markfoundry.gallery.vault.VaultStore
import com.markfoundry.gallery.vault.android.VaultDataSource
import com.markfoundry.gallery.vault.android.VaultImages.vaultImage
import kotlinx.coroutines.delay
import kotlin.math.max

/**
 * The vault viewer: black, swipe between items, pinch and double tap to zoom, swipe down to close. Photos are
 * decrypted into memory at screen size; videos stream through the decrypting [VaultDataSource]. Nothing decrypted
 * is written anywhere, and the window stays FLAG_SECURE (it is the vault's window). Tap shows or hides the chrome.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VaultViewer(
    store: VaultStore,
    items: List<VaultItem>,
    uuid: String,
    session: VaultSession,
    movingOut: Boolean,
    doubleTapPercent: Int,
    onClose: () -> Unit,
    onMoveOut: (VaultItem) -> Unit,
    onCopyOut: (VaultItem) -> Unit,
    onDelete: (VaultItem) -> Unit,
) {
    val density = LocalDensity.current
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val start = remember { items.indexOfFirst { it.uuid == uuid }.coerceAtLeast(0) }
    val pager = rememberPagerState(start) { items.size }
    var chrome by remember { mutableStateOf(true) }
    var info by remember { mutableStateOf<VaultItem?>(null) }
    var confirmDelete by remember { mutableStateOf<VaultItem?>(null) }
    var drag by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableFloatStateOf(1f) }
    var crossed by remember { mutableStateOf(false) }
    val zoom = rememberZoomState()
    val player = rememberVaultPlayer(store)
    val dismissPx = with(density) { DismissMath.DISMISS_DP.dp.toPx() }
    val flingPx = with(density) { DismissMath.FLING_DP_PER_S.dp.toPx() }
    val current = items.getOrNull(pager.currentPage)

    // Everything moved out or deleted: nothing left to show.
    LaunchedEffect(items.isEmpty()) { if (items.isEmpty()) onClose() }
    // Only the settled page plays; swiping away stops the old video at once.
    LaunchedEffect(pager, items) {
        snapshotFlow { pager.settledPage }.collect { page -> player.bind(items.getOrNull(page)?.takeIf { it.isVideo }) }
    }
    SideEffect { session.snackbarLift = if (chrome) AboveToolbar else Spacing.m }
    BackHandler(onBack = onClose)
    ViewerBarsEffect(visible = chrome)

    val dragState = rememberDraggableState { d ->
        drag += d
        val past = DismissMath.pastThreshold(drag, dismissPx)
        if (past && !crossed) haptics.perform(HapticFeedbackType.GestureThresholdActivate)
        crossed = past
    }
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { height = it.height.toFloat().coerceAtLeast(1f) }
            .background(Color.Black.copy(alpha = DismissMath.backgroundAlpha(drag, height))),
    ) {
        HorizontalPager(
            state = pager,
            key = { items.getOrNull(it)?.uuid ?: it },
            userScrollEnabled = !zoom.zoomed,
            beyondViewportPageCount = 1,
            modifier = Modifier
                .fillMaxSize()
                .draggable(
                    dragState,
                    Orientation.Vertical,
                    enabled = !zoom.zoomed,
                    onDragStopped = { velocity ->
                        if (DismissMath.shouldDismiss(drag, velocity, dismissPx, flingPx)) {
                            onClose()
                        } else {
                            animate(drag, 0f, animationSpec = motion.spatial()) { v, _ -> drag = v }
                        }
                        crossed = false
                    },
                )
                .graphicsLayer {
                    val s = DismissMath.scale(drag, height)
                    scaleX = s
                    scaleY = s
                    translationY = drag
                },
        ) { page ->
            val item = items.getOrNull(page) ?: return@HorizontalPager
            val isCurrent = page == pager.currentPage
            val onTap = { chrome = !chrome }
            val onRemove = { confirmDelete = item }
            if (item.isVideo) {
                VaultVideoPage(store, item, player, isCurrent, chrome, onTap, onRemove)
            } else {
                VaultPhotoPage(store, item, if (isCurrent) zoom else null, ZoomLimits.doubleTapScale(doubleTapPercent), onTap, onRemove, onClose)
            }
        }

        val chromeAlpha = DismissMath.chromeAlpha(drag, with(density) { DismissMath.CHROME_FADE_DP.dp.toPx() })
        AnimatedVisibility(
            visible = chrome && current != null,
            enter = fadeIn(motion.effects()),
            exit = fadeOut(motion.effects()),
            modifier = Modifier.align(Alignment.TopCenter).graphicsLayer { alpha = chromeAlpha },
        ) {
            ViewerTopBar(current, onClose)
        }
    }

    val toolbarKey = remember { Any() }
    BarToolbar(toolbarKey, visible = chrome && current != null && drag == 0f) {
        val item = current ?: return@BarToolbar
        ViewerToolbar(
            actions = listOf(
                ToolbarAction("Export a copy", Icons.Outlined.SaveAlt, { onCopyOut(item) }, enabled = !movingOut),
                ToolbarAction("Info", Icons.Outlined.Info, { info = item }),
                ToolbarAction("Move out of Vault", Icons.Outlined.LockOpen, { onMoveOut(item) }, enabled = !movingOut),
                ToolbarAction("Delete", Icons.Outlined.DeleteForever, { confirmDelete = item }, enabled = !movingOut, destructive = true),
            ),
            onBlack = true,
        )
    }

    info?.let { item ->
        ModalBottomSheet(onDismissRequest = { info = null }) { VaultInfo(item) }
    }
    confirmDelete?.let { item ->
        DeleteForeverDialog(
            count = 1,
            onDismiss = { confirmDelete = null },
            onConfirm = {
                confirmDelete = null
                onDelete(item)
            },
        )
    }
}

@Composable
private fun ViewerTopBar(item: VaultItem?, onClose: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)))
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = Color.White) }
        if (item != null) {
            Text(
                VaultCopy.date(item.takenMs),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                modifier = Modifier.padding(start = Spacing.xs),
            )
        }
    }
}

@Composable
private fun VaultPhotoPage(
    store: VaultStore,
    item: VaultItem,
    zoom: ZoomState?,
    doubleTap: Float,
    onTap: () -> Unit,
    onRemove: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var damaged by remember(item.uuid) { mutableStateOf(false) }
    val screenPx = with(density) { max(configuration.screenWidthDp, configuration.screenHeightDp).dp.roundToPx() }
    val thumb = remember(store.sessionId, item.uuid) { ImageRequest.Builder(context).vaultImage(context, store, item, THUMB_PX).build() }
    val full = remember(store.sessionId, item.uuid, screenPx) { ImageRequest.Builder(context).vaultImage(context, store, item, screenPx, full = true).build() }
    val state = zoom
    LaunchedEffect(state, item.uuid) {
        if (state != null && item.width > 0 && item.height > 0) state.imageSize = Size(item.width.toFloat(), item.height.toFloat())
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { if (state != null && state.container != it.toSize()) { state.container = it.toSize(); state.reset() } }
            .semantics {
                contentDescription = VaultCopy.tileLabel(false, item.takenMs)
                if (state != null) {
                    customActions = listOf(
                        CustomAccessibilityAction("Zoom in") { state.stepZoom(scope, true, doubleTap); true },
                        CustomAccessibilityAction("Zoom out") { state.stepZoom(scope, false, doubleTap); true },
                        CustomAccessibilityAction("Close") { onClose(); true },
                    )
                }
            }
            .pointerInput(item.uuid, state) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { p -> state?.doubleTap(scope, p - Offset(size.width / 2f, size.height / 2f), doubleTap) },
                )
            }
            .pointerInput(item.uuid, state) { if (state != null) zoomGestures(state, scope) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (state != null) {
                        scaleX = state.scale
                        scaleY = state.scale
                        translationX = state.offset.x
                        translationY = state.offset.y
                    }
                },
        ) {
            AsyncImage(model = thumb, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            if (!damaged) {
                AsyncImage(
                    model = full,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                    onSuccess = { s ->
                        val size = s.painter.intrinsicSize
                        if (state != null && size.width > 0f) state.imageSize = size
                    },
                    onError = { damaged = true },
                )
            }
        }
        if (damaged) DamagedNotice(onRemove)
    }
}

/** Design 5.31: an item that fails to decrypt or decode says so and offers to remove it; it never crashes. */
@Composable
private fun DamagedNotice(onRemove: () -> Unit) {
    Column(
        Modifier
            .background(Color.Black.copy(alpha = 0.7f), MaterialTheme.shapes.large)
            .padding(Spacing.m),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Icon(Icons.Outlined.BrokenImage, contentDescription = null, tint = Color.White)
        Text(VaultCopy.DAMAGED_ITEM, color = Color.White, style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton(onClick = onRemove) { Text("Remove") }
    }
}

@Composable
private fun VaultVideoPage(
    store: VaultStore,
    item: VaultItem,
    player: VaultPlayer,
    isCurrent: Boolean,
    chrome: Boolean,
    onTap: () -> Unit,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val motion = LocalMotion.current
    val loaded = isCurrent && player.loaded == item.uuid
    val poster = remember(store.sessionId, item.uuid) { ImageRequest.Builder(context).vaultImage(context, store, item, THUMB_PX).build() }
    val aspect = when {
        loaded && player.aspect > 0f -> player.aspect
        item.width > 0 && item.height > 0 -> item.width / item.height.toFloat()
        else -> 1f
    }
    // Position is polled while playing: ExoPlayer has no position callback.
    LaunchedEffect(loaded, player.playing) {
        while (loaded && player.playing) {
            player.sync()
            delay(POSITION_POLL_MS)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(item.uuid) { detectTapGestures(onTap = { onTap() }) }
            .semantics { contentDescription = VaultCopy.tileLabel(true, item.takenMs) },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(aspect)) {
            if (loaded) VideoTexture(player, Modifier.fillMaxSize())
            if (!loaded || player.renderedId != item.uuid) {
                AsyncImage(model = poster, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
        }
        if (loaded && player.failed) {
            DamagedNotice(onRemove)
        } else {
            AnimatedVisibility(chrome || !player.playing, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
                IconButton(
                    onClick = player::toggle,
                    enabled = loaded,
                    modifier = Modifier.size(Spacing.touchTarget + Spacing.l).background(Color.Black.copy(alpha = 0.45f), CircleShape),
                ) {
                    Crossfade(player.playing, animationSpec = motion.effectsFast(), label = "play") { playing ->
                        Icon(
                            if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                            contentDescription = if (playing) "Pause" else "Play",
                            tint = Color.White,
                        )
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = loaded && chrome && !player.failed,
            enter = fadeIn(motion.effects()),
            exit = fadeOut(motion.effects()),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = AboveToolbar),
        ) {
            VideoBar(player)
        }
    }
}

@Composable
private fun VideoBar(player: VaultPlayer) {
    val duration = player.durationMs.coerceAtLeast(1L)
    val time = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
    Row(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))))
            .padding(horizontal = Spacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(formatDuration(player.positionMs), style = time, color = Color.White)
        Slider(
            value = (player.positionMs.toFloat() / duration).coerceIn(0f, 1f),
            onValueChange = { player.seekTo((it * duration).toLong()) },
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
            modifier = Modifier.weight(1f).padding(horizontal = Spacing.s).semantics { contentDescription = "Seek" },
        )
        Text(formatDuration(player.durationMs), style = time, color = Color.White)
    }
}

@Composable
private fun VideoTexture(player: VaultPlayer, modifier: Modifier) {
    var view by remember { mutableStateOf<TextureView?>(null) }
    AndroidView(factory = { TextureView(it).also { tv -> view = tv } }, modifier = modifier)
    DisposableEffect(view, player) {
        val tv = view
        if (tv != null) player.attach(tv)
        onDispose { if (tv != null) player.detach(tv) }
    }
}

@Composable
private fun VaultInfo(item: VaultItem) {
    val rows = buildList {
        add("Name" to item.name)
        add("Taken" to VaultCopy.date(item.takenMs))
        val size = VaultCopy.size(item.sizeBytes)
        add("Size" to if (item.width > 0 && item.height > 0) "$size, ${item.width} x ${item.height}" else size)
        if (item.isVideo && item.durationMs > 0) add("Length" to formatDuration(item.durationMs))
        if (item.album.isNotBlank()) add("Came from" to item.album)
        add("Added to the Vault" to VaultCopy.date(item.importedMs))
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.screenMargin)
            .padding(bottom = Spacing.l),
        verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        Text("Details", style = MaterialTheme.typography.titleLarge)
        for ((label, value) in rows) {
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Hides the system bars with the chrome (a swipe brings them back) and keeps their icons light on black. */
@Composable
private fun ViewerBarsEffect(visible: Boolean) {
    val view = LocalView.current
    val activity = LocalActivity.current ?: return
    val controller = remember(activity) { WindowCompat.getInsetsController(activity.window, view) }
    DisposableEffect(controller) {
        val status = controller.isAppearanceLightStatusBars
        val nav = controller.isAppearanceLightNavigationBars
        val behavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = behavior
            controller.isAppearanceLightStatusBars = status
            controller.isAppearanceLightNavigationBars = nav
        }
    }
    SideEffect {
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
    }
    LaunchedEffect(visible) {
        if (visible) controller.show(WindowInsetsCompat.Type.systemBars()) else controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}

/**
 * One player for the viewer, reading through [VaultDataSource]: the stored file is decrypted as ExoPlayer reads it,
 * into its own buffers, with no plain copy on disk. Only the settled page's video is loaded.
 */
@OptIn(UnstableApi::class)
@Stable
private class VaultPlayer(context: Context, store: VaultStore) {
    private val player: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(ProgressiveMediaSource.Factory(VaultDataSource.Factory { store.takeIf { it.isOpen } }))
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .build()

    var loaded by mutableStateOf<String?>(null)
        private set
    var renderedId by mutableStateOf<String?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var aspect by mutableFloatStateOf(0f)
        private set

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                player.duration.takeIf { it != C.TIME_UNSET }?.let { durationMs = it }
                if (playbackState == Player.STATE_ENDED) positionMs = durationMs
            }

            override fun onPlayerError(error: PlaybackException) {
                failed = true
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            }

            override fun onRenderedFirstFrame() {
                renderedId = loaded
            }
        })
    }

    fun bind(item: VaultItem?) {
        if (item?.uuid == loaded) return
        renderedId = null
        failed = false
        aspect = 0f
        positionMs = 0
        durationMs = item?.durationMs ?: 0
        loaded = item?.uuid
        if (item == null) {
            player.stop()
            player.clearMediaItems()
            return
        }
        player.setMediaItem(PlayerItem.fromUri(VaultDataSource.uriFor(item.uuid)))
        player.playWhenReady = true
        player.prepare()
    }

    fun attach(view: TextureView) = player.setVideoTextureView(view)

    fun detach(view: TextureView) = player.clearVideoTextureView(view)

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

    fun release() = player.release()
}

@Composable
private fun rememberVaultPlayer(store: VaultStore): VaultPlayer {
    val context = LocalContext.current
    val player = remember(store) { VaultPlayer(context.applicationContext, store) }
    DisposableEffect(player) { onDispose { player.release() } }
    return player
}

private const val THUMB_PX = 512
private const val POSITION_POLL_MS = 250L
