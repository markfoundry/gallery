package com.markfoundry.gallery.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.ThemeMode

/** Accent presets used when dynamic colour is off or unavailable (it needs Android 12+). */
val Accents = listOf(
    Color(0xFF5B8DEF), // blue
    Color(0xFF177C74), // verdigris
    Color(0xFFD9822B), // amber
    Color(0xFFC2456B), // rose
    Color(0xFF7A5BD6), // violet
)

private fun accentScheme(accent: Color, dark: Boolean): ColorScheme =
    if (dark) darkColorScheme(primary = accent) else lightColorScheme(primary = accent)

@Composable
fun GalleryTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    var scheme = if (settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        accentScheme(Accents[settings.accent.coerceIn(0, Accents.lastIndex)], dark)
    }
    if (dark && settings.amoled) {
        scheme = scheme.copy(background = Color.Black, surface = Color.Black)
    }

    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
