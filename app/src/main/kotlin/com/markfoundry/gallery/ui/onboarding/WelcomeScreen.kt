package com.markfoundry.gallery.ui.onboarding

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.runtime.SideEffect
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
import com.markfoundry.gallery.ui.components.dot.DotDivider
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

private val factIcons = listOf(Icons.Outlined.WifiOff, Icons.Outlined.Delete, Icons.Outlined.Palette)

/** The welcome's entrance (design 5.1): cards 40 ms apart, then the text 150 ms in, one line every 20 ms. */
internal object WelcomeMotion {
    const val CARD_STEP_MS = 40L
    const val TEXT_BASE_MS = 150L
    const val TEXT_STEP_MS = 20L

    /** The headline, the three facts and the button with its helper. */
    const val TEXT_ITEMS = 5
}

/**
 * The welcome (design 5.1): what the app is, its three facts and the one button. [action] says what the button does:
 * ask Android, or (after it refused twice) open the app's system settings; a change cross-fades. No skip: the app cannot
 * work without access.
 *
 * It draws its own background and system-bar padding, as it sits outside the shell. [leaving] (0 to 1, read while drawing)
 * is the exit on grant: the cards fly apart and the screen fades so what is under it shows through. Back leaves the app.
 */
@Composable
fun WelcomeScreen(action: WelcomeAction, onAction: () -> Unit, modifier: Modifier = Modifier, leaving: () -> Float = { 0f }) {
    val motion = LocalMotion.current
    val reduced = motion.reduced
    // The entrance plays once per visit, not again after a rotation. Reduced motion: one plain fade, no stagger, no rise.
    var entered by rememberSaveable { mutableStateOf(false) }
    val play = remember { !entered }
    SideEffect { entered = true }
    val cards = rememberEntrance(
        count = WelcomeArtSpec.cards.size,
        baseMs = 0,
        stepMs = if (reduced) 0 else WelcomeMotion.CARD_STEP_MS,
        spec = if (reduced) motion.effects() else motion.spatial(),
        play = play,
    )
    val text = rememberEntrance(
        count = WelcomeMotion.TEXT_ITEMS,
        baseMs = if (reduced) 0 else WelcomeMotion.TEXT_BASE_MS,
        stepMs = if (reduced) 0 else WelcomeMotion.TEXT_STEP_MS,
        spec = motion.effects(),
        play = play,
    )
    val rise = if (reduced) 0f else with(LocalDensity.current) { Spacing.s.toPx() }
    fun Modifier.line(i: Int) = entering({ text[i].value }, rise)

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
                    reduced = reduced,
                    modifier = Modifier.fillMaxWidth().height(artHeight),
                )
                Column(Modifier.padding(horizontal = Spacing.l)) {
                    Text(
                        OnboardingCopy.HEADLINE,
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier.padding(top = Spacing.s).line(0).semantics { heading() },
                    )
                    if (LocalUiStyle.current.isDot) {
                        // Dot (DESIGN-DOT 5): the three facts are one outlined group split by dotted rules.
                        Column(Modifier.padding(top = Spacing.m).line(1).fillMaxWidth().dotOutlined()) {
                            OnboardingCopy.FACTS.zip(factIcons).forEachIndexed { i, (fact, icon) ->
                                if (i > 0) DotDivider(Modifier.padding(horizontal = Spacing.m))
                                Fact(icon, fact, Modifier, grouped = true)
                            }
                        }
                    } else {
                        OnboardingCopy.FACTS.zip(factIcons).forEachIndexed { i, (fact, icon) -> Fact(icon, fact, Modifier.line(1 + i)) }
                    }
                    Spacer(Modifier.height(Spacing.l))
                }
            }
            Column(
                Modifier
                    .navigationBarsPadding()
                    .padding(horizontal = Spacing.l)
                    .padding(bottom = Spacing.m)
                    .line(WelcomeMotion.TEXT_ITEMS - 1),
            ) {
                Button(
                    onClick = onAction,
                    contentPadding = ButtonDefaults.MediumContentPadding,
                    modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
                ) {
                    // Android's answer changes what the button does ("Open settings" after two refusals): cross-fade it.
                    Crossfade(action, animationSpec = motion.effects(), label = "welcomeButton") {
                        Text(dotCase(OnboardingCopy.button(it)), textAlign = TextAlign.Center)
                    }
                }
                AnimatedContent(
                    targetState = action,
                    transitionSpec = {
                        (fadeIn(motion.effects()) togetherWith fadeOut(motion.effectsFast()))
                            .using(SizeTransform(clip = false) { _, _ -> motion.spatial() })
                    },
                    label = "welcomeHelper",
                ) {
                    Text(
                        OnboardingCopy.helper(it, Build.VERSION.SDK_INT),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = Spacing.sm),
                    )
                }
            }
        }
    }
}

/** A 40 dp icon well, a title and one sentence; read by TalkBack as one item (the well is decorative). */
@Composable
private fun Fact(icon: ImageVector, fact: WelcomeFact, modifier: Modifier, grouped: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .then(if (grouped) Modifier.padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical) else Modifier.padding(top = Spacing.m))
            .semantics(mergeDescendants = true) {},
    ) {
        IconWell(icon)
        Column(Modifier.padding(start = Spacing.sm)) {
            Text(fact.title, style = MaterialTheme.typography.titleSmall)
            Text(fact.body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
