package com.markfoundry.gallery.ui.onboarding

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val factIcons = listOf(Icons.Outlined.WifiOff, Icons.Outlined.Delete, Icons.Outlined.Palette)

/** Cards enter 40 ms apart; the text fades in 150 ms after they start (design 5.1). */
private const val CARD_STAGGER_MS = 40L
private const val TEXT_DELAY_MS = 150L

/**
 * The welcome (design 5.1): what the app is, its three facts and the one button. [action] says what the button does:
 * ask Android, or (after it refused twice) open the app's system settings. No skip: the app cannot work without access.
 *
 * It draws its own background and system-bar padding, as it sits outside the shell. [leaving] (0 to 1, read while drawing)
 * is the exit on grant: the cards fly apart and the screen fades so what is under it shows through. Back leaves the app.
 */
@Composable
fun WelcomeScreen(action: WelcomeAction, onAction: () -> Unit, modifier: Modifier = Modifier, leaving: () -> Float = { 0f }) {
    val motion = LocalMotion.current
    // The entrance plays once per visit, not again after a rotation.
    var entered by rememberSaveable { mutableStateOf(false) }
    val start = if (entered) 1f else 0f
    val cards = remember { WelcomeArtSpec.cards.map { Animatable(start) } }
    val text = remember { Animatable(start) }
    LaunchedEffect(Unit) {
        if (entered) return@LaunchedEffect
        entered = true
        if (motion.reduced) {
            // A plain cross-fade: everything at once.
            cards.forEach { launch { it.animateTo(1f, motion.effects()) } }
            text.animateTo(1f, motion.effects())
        } else {
            cards.forEachIndexed { i, card ->
                launch {
                    delay(i * CARD_STAGGER_MS)
                    card.animateTo(1f, motion.spatial())
                }
            }
            delay(TEXT_DELAY_MS)
            text.animateTo(1f, motion.effects())
        }
    }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .graphicsLayer { alpha = 1f - leaving() }
            .background(MaterialTheme.colorScheme.surface),
    ) {
        val artHeight = WelcomeArtSpec.heightDp(maxWidth.value, maxHeight.value, LocalDensity.current.fontScale).dp
        Column(Modifier.fillMaxSize()) {
            // The art, headline and facts scroll when the text is large; the button below stays pinned.
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .statusBarsPadding(),
            ) {
                WelcomeArt(
                    appear = { cards[it].value },
                    leaving = leaving,
                    reduced = motion.reduced,
                    modifier = Modifier.fillMaxWidth().height(artHeight),
                )
                Column(Modifier.padding(horizontal = Spacing.l).graphicsLayer { alpha = text.value }) {
                    Text(
                        OnboardingCopy.HEADLINE,
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier.padding(top = Spacing.s).semantics { heading() },
                    )
                    OnboardingCopy.FACTS.forEachIndexed { i, fact -> Fact(factIcons[i], fact) }
                    Spacer(Modifier.height(Spacing.l))
                }
            }
            Column(
                Modifier
                    .navigationBarsPadding()
                    .padding(horizontal = Spacing.l)
                    .padding(bottom = Spacing.m)
                    .graphicsLayer { alpha = text.value },
            ) {
                Button(
                    onClick = onAction,
                    contentPadding = ButtonDefaults.MediumContentPadding,
                    modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
                ) {
                    Text(OnboardingCopy.button(action), textAlign = TextAlign.Center)
                }
                Text(
                    OnboardingCopy.helper(action, Build.VERSION.SDK_INT),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = Spacing.sm),
                )
            }
        }
    }
}

/** A 40 dp icon well, a title and one sentence; read by TalkBack as one item (the well is decorative). */
@Composable
private fun Fact(icon: ImageVector, fact: WelcomeFact) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = Spacing.m).semantics(mergeDescendants = true) {},
    ) {
        IconWell(icon)
        Column(Modifier.padding(start = Spacing.sm)) {
            Text(fact.title, style = MaterialTheme.typography.titleSmall)
            Text(fact.body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
