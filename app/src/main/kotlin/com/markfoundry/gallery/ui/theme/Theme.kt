package com.markfoundry.gallery.ui.theme

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.provider.Settings
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.ThemeMode
import com.markfoundry.gallery.settings.UiStyle

/** Wallpaper ("dynamic") colours exist on Android 12 and newer. [ChecksSdkIntAtLeast] tells lint that a call is the API 31 check. */
@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
fun dynamicColorAvailable(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= Build.VERSION_CODES.S

/** True when the app is drawn dark with these settings. */
@Composable
fun isAppDark(settings: AppSettings): Boolean = when (settings.themeMode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

/**
 * How the theme is drawn, for parts that change more than colour. [amoled]: floating bars, sheets and the scroller
 * draw a 1 dp outline instead of a shadow; true on pure black, and under the Dot style in both themes ([dot]: its
 * containers are outlines and nothing casts a shadow, DESIGN-DOT 3.3 and 5).
 */
@Immutable
data class ThemeFlags(val dark: Boolean, val amoled: Boolean, val dot: Boolean = false)

val LocalThemeFlags = staticCompositionLocalOf { ThemeFlags(dark = false, amoled = false) }

/**
 * The app's theme. Provides the colour scheme (2.1 to 2.3, animated over 300 ms on a change), [galleryTypography]
 * (2.4, scaled once by `textScalePercent` on top of the phone's font scale), [GalleryShapes] (2.5), [LocalSpacing]
 * (2.6), [LocalMotion] (7, reduced-motion aware), [LocalLookTokens] (3 and 10.1, for this window), [LocalWidthClass]
 * (4.5) and [LocalThemeFlags].
 *
 * Under the Dot style ([AppSettings.uiStyle], DESIGN-DOT 2.5) the scheme is [dotScheme] (wallpaper colours, the accent,
 * pure black and neutral backgrounds are skipped, not erased), the type [dotTypography], the shapes [DotShapes] and the
 * motion stepped ([MotionTokens.stepped]); [LocalUiStyle] tells components to draw their Dot variants. The switch
 * cross-fades like any theme change.
 */
@Composable
fun GalleryTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = isAppDark(settings)
    val dot = settings.uiStyle == UiStyle.DOT
    val amoled = dark && settings.amoled && !dot
    val context = LocalContext.current
    val wallpaper = if (!dot && settings.dynamicColor && dynamicColorAvailable()) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        null
    }
    val target = remember(dot, settings.accent, dark, amoled, wallpaper, settings.neutralSurfaces) {
        if (dot) dotScheme(dark).toColorScheme(dark) else galleryColorScheme(settings.accent, dark, amoled, wallpaper, settings.neutralSurfaces)
    }
    val motion = MotionTokens.of(reducedMotion(settings.motion, rememberAnimatorScale(context)), stepped = dot)
    val scheme = animateScheme(target, motion.effectsSlow())

    // Status and navigation bar icons follow the app's theme, not the phone's. Only re-applied when it flips,
    // so a full-screen screen (the viewer) that sets its own icons is not overridden by unrelated changes.
    val view = LocalView.current
    if (!view.isInEditMode) {
        DisposableEffect(view, dark) {
            (view.context as? Activity)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            onDispose {}
        }
        // The window behind the screens is the app's background, not the PHONE's theme's (`window_bg` in the resources): it
        // shows through while the window is turned or resized, white behind a dark app on a light phone. Set before the
        // first frame is drawn. The system's own launch screen is drawn before the app runs and still follows the phone.
        val behind = target.background.toArgb()
        DisposableEffect(view, behind) {
            (view.context as? Activity)?.window?.setBackgroundDrawable(ColorDrawable(behind))
            onDispose {}
        }
    }

    // Text size multiplies the phone's own font scale, so accessibility sizes still add up, up to [MAX_FONT_SCALE]
    // ([effectiveFontScale]). At 100% the platform's own density is kept as is (it scales very large fonts non-linearly).
    val density = LocalDensity.current
    val percent = settings.textScalePercent
    val scaled = remember(density, percent) {
        if (percent == 100) density else Density(density.density, effectiveFontScale(density.fontScale, percent))
    }

    val widthDp = LocalWindowInfo.current.containerSize.width / density.density
    val width = WidthClass.of(widthDp)
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val tokens = animateTokens(remember(settings, landscape, width) { settings.toLookTokens(landscape, width) }, motion.effectsSlow())
    val typography = remember(settings.density, settings.headerSerif, dot) {
        if (dot) dotTypography(settings.density) else galleryTypography(settings.density, settings.headerSerif)
    }

    CompositionLocalProvider(
        LocalDensity provides scaled,
        LocalMotion provides motion,
        LocalSpacing provides Spacing,
        LocalLookTokens provides tokens,
        LocalWidthClass provides width,
        LocalThemeFlags provides ThemeFlags(dark, amoled || dot, dot),
        LocalUiStyle provides settings.uiStyle,
    ) {
        MaterialTheme(colorScheme = scheme, typography = typography, shapes = if (dot) DotShapes else GalleryShapes, content = content)
    }
}

/** Android's largest font size (200%). The app's own Text size never takes the combined scale past it. */
const val MAX_FONT_SCALE = 2f

/**
 * The font scale the app draws with: the phone's [system] scale times the app's Text size [percent] (80 to 150,
 * design 2.4), so both add up. A larger app size stops at [MAX_FONT_SCALE] (review 25 Dec P2: 200% x 150% was 3x and
 * the layouts of design 8 are written for 1.5, scrolling beyond it), but the cap never shrinks a phone already set
 * above it. A smaller app size always applies: the reader asked for it.
 */
fun effectiveFontScale(system: Float, percent: Int): Float {
    val factor = percent.coerceIn(AppSettings.MIN_TEXT_SCALE, AppSettings.MAX_TEXT_SCALE) / 100f
    val wanted = system * factor
    return if (factor <= 1f) wanted else minOf(wanted, maxOf(system, MAX_FONT_SCALE))
}

/** The phone's animator duration scale, read again whenever the app comes back (the user may have changed it). */
@Composable
private fun rememberAnimatorScale(context: Context): Float {
    fun read() = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    var scale by remember(context) { mutableFloatStateOf(read()) }
    LifecycleResumeEffect(context) {
        scale = read()
        onPauseOrDispose {}
    }
    return scale
}

/** The corner, gap and edge tokens follow a Look change over [spec] (design 7.8); everything else switches at once. */
@Composable
private fun animateTokens(target: LookTokens, spec: AnimationSpec<Dp>): LookTokens {
    val gap by animateDpAsState(target.gap, spec, label = "gap")
    val corner by animateDpAsState(target.tileCorner, spec, label = "tileCorner")
    val edge by animateDpAsState(target.gridEdge, spec, label = "gridEdge")
    val album by animateDpAsState(target.albumCorner, spec, label = "albumCorner")
    return remember(target, gap, corner, edge, album) { target.copy(gap = gap, tileCorner = corner, gridEdge = edge, albumCorner = album) }
}

/** Every role cross-fades on a theme, accent or wallpaper change (design 5.40). */
@Composable
private fun animateScheme(target: ColorScheme, spec: AnimationSpec<Color>): ColorScheme {
    @Composable
    fun a(c: Color): Color = animateColorAsState(c, spec, label = "scheme").value
    return target.copy(
        primary = a(target.primary), onPrimary = a(target.onPrimary),
        primaryContainer = a(target.primaryContainer), onPrimaryContainer = a(target.onPrimaryContainer),
        inversePrimary = a(target.inversePrimary),
        secondary = a(target.secondary), onSecondary = a(target.onSecondary),
        secondaryContainer = a(target.secondaryContainer), onSecondaryContainer = a(target.onSecondaryContainer),
        tertiary = a(target.tertiary), onTertiary = a(target.onTertiary),
        tertiaryContainer = a(target.tertiaryContainer), onTertiaryContainer = a(target.onTertiaryContainer),
        background = a(target.background), onBackground = a(target.onBackground),
        surface = a(target.surface), onSurface = a(target.onSurface),
        surfaceVariant = a(target.surfaceVariant), onSurfaceVariant = a(target.onSurfaceVariant),
        surfaceTint = a(target.surfaceTint),
        inverseSurface = a(target.inverseSurface), inverseOnSurface = a(target.inverseOnSurface),
        error = a(target.error), onError = a(target.onError),
        errorContainer = a(target.errorContainer), onErrorContainer = a(target.onErrorContainer),
        outline = a(target.outline), outlineVariant = a(target.outlineVariant),
        surfaceBright = a(target.surfaceBright), surfaceDim = a(target.surfaceDim),
        surfaceContainer = a(target.surfaceContainer), surfaceContainerHigh = a(target.surfaceContainerHigh),
        surfaceContainerHighest = a(target.surfaceContainerHighest), surfaceContainerLow = a(target.surfaceContainerLow),
        surfaceContainerLowest = a(target.surfaceContainerLowest),
    )
}
