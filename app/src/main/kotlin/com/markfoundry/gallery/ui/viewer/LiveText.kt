package com.markfoundry.gallery.ui.viewer

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CopyAll
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.ocr.LiveTextRuntime
import com.markfoundry.gallery.ml.ocr.OcrLine
import com.markfoundry.gallery.ml.ocr.OcrResult
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.dot.SignalDot
import com.markfoundry.gallery.ui.models.rememberModelDownloads
import com.markfoundry.gallery.ui.settings.LiveTextText
import com.markfoundry.gallery.ui.theme.DotPalette
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.ViewerSizes
import com.markfoundry.gallery.ui.theme.isDot
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * Live Text in the viewer: the text found in the photo on screen, whether its overlay is open, and which lines are picked.
 * The photo is read once it settles (see [rememberLiveText]); nothing here is saved.
 */
@Stable
internal class LiveTextState {
    /** The photo the lines belong to; null while it is being read or nothing was found. */
    var shownId by mutableStateOf<Long?>(null)
        private set
    var lines by mutableStateOf<List<OcrLine>>(emptyList())
        private set
    var open by mutableStateOf(false)
        private set
    var selected by mutableStateOf<Set<Int>>(emptySet())
        private set

    /** Where the Live Text model files stand; null until the first answer. */
    var modelUi by mutableStateOf<ModelUi?>(null)
        internal set

    /** The user tapped "Get Live Text" in this run. */
    var asked by mutableStateOf(false)
        internal set

    /** Asks for the model files (the consent sheet, or the download at once when allowed). Set by [rememberLiveText]. */
    var askModel: () -> Unit = {}
        internal set

    /** Whether "Get Live Text" is offered (the caller adds that the photo is one Live Text can read). */
    val offering: Boolean get() = LiveTextOffer.shows(modelUi, asked)

    /** Whether the Text chip shows for photo [id]: it has lines, and they were read for this very photo. */
    fun found(id: Long): Boolean = shownId == id && lines.isNotEmpty()

    fun show(id: Long, result: OcrResult?) {
        lines = result?.lines.orEmpty()
        shownId = id.takeIf { lines.isNotEmpty() }
        selected = emptySet()
    }

    fun clear() {
        shownId = null
        lines = emptyList()
        open = false
        selected = emptySet()
    }

    fun toggleOpen() {
        open = !open
        if (!open) selected = emptySet()
    }

    fun close() {
        open = false
        selected = emptySet()
    }

    fun toggleLine(index: Int) {
        if (index in lines.indices) selected = LiveTextPick.toggle(selected, index)
    }
}

/**
 * Reads [item] (the settled photo) for text once it has stayed put for [SETTLE_MS], off the main thread. A swipe changes
 * [item], which cancels the read between its steps (the engine checks). Only photos of the library are read ([LiveTextPick.readable]);
 * with Live Text off, or without its downloaded model files, nothing runs ([LiveTextState.offering] says whether to offer them).
 */
@Composable
internal fun rememberLiveText(item: MediaItem?, enabled: Boolean): LiveTextState {
    val context = LocalContext.current.applicationContext
    val state = remember { LiveTextState() }
    val downloads = rememberModelDownloads()
    val target = item?.takeIf { enabled && LiveTextPick.readable(it) }
    state.askModel = {
        LiveTextRuntime.get(context).offerAsked = true
        state.asked = true
        downloads.request(ModelCatalog.OCR)
    }
    // The model files are downloaded on request: follow where they stand, so a finished download starts reading at once.
    LaunchedEffect(Unit) {
        state.asked = LiveTextRuntime.get(context).offerAsked
        ModelRuntime.get(context).ui(ModelCatalog.OCR).collect { state.modelUi = it }
    }
    val ready = state.modelUi is ModelUi.Ready
    LaunchedEffect(target?.id, target?.modifiedSec, ready) {
        state.clear()
        if (target == null || !ready) return@LaunchedEffect
        val runtime = LiveTextRuntime.get(context)
        val cached = runtime.cache.get(target.id, target.modifiedSec)
        if (cached == null) delay(SETTLE_MS)
        state.show(target.id, cached ?: runtime.read(target.id, target.modifiedSec))
    }
    return state
}

/** A photo must stay on screen this long before it is read, so paging quickly through a burst costs nothing. */
private const val SETTLE_MS = 250L

/**
 * The "Text" chip (like the Motion chip): black 50% while the overlay is closed, white with black text while open, with the
 * selection count as its label. Dot: it stays black and dotted, with a signal dot while open.
 */
@Composable
internal fun LiveTextChip(open: Boolean, selectedCount: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalMotion.current
    val dot = LocalUiStyle.current.isDot
    val container by animateColorAsState(if (open && !dot) Color.White else Color.Black.copy(alpha = 0.5f), tokens.effects(), label = "textChip")
    val content by animateColorAsState(if (open && !dot) Color.Black else Color.White, tokens.effects(), label = "textChipText")
    val label = if (open) LiveTextPick.hint(selectedCount) else "Text"
    OverlayChip(
        text = label,
        icon = Icons.Outlined.TextFields,
        container = container,
        content = content,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = if (open) "Text in this photo, $label. Double tap to close." else "Text in this photo. Double tap to select it."
            },
        leading = if (open && dot) ({ SignalDot(color = Color(DotPalette.SIGNAL_DARK)) }) else null,
    )
}

/** "Get Live Text": the chip a photo shows while the model files are not on the phone. Tapping it asks (the consent sheet comes first). */
@Composable
internal fun LiveTextOfferChip(onClick: () -> Unit, modifier: Modifier = Modifier) {
    OverlayChip(
        text = LiveTextText.OFFER_CHIP,
        icon = Icons.Outlined.CloudDownload,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = LiveTextText.OFFER_DESCRIPTION },
    )
}

/** The toolbar while the overlay is open: Copy (the picked lines), Copy all, Share text, Done. */
internal fun liveTextActions(
    live: LiveTextState,
    context: Context,
    say: (String) -> Unit,
): List<ToolbarAction> = listOf(
    ToolbarAction("Copy", Icons.Outlined.ContentCopy, {
        LiveTextActions.copy(context, LiveTextPick.text(live.lines, live.selected))
        say("Copied")
    }, enabled = live.selected.isNotEmpty()),
    ToolbarAction("Copy all", Icons.Outlined.CopyAll, {
        LiveTextActions.copy(context, LiveTextPick.allText(live.lines))
        say("Copied all the text")
    }),
    ToolbarAction("Share text", Icons.Outlined.Share, {
        if (!LiveTextActions.share(context, LiveTextPick.shareText(live.lines, live.selected))) say("No app on this phone can take text")
    }),
    ToolbarAction("Done", Icons.Outlined.CheckCircle, { live.close() }),
)

/** Clipboard and share sheet. The text never leaves the phone except where the user sends it. */
internal object LiveTextActions {
    fun copy(context: Context, text: String) {
        if (text.isEmpty()) return
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Text from a photo", text))
    }

    /** False when no app takes plain text. */
    fun share(context: Context, text: String): Boolean {
        if (text.isEmpty()) return false
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        return try {
            context.startActivity(Intent.createChooser(send, "Share text").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}

/**
 * The lines over the photo, in the zoomed layer so they follow pinch and pan (the quads are fractions of the photo).
 * Tapping a line picks it or lets it go; a tap near one counts. Taps are not consumed, so double-tap zoom and the pager
 * keep working. [item] is the page this overlay is on: only the photo the lines were read for shows them.
 */
@Composable
internal fun BoxScope.LiveTextOverlay(item: MediaItem, live: LiveTextState, zoom: ZoomState) {
    val motion = LocalMotion.current
    AnimatedVisibility(
        visible = live.open && live.shownId == item.id,
        enter = fadeIn(motion.effects()),
        exit = fadeOut(motion.effectsFast()),
        modifier = Modifier.matchParentSize(),
    ) {
        LiveTextLines(live, zoom)
    }
}

@Composable
private fun LiveTextLines(live: LiveTextState, zoom: ZoomState) {
    val dot = LocalUiStyle.current.isDot
    // The tint of a picked line: the theme's colour, or Dot's signal red (Dot's own primary is black or white).
    val pick = if (dot) Color(DotPalette.SIGNAL_DARK) else MaterialTheme.colorScheme.primary
    val density = LocalDensity.current
    val stroke = with(density) { ViewerSizes.motionRingStroke.toPx() }
    val gap = with(density) { DotSizes.dottedGap.toPx() }
    val slop = with(density) { (Spacing.touchTarget / 2).toPx() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val box by rememberUpdatedState(size)
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .pointerInput(live) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                    if ((up.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
                    if (up.uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis) return@awaitEachGesture
                    val w = box.width.toFloat()
                    val h = box.height.toFloat()
                    // The slop is a distance on the screen; this layer is zoomed, so it is that much smaller in here.
                    val hit = LiveTextPick.hit(live.lines.map { it.quad.scaled(w, h) }, up.position.x, up.position.y, slop / zoom.scale.coerceAtLeast(1f))
                    if (hit != null) live.toggleLine(hit)
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            // Strokes keep their screen width however far the photo is zoomed.
            val s = zoom.scale.coerceAtLeast(1f)
            for ((i, line) in live.lines.withIndex()) drawLine(line, i in live.selected, dot, pick, stroke / s, gap / s)
        }
        // TalkBack: one checkbox per line, in reading order, over the line's box.
        for ((i, line) in live.lines.withIndex()) {
            val q = line.quad.points
            val left = q.minOf { it.x }
            val top = q.minOf { it.y }
            val w = q.maxOf { it.x } - left
            val h = q.maxOf { it.y } - top
            Box(
                Modifier
                    .offset { IntOffset((left * size.width).roundToInt(), (top * size.height).roundToInt()) }
                    .size(with(density) { (w * size.width).toDp() }, with(density) { (h * size.height).toDp() })
                    .semantics {
                        contentDescription = line.text
                        role = Role.Checkbox
                        toggleableState = if (i in live.selected) ToggleableState.On else ToggleableState.Off
                        onClick(label = if (i in live.selected) "Unselect line" else "Select line") {
                            live.toggleLine(i)
                            true
                        }
                    },
            )
        }
    }
}

/**
 * One line's outline: white over a dark halo, so it shows on a white page and a black one. Standard: a solid outline, and a
 * [pick] fill once picked. Dot: a dotted outline ("could be picked"), solid once picked ("this is a thing", DESIGN-DOT 3.3).
 * The box is grown a little first: the detector's box hugs the glyphs, and an outline on the glyphs would hide their edges.
 */
private fun DrawScope.drawLine(line: OcrLine, picked: Boolean, dot: Boolean, pick: Color, stroke: Float, gap: Float) {
    val raw = line.quad.scaled(size.width, size.height)
    val q = raw.grown(maxOf(raw.height * GROW, stroke * 2f))
    val path = Path().apply {
        moveTo(q.tl.x, q.tl.y)
        lineTo(q.tr.x, q.tr.y)
        lineTo(q.br.x, q.br.y)
        lineTo(q.bl.x, q.bl.y)
        close()
    }
    if (picked) drawPath(path, pick.copy(alpha = if (dot) PICKED_DOT_FILL else PICKED_FILL), style = Fill)
    val dotted = dot && !picked
    fun style(width: Float) = if (dotted) {
        Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.01f, gap), 0f))
    } else {
        Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)
    }
    drawPath(path, Color.Black.copy(alpha = HALO), style = style(stroke * HALO_WIDTH))
    drawPath(path, Color.White, style = style(stroke))
}

/** How much a line's box grows for drawing, as a share of its height. */
private const val GROW = 0.18f
private const val PICKED_FILL = 0.4f
private const val PICKED_DOT_FILL = 0.35f
private const val HALO = 0.6f
private const val HALO_WIDTH = 2.5f
