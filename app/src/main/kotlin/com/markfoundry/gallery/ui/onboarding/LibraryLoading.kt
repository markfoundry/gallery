package com.markfoundry.gallery.ui.onboarding

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import com.markfoundry.gallery.ui.components.dot.DotLoader
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.delay

/** Design 5.4: the note appears only when reading the library takes longer than this. */
internal const val LOADING_NOTE_DELAY_MS = 400L

/** The first read of the library, before the grid exists. Quiet for a quick read, then a centred note. */
@Composable
fun LibraryLoading(modifier: Modifier = Modifier) {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(LOADING_NOTE_DELAY_MS)
        show = true
    }
    Box(modifier.fillMaxSize().padding(Spacing.l), contentAlignment = Alignment.Center) {
        AnimatedVisibility(show, enter = fadeIn(LocalMotion.current.effects())) {
            if (LocalUiStyle.current.isDot) {
                // Dot: the phone is busy, so the dot loader stands over the note (DESIGN-DOT 4).
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                    DotLoader(Modifier.clearAndSetSemantics {})
                    Text(OnboardingCopy.LOADING, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                }
            } else {
                Text(OnboardingCopy.LOADING, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            }
        }
    }
}
