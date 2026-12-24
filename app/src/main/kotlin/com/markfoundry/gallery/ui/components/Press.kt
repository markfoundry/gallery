package com.markfoundry.gallery.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import com.markfoundry.gallery.ui.theme.LocalMotion

/** Press feedback (design 7.8): scales to [pressed] while [interaction] is pressed, with the fast spatial spring. */
@Composable
fun Modifier.pressScale(interaction: InteractionSource, pressed: Float = PRESS_SCALE_CARD): Modifier {
    val isPressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (isPressed) pressed else 1f, LocalMotion.current.spatialFast(), label = "press")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Cards and covers. */
const val PRESS_SCALE_CARD = 0.97f

/** Keypad keys. */
const val PRESS_SCALE_KEY = 0.94f
