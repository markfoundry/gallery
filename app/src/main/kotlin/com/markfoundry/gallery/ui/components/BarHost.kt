package com.markfoundry.gallery.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ui.theme.BarSizes
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing

/** Adds or replaces the request for [key]. A replaced request keeps its place, so an older screen updating never jumps on top. */
internal fun <T> List<Pair<Any, T>>.withRequest(key: Any, value: T): List<Pair<Any, T>> {
    val i = indexOfFirst { it.first == key }
    return if (i < 0) this + (key to value) else toMutableList().also { it[i] = key to value }
}

internal fun <T> List<Pair<Any, T>>.withoutRequest(key: Any): List<Pair<Any, T>> = filterNot { it.first == key }

/**
 * Hide-on-scroll for the navigation bar (design 7.7): hides once the list has scrolled down by [thresholdPx] and comes
 * back once it has scrolled up by as much. [onScroll] takes nested-scroll deltas (negative = finger moving up, the
 * list scrolling down).
 */
class ScrollHide(private val thresholdPx: Float) {
    var hidden = false
        private set
    private var run = 0f

    fun onScroll(dy: Float): Boolean {
        if (dy == 0f) return hidden
        if (run != 0f && (dy < 0) != (run < 0)) run = 0f
        run += dy
        if (!hidden && run <= -thresholdPx) {
            hidden = true
            run = 0f
        } else if (hidden && run >= thresholdPx) {
            hidden = false
            run = 0f
        }
        return hidden
    }

    fun reset() {
        hidden = false
        run = 0f
    }
}

/**
 * The state of the one bottom slot (design 6.2). Screens never draw their own bottom bar: they ask for a toolbar with
 * [setToolbar] (usually through [BarToolbar]) and give it back with [clear]. The newest request is shown; when none
 * is left the slot shows the navigation bar on tab roots and nothing elsewhere.
 */
@Stable
class BarHostState internal constructor(thresholdPx: Float) {
    private var requests by mutableStateOf(emptyList<Pair<Any, @Composable () -> Unit>>())

    /** Shows [content] in the bottom slot until [clear] with the same [key]. Calling it again for [key] replaces the content in place. */
    fun setToolbar(key: Any, content: @Composable () -> Unit) {
        requests = requests.withRequest(key, content)
    }

    fun clear(key: Any) {
        requests = requests.withoutRequest(key)
    }

    /** The key of the toolbar on show, or null when the slot shows the navigation bar (or nothing). */
    val toolbarKey: Any? get() = requests.lastOrNull()?.first

    internal val toolbar: Pair<Any, @Composable () -> Unit>? get() = requests.lastOrNull()

    private val hide = ScrollHide(thresholdPx)
    internal var hideOnScroll = false
    internal var hiddenByScroll by mutableStateOf(false)
        private set

    /** Attach to the content (`Modifier.nestedScroll`) so `hideBarsOnScroll` can follow its scrolling. Consumes nothing. */
    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (hideOnScroll) hiddenByScroll = hide.onScroll(available.y)
            return Offset.Zero
        }
    }

    /** Brings a hidden navigation bar back (a new screen, a tab change). */
    fun showBar() {
        hide.reset()
        hiddenByScroll = false
    }
}

@Composable
fun rememberBarHostState(): BarHostState {
    val threshold = with(LocalDensity.current) { Spacing.barBottom.toPx() }
    return remember { BarHostState(threshold) }
}

/** Provided by the shell: `LocalBarHost.current.setToolbar(key, content)` / `clear(key)`. */
val LocalBarHost = staticCompositionLocalOf<BarHostState> { error("no BarHost: only screens inside AppRoot have a bottom slot") }

/**
 * Bottom padding that lets content scroll clear of the slot: 104 dp + the system bar for anything floating, the docked
 * bar's height + the system bar for a docked bar, the system bar alone when the slot is empty. The shell provides it
 * from [clearanceFor] for each screen's own route; 0 outside the shell.
 */
val LocalBarClearance = compositionLocalOf { 0.dp }

/**
 * Shows [content] in the bottom slot while this is composed and [visible]; for example the selection toolbar while a
 * selection is active. The content always draws its latest version. It is composed by the shell, so it sees the
 * shell's composition locals, not ones the screen provides around this call.
 */
@Composable
fun BarToolbar(key: Any, visible: Boolean = true, content: @Composable () -> Unit) {
    val host = LocalBarHost.current
    val latest = rememberUpdatedState(content)
    val slot = remember<@Composable () -> Unit> { { latest.value() } }
    DisposableEffect(host, key, visible) {
        if (visible) host.setToolbar(key, slot)
        onDispose { host.clear(key) }
    }
}

@Immutable
private data class Shown(val key: Any?, val content: (@Composable () -> Unit)?, val floating: Boolean)

private object NavKey

/** Height Material's docked navigation bar takes above the system bar. */
private val DOCKED_BAR_HEIGHT = BarSizes.docked

/**
 * [LocalBarClearance] for what the slot shows: a [toolbar] (always floating), else the [navBar] ([docked] or
 * floating), else nothing. The shell provides it to each screen for that screen's own route, so a tab root leaving
 * for a pushed screen, or coming back, keeps its padding (published once for the route on top, Photos at its far end
 * scrolled back to fill the room as it left, and came back 104 dp short).
 */
internal fun clearanceFor(toolbar: Boolean, navBar: Boolean, docked: Boolean, inset: Dp): Dp = when {
    toolbar || navBar && !docked -> Spacing.barClearance + inset
    navBar -> DOCKED_BAR_HEIGHT + inset
    else -> inset
}

/**
 * The bottom slot (design 6.2 and 7.7). Shows the newest toolbar request, else [navBar] (null on pushed screens),
 * else nothing. Changing between them is one container: size on the spatial spring, the outgoing content fading out in
 * 80 ms and the incoming fading in over 120 ms after 60 ms. Floating things sit 24 dp above the system bar; a
 * [docked] bar sits on it. With [hideOnScroll] the navigation bar (never a toolbar) slides away while the content
 * scrolls down. [above] is drawn just over the bar (access banners).
 */
@Composable
fun BarHost(
    state: BarHostState,
    navBar: (@Composable () -> Unit)?,
    docked: Boolean,
    hideOnScroll: Boolean,
    modifier: Modifier = Modifier,
    above: @Composable () -> Unit = {},
) {
    val motion = LocalMotion.current
    val inset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val toolbar = state.toolbar
    val shown = when {
        toolbar != null -> Shown(toolbar.first, toolbar.second, floating = true)
        navBar != null -> Shown(NavKey, navBar, floating = !docked)
        else -> Shown(null, null, floating = false)
    }
    SideEffect { state.hideOnScroll = hideOnScroll }
    LaunchedEffect(hideOnScroll) { if (!hideOnScroll) state.showBar() }
    val hidden = hideOnScroll && state.hiddenByScroll && shown.key === NavKey
    val drop by animateDpAsState(
        if (hidden) (if (shown.floating) Spacing.barHeight + Spacing.barBottom else DOCKED_BAR_HEIGHT) + inset else 0.dp,
        motion.spatial(),
        label = "barHide",
    )

    // Design 8: the bottom slot (navigation bar or a toolbar) is last in TalkBack's order though it draws on top.
    Column(modifier.fillMaxWidth().semantics { isTraversalGroup = true; traversalIndex = 1f }, horizontalAlignment = Alignment.CenterHorizontally) {
        above()
        AnimatedContent(
            targetState = shown,
            contentKey = { it.key },
            transitionSpec = {
                (fadeIn(motion.tweenOrFade(120, delayMs = 60)) togetherWith fadeOut(motion.tweenOrFade(80)))
                    .using(SizeTransform(clip = false) { _, _ -> motion.spatial() })
            },
            contentAlignment = Alignment.BottomCenter,
            modifier = Modifier.fillMaxWidth().graphicsLayer { translationY = drop.toPx() },
            label = "barMorph",
        ) { s ->
            val content = s.content ?: return@AnimatedContent
            if (s.floating) {
                Box(Modifier.fillMaxWidth().padding(bottom = inset + Spacing.barBottom), contentAlignment = Alignment.BottomCenter) { content() }
            } else {
                content()
            }
        }
    }
}
