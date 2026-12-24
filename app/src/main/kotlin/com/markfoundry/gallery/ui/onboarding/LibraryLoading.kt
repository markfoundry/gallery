package com.markfoundry.gallery.ui.onboarding

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.text.style.TextAlign
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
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
            Text(OnboardingCopy.LOADING, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        }
    }
}
