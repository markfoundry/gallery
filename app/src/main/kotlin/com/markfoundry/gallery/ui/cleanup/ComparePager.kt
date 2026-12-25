package com.markfoundry.gallery.ui.cleanup

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.core.view.WindowCompat
import coil3.compose.AsyncImage
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.CleanupFormat
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.OnBlack
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dottedBorder
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.privacy.PrivateText
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import kotlinx.coroutines.launch

/** A long press asked to compare: page through [items] (a set, or a review list) from [index]. */
@Immutable
internal data class CompareRequest(val items: List<MediaItem>, val index: Int)

/**
 * The compare view (design 5.35: a long press opens the item where swiping pages through its set only, with a "1 of 3"
 * pill and a "Keep this one" button; 5.36 uses it for the review lists too). Black, full screen over the screen it was
 * opened from; it fades and scales in from 0.92 (dialogs, 7.6) and closes with Back or the close button. A double tap
 * zooms to 2.5x at the finger and a drag then pans; paging waits until the photo is back at 1x. [action] is the button
 * under the photo for the item on show; [badge] an optional pill next to the caption ("Keep", "Best"); videos show
 * their poster and, when [onPlay] is given, a play button that hands them to the real viewer.
 */
@Composable
internal fun ComparePager(
    request: CompareRequest?,
    onClose: () -> Unit,
    badge: (MediaItem) -> String? = { null },
    onPlay: ((MediaItem) -> Unit)? = null,
    action: @Composable (MediaItem) -> Unit,
) {
    val motion = LocalMotion.current
    // The last request stays composed while the view animates out.
    var last by remember { mutableStateOf(request) }
    if (request != null) last = request
    AnimatedVisibility(
        visible = request != null,
        enter = fadeIn(motion.effects()) + scaleIn(motion.spatial(), initialScale = DIALOG_FROM),
        exit = fadeOut(motion.effects()) + scaleOut(motion.spatial(), targetScale = DIALOG_FROM),
    ) {
        val shown = last ?: return@AnimatedVisibility
        if (shown.items.isEmpty()) return@AnimatedVisibility
        BackHandler(enabled = request != null, onBack = onClose)
        LightSystemBarIcons()
        // Always black: under Dot its content gets the dark scheme, or the buttons are black on black in the light theme.
        OnBlack { ComparePages(shown, onClose, badge, onPlay, action) }
    }
}

/** Dialogs and this view scale from 0.92 (design 7.6). */
private const val DIALOG_FROM = 0.92f

@Composable
private fun ComparePages(
    request: CompareRequest,
    onClose: () -> Unit,
    badge: (MediaItem) -> String?,
    onPlay: ((MediaItem) -> Unit)?,
    action: @Composable (MediaItem) -> Unit,
) {
    val items = request.items
    val pager = rememberPagerState(initialPage = request.index.coerceIn(0, items.lastIndex)) { items.size }
    var zoomed by remember { mutableStateOf(false) }
    LaunchedEffect(pager.currentPage) { zoomed = false }
    val current = items[pager.currentPage.coerceIn(0, items.lastIndex)]
    val dot = LocalUiStyle.current.isDot
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pager,
            key = { items[it].id },
            userScrollEnabled = !zoomed,
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            ZoomPage(items[page], active = page == pager.currentPage, onZoomed = { zoomed = it }, onPlay = onPlay)
        }
        // Top: close and the "2 of 3" pill on a scrim (design 2.9: black 58% to 0).
        Row(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = TOP_SCRIM), Color.Transparent)))
                .statusBarsPadding()
                .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolbarIconButton(ToolbarAction("Close", Icons.Outlined.Close, onClose), tint = Color.White)
            Spacer(Modifier.weight(1f))
            val count = "${pager.currentPage + 1} of ${items.size}"
            Text(
                dotCase(count),
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = TABULAR),
                color = Color.White,
                modifier = Modifier
                    .background(Color.Black.copy(alpha = PILL_ALPHA), GalleryShape.full)
                    // Dot: a dotted white outline, like the viewer's overlay chip.
                    .then(if (dot) Modifier.dottedBorder(Color.White, GalleryShape.full) else Modifier)
                    .padding(horizontal = Spacing.sm, vertical = Spacing.xs)
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        // Dot shows capitals; TalkBack still hears the words as written.
                        if (dot) contentDescription = count
                    },
            )
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.size(Spacing.touchTarget))
        }
        // Bottom: what this copy is, and the button (design 2.9: black 0% to 60%).
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = BOTTOM_SCRIM))))
                .navigationBarsPadding()
                .padding(start = Spacing.m, end = Spacing.m, top = Spacing.xl, bottom = Spacing.m),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            val motion = LocalMotion.current
            AnimatedContent(current, contentKey = { it.id }, transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effectsFast()) }, label = "caption") { item ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    badge(item)?.let { KeepPill(it) }
                    Text(
                        caption(item),
                        style = MaterialTheme.typography.bodyMedium.monoIfDot(),
                        color = Color.White,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            action(current)
        }
    }
}

private const val TOP_SCRIM = 0.58f
private const val BOTTOM_SCRIM = 0.6f

/** "Camera, 4080 × 3060, 3 MB". */
private fun caption(item: MediaItem): String =
    listOfNotNull(CleanupText.folder(item), MediaFormat.resolution(item.width, item.height), CleanupFormat.size(item.sizeBytes)).joinToString(", ")

/**
 * One photo: the thumbnail at once, the full image over it when decoded. Double tap zooms in at the finger with the
 * spatial spring (a snap under reduced motion) and back out; while zoomed a drag pans, kept inside the photo.
 */
@Composable
private fun ZoomPage(item: MediaItem, active: Boolean, onZoomed: (Boolean) -> Unit, onPlay: ((MediaItem) -> Unit)?) {
    val motion = LocalMotion.current
    val dot = LocalUiStyle.current.isDot
    val scope = rememberCoroutineScope()
    val zoom = remember { Animatable(0f) }
    var focus by remember { mutableStateOf(Offset.Zero) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(active) {
        if (!active) {
            zoom.snapTo(0f)
            pan = Offset.Zero
        }
    }
    fun scale() = 1f + (CleanupSpec.ZOOM - 1f) * zoom.value
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(item.id) {
                detectTapGestures(
                    onDoubleTap = { tap ->
                        scope.launch {
                            if (zoom.targetValue > 0f) {
                                onZoomed(false)
                                zoom.animateTo(0f, motion.spatial())
                                pan = Offset.Zero
                            } else {
                                // Keep the tapped point under the finger: it moves by (tap - centre) x (scale - 1).
                                focus = Offset(size.width / 2f - tap.x, size.height / 2f - tap.y) * (CleanupSpec.ZOOM - 1f)
                                pan = Offset.Zero
                                onZoomed(true)
                                zoom.animateTo(1f, motion.spatial())
                            }
                        }
                    },
                )
            }
            .then(
                if (zoom.targetValue > 0f) {
                    Modifier.pointerInput(item.id, "pan") {
                        detectDragGestures { change, drag ->
                            change.consume()
                            val limitX = (CleanupSpec.ZOOM - 1f) * size.width / 2f
                            val limitY = (CleanupSpec.ZOOM - 1f) * size.height / 2f
                            val next = focus + pan + drag
                            val clamped = Offset(next.x.coerceIn(-limitX, limitX), next.y.coerceIn(-limitY, limitY))
                            pan = clamped - focus
                        }
                    }
                } else {
                    Modifier
                },
            )
            .graphicsLayer {
                val s = scale()
                scaleX = s
                scaleY = s
                translationX = (focus.x + pan.x) * zoom.value
                translationY = (focus.y + pan.y) * zoom.value
            },
    ) {
        Images(item)
        if (item.isVideo && onPlay != null) {
            IconButton(
                onClick = { onPlay(item) },
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(Spacing.touchTarget + Spacing.m)
                    .background(Color.Black.copy(alpha = PILL_ALPHA), CircleShape)
                    .then(if (dot) Modifier.dottedBorder(Color.White, CircleShape) else Modifier)
                    .semantics { contentDescription = PrivateText.playLabel(item.name, PrivateBlur.current.isBlurred(item)) },
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(Spacing.xl))
            }
        }
    }
}

@Composable
private fun BoxScope.Images(item: MediaItem) {
    AsyncImage(model = MediaThumb.of(item, PREVIEW_THUMB_PX), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
    // Videos stay on their poster; photos get the full image (Coil decodes it at the screen's size), unless the folder
    // is blurred (docs/PRIVATE-BLUR.md): then the blurred picture is all this view shows.
    if (!item.isVideo && !PrivateBlur.current.isBlurred(item)) {
        AsyncImage(model = item.uri, contentDescription = item.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
    }
}

private const val PREVIEW_THUMB_PX = 640

/** White status and navigation bar icons over the black view; the previous look comes back when it closes. */
@Composable
private fun LightSystemBarIcons() {
    val view = LocalView.current
    val activity = LocalActivity.current ?: return
    val controller = remember(activity) { WindowCompat.getInsetsController(activity.window, view) }
    DisposableEffect(controller) {
        val status = controller.isAppearanceLightStatusBars
        val nav = controller.isAppearanceLightNavigationBars
        onDispose {
            controller.isAppearanceLightStatusBars = status
            controller.isAppearanceLightNavigationBars = nav
        }
    }
    // Every recomposition: the theme sets these too, and this view must win while it is open.
    SideEffect {
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
    }
}
