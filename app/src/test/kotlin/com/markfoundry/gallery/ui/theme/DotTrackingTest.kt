package com.markfoundry.gallery.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.lerp
import androidx.compose.ui.unit.sp
import com.markfoundry.gallery.settings.UiDensity
import com.markfoundry.gallery.ui.components.dot.forDotPicker
import com.markfoundry.gallery.ui.components.dot.mono
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Dot style's mono tracking. Material animates between two text styles (a text field's label moves from bodyLarge
 * to bodySmall), and a tracking in em on one side with sp on the other throws "Cannot perform operation for Em and Sp"
 * in composition: the date picker's text input under Dot crashed the app that way. Every style the app builds tracks
 * in sp, so any two of them can be animated.
 */
class DotTrackingTest {
    private fun Typography.all(): List<TextStyle> = listOf(
        displayLarge, displayMedium, displaySmall, headlineLarge, headlineMedium, headlineSmall, titleLarge, titleMedium, titleSmall,
        bodyLarge, bodyMedium, bodySmall, labelLarge, labelMedium, labelSmall,
    )

    private val typographies: List<Typography> = UiDensity.entries.flatMap { density ->
        listOf(galleryTypography(density), dotTypography(density), dotTypography(density).forDotPicker(), galleryTypography(density).forDotPicker())
    }

    @Test
    fun everyStyleTracksInSp() {
        for (type in typographies) for (style in type.all()) assertTrue("tracking of a ${style.fontSize} style is ${style.letterSpacing}", style.letterSpacing.isSp)
    }

    @Test
    fun aDotPickersTextFieldLabelCanMoveBetweenItsTwoStyles() {
        val picker = dotTypography().forDotPicker()
        // What Material's text field does while its label floats up.
        lerp(picker.bodyLarge, picker.bodySmall, 0.5f)
    }

    @Test
    fun anyTwoStylesCanBeAnimated() {
        val all = typographies.flatMap { it.all() }
        for (a in all) for (b in all) lerp(a, b, 0.5f)
    }

    @Test
    fun theTrackingIsStillEightHundredthsOfTheSize() {
        assertEquals(0.96f, dotTypography().labelLarge.letterSpacing.value, 0.0001f)
        assertEquals(0.8f, dotTypography().labelSmall.letterSpacing.value, 0.0001f)
        assertEquals(1.28f, TextStyle(fontSize = 16.sp).mono().letterSpacing.value, 0.0001f)
    }
}
