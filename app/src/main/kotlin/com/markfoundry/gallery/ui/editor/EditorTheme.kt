package com.markfoundry.gallery.ui.editor

import androidx.activity.compose.LocalActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.theme.AccentSeeds
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.dynamicColorAvailable
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.dotScheme
import com.markfoundry.gallery.ui.theme.galleryColorScheme
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.toColorScheme

/** The editor's own near-black (5.11), the same in every theme so colour judgement is never skewed. */
internal val EditorBackground = Color(0xFF0B0B0A)

/**
 * The editor is always dark (5.11): the dark scheme of the user's accent (or wallpaper colours) on [EditorBackground];
 * under the Dot style the Dot dark scheme (black, white and the signal red, never the wallpaper's colours; DESIGN-DOT
 * 3.1), read from [LocalUiStyle] because [settings] may be null. With [settings] the scheme is exact. Without them (the shell does not pass them yet) it is read from the app's
 * current scheme: a dark one is used as is; a light one is matched to its accent by primary colour, or to the
 * wallpaper's light scheme; anything else falls back to the default accent.
 */
@Composable
internal fun EditorTheme(settings: AppSettings?, content: @Composable (handBack: () -> Unit) -> Unit) {
    val outer = MaterialTheme.colorScheme
    val appLight = outer.background.luminance() >= 0.5f
    val context = LocalContext.current
    val dot = LocalUiStyle.current.isDot
    val scheme = remember(settings, outer.primary, outer.background, dot) {
        if (dot) return@remember dotScheme(dark = true).toColorScheme(dark = true)
        val base = when {
            settings != null -> {
                val wallpaper = if (settings.dynamicColor && dynamicColorAvailable()) dynamicDarkColorScheme(context) else null
                galleryColorScheme(settings.accent, dark = true, amoled = false, wallpaper = wallpaper, neutralSurfaces = settings.neutralSurfaces)
            }
            outer.background.luminance() < 0.5f -> outer
            else -> {
                val accent = EditorSchemes.accentForLightPrimary(outer.primary.toArgb())
                val wallpaperLight = if (accent == null && dynamicColorAvailable()) dynamicLightColorScheme(context) else null
                // The check is repeated (wallpaperLight is only ever set when it holds) so lint sees the API 31 guard on the call below.
                if (dynamicColorAvailable() && wallpaperLight != null && wallpaperLight.primary == outer.primary) {
                    galleryColorScheme(AppSettings.DEFAULT_ACCENT, dark = true, amoled = false, wallpaper = dynamicDarkColorScheme(context), neutralSurfaces = true)
                } else {
                    galleryColorScheme(accent ?: AppSettings.DEFAULT_ACCENT, dark = true, amoled = false, wallpaper = null, neutralSurfaces = true)
                }
            }
        }
        base.editorSurfaces()
    }
    val handBack = lightSystemBarIcons(appLight)
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) { content(handBack) }
}

private fun ColorScheme.editorSurfaces(): ColorScheme = copy(background = EditorBackground, surface = EditorBackground, surfaceDim = EditorBackground)

/**
 * White status and navigation bar icons while the editor is open. Returns the hand-back to call just before leaving:
 * it puts the app's icons ([appLight] = dark icons) back and stops holding ours, so the screen we return to (the
 * viewer, which notes the icons when it comes back and restores them when it goes) notes the app's, not the editor's.
 */
@Composable
private fun lightSystemBarIcons(appLight: Boolean): () -> Unit {
    val view = LocalView.current
    val activity = LocalActivity.current ?: return {}
    val controller = remember(activity) { WindowCompat.getInsetsController(activity.window, view) }
    val held = remember { BooleanArray(1) { true } }
    DisposableEffect(controller) {
        val status = controller.isAppearanceLightStatusBars
        val nav = controller.isAppearanceLightNavigationBars
        onDispose {
            controller.isAppearanceLightStatusBars = status
            controller.isAppearanceLightNavigationBars = nav
        }
    }
    fun lightIcons() {
        if (!held[0]) return
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
    }
    // Every recomposition: the app theme sets these too, and the editor must win while it is open.
    SideEffect { lightIcons() }
    // The screen we came from (the viewer) puts its own icons back when it leaves, which lands after ours: hold them
    // through the enter transition (the entry is resumed when it ends) and a few frames after.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(controller, lifecycle) {
        var settled = 0
        while (settled < SETTLE_FRAMES && held[0]) {
            lightIcons()
            withFrameNanos { }
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) settled++
        }
    }
    val latestAppLight by rememberUpdatedState(appLight)
    return remember(controller) {
        {
            held[0] = false
            controller.isAppearanceLightStatusBars = latestAppLight
            controller.isAppearanceLightNavigationBars = latestAppLight
        }
    }
}

private const val SETTLE_FRAMES = 5

internal object EditorSchemes {
    /** The accent whose light primary is [argb], or null (wallpaper colours, or a theme mid-animation). */
    fun accentForLightPrimary(argb: Int): Int? = AccentSeeds.indexOfFirst { it.lightPrimary == argb }.takeIf { it >= 0 }
}

/**
 * Every size the editor uses, from the design's numbers (5.11 to 5.15) on the [Spacing] and [Corners] scale, so the
 * screens hold no raw dp.
 */
internal object EditorMetrics {
    val canvasMargin: Dp = Spacing.m
    /** Canvas corners while editing. */
    val canvasCorner: Dp = Spacing.s
    val topBarHeight: Dp = Spacing.barHeight
    /** Tool tab pill, 64 x 36. */
    val toolPillWidth: Dp = Spacing.barHeight
    val toolPillHeight: Dp = Spacing.xl + Spacing.xs
    /** Filter previews, 64 dp with 12 dp corners and a 2.5 dp ring. */
    val filterPreview: Dp = Spacing.barHeight
    val filterCorner: Dp = Corners.s
    val filterRing: Dp = Spacing.xs * 0.625f
    /** Markup colour dots, 32 dp with a 2 dp ring. */
    val colourDot: Dp = Spacing.xl
    val colourRing: Dp = Spacing.xs / 2
    /** The 6 dp dot on an Adjust chip whose control is not at 0. */
    val changedDot: Dp = Spacing.xs * 1.5f
    /** Crop handles: 3 dp white L shapes with 20 dp arms, 48 dp to touch; edge handles are 24 dp bars. */
    val handleStroke: Dp = Spacing.xs * 0.75f
    val handleArm: Dp = Spacing.l - Spacing.xs
    val edgeHandle: Dp = Spacing.l
    val handleTouch: Dp = Spacing.touchTarget
    /** A crop frame never gets smaller than this on screen, so its handles stay apart. */
    val minFrame: Dp = Spacing.xxl + Spacing.l
    /** Ruler: 48 dp to touch, ticks 8 / 14 / 20 dp, 2 dp per unit (adjust) and 8 dp per degree (straighten). */
    val rulerHeight: Dp = Spacing.xxl
    val tickMinor: Dp = Spacing.s
    val tickMajor: Dp = Spacing.sm + Spacing.xs / 2
    val tickZero: Dp = Spacing.l - Spacing.xs
    val rulerAdjustUnit: Dp = Spacing.xs / 2
    val rulerDegree: Dp = Spacing.s
    /** Side layout for wide windows (4.5): tools 96 dp, controls 320 dp. */
    val sideTools: Dp = Spacing.xxl * 2
    val sideControls: Dp = Spacing.xxl * 6 + Spacing.xl
    /** Wavy progress in the Save copy button. */
    val saveProgress: Dp = Spacing.m + Spacing.xs / 2
}
