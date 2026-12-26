package com.markfoundry.gallery.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.ml.SetupAnswer
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.dot.DotDivider
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.models.Connection
import com.markfoundry.gallery.ui.models.DeviceConditions
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

private val lineIcons = listOf(Icons.Outlined.ImageSearch, Icons.Outlined.TextFields, Icons.Outlined.ContentCut)

/** The step's entrance (the welcome's): art parts 40 ms apart, then the headline, lines, card and buttons 150 ms in, 20 ms apart. */
internal object SmartStepMotion {
    /** The headline, the three lines, the facts card and the button block. */
    const val TEXT_ITEMS = 5

    /** The step leaves with a 150 ms cross-fade to the grid. */
    const val LEAVE_MS = 150

    /**
     * Whether the entrance of [items] is over: every one at its end and none still moving. The two buttons ignore a tap before
     * that, so a stray touch while the step is still coming in cannot allow 175 MB.
     */
    fun finished(items: List<Animatable<Float, AnimationVector1D>>): Boolean = items.all { !it.isRunning && it.value >= 1f }
}

/** What the step's Back means: the same as "Not now" (nothing allowed, nothing queued, the question is over). */
internal object SmartStepAnswers {
    val BACK = SetupAnswer.NOT_NOW
}

/** What the phone is doing that the download will wait for, read when the step shows and again whenever the app comes back. */
@Composable
private fun rememberWaits(): Pair<Connection, Boolean> {
    val context = LocalContext.current
    var now by remember { mutableStateOf(Connection.WIFI to false) }
    LifecycleResumeEffect(Unit) {
        now = DeviceConditions.connection(context) to DeviceConditions.batteryLow(context)
        onPauseOrDispose {}
    }
    return now
}

/**
 * The step in the shell: shown over everything while [visible] ([OnboardingState.offerSmartFeatures]), with Back meaning "Not
 * now". Put it before the welcome in the root `Box`, so the welcome (which fades away on a grant) leaves it showing, and after
 * the routes, so its Back handler wins over theirs. It cross-fades out in 150 ms when answered.
 */
@Composable
fun SmartFeaturesGate(visible: Boolean, onAnswer: (SetupAnswer) -> Unit, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    // One answer only: a second tap while the step fades out must not queue the downloads twice.
    var answered by remember { mutableStateOf(false) }
    LaunchedEffect(visible) { if (visible) answered = false }
    fun answer(a: SetupAnswer) {
        if (answered) return
        answered = true
        onAnswer(a)
    }
    AnimatedVisibility(visible, modifier, exit = fadeOut(motion.tweenOrFade(SmartStepMotion.LEAVE_MS))) {
        BackHandler { answer(SmartStepAnswers.BACK) }
        SmartFeaturesStep(::answer)
    }
}

/**
 * "One download for the smart features" (design onboarding-v2): one calm screen and two actions. The art, a headline, three
 * lines, one card with the size and the sources, "Details", then "Download on Wi-Fi" and "Not now", pinned. A helper line tells
 * what the download will wait for (mobile data, a low battery) while the button stays the same. The art shrinks first and the
 * middle scrolls when the text is large or the window is short.
 *
 * It draws its own background and system-bar padding, as it sits outside the shell, like the welcome.
 */
@Composable
fun SmartFeaturesStep(onAnswer: (SetupAnswer) -> Unit, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val reduced = motion.reduced
    val context = LocalContext.current
    val consent by remember(context) { ModelRuntime.get(context).consent.flow }.collectAsStateWithLifecycle()
    val mobileAllowed = consent.mobileData
    val (connection, batteryLow) = rememberWaits()
    var details by rememberSaveable { mutableStateOf(false) }
    // The entrance plays once per visit, not again after a rotation. Reduced motion: one plain fade, no stagger, no rise.
    var entered by rememberSaveable { mutableStateOf(false) }
    val play = remember { !entered }
    SideEffect { entered = true }
    val art = rememberEntrance(
        count = SmartFeaturesArtSpec.items.size,
        baseMs = 0,
        stepMs = if (reduced) 0 else WelcomeMotion.CARD_STEP_MS,
        spec = if (reduced) motion.effects() else motion.spatial(),
        play = play,
    )
    val text = rememberEntrance(
        count = SmartStepMotion.TEXT_ITEMS,
        baseMs = if (reduced) 0 else WelcomeMotion.TEXT_BASE_MS,
        stepMs = if (reduced) 0 else WelcomeMotion.TEXT_STEP_MS,
        spec = motion.effects(),
        play = play,
    )
    val rise = if (reduced) 0f else with(LocalDensity.current) { Spacing.s.toPx() }
    fun Modifier.line(i: Int) = entering({ text[i].value }, rise)
    val title = remember { FocusRequester() }
    LaunchedEffect(Unit) { title.requestFocus() }
    // Read when a button is tapped, not while drawing: a tap before the entrance is over is ignored.
    fun answer(a: SetupAnswer) {
        if (SmartStepMotion.finished(art) && SmartStepMotion.finished(text)) onAnswer(a)
    }
    val helpers = SmartSetupCopy.helpers(connection, batteryLow, mobileAllowed)
    val dot = LocalUiStyle.current.isDot

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            // Over the library (an upgrader's launch): touches stop here instead of reaching the grid underneath.
            .pointerInput(Unit) { detectTapGestures { } }
            .semantics { isTraversalGroup = true },
    ) {
        val artHeight = with(LocalDensity.current) {
            SmartFeaturesArtSpec.heightDp(maxWidth.value, maxHeight.value, LocalConfiguration.current.fontScale).toDp()
        }
        Column(Modifier.fillMaxSize()) {
            // The art, headline and facts scroll when the text is large; the buttons below stay pinned.
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).statusBarsPadding()) {
                SmartFeaturesArt(appear = { art[it].value }, reduced = reduced, modifier = Modifier.fillMaxWidth().height(artHeight))
                Column(Modifier.padding(horizontal = Spacing.l)) {
                    DotHeading(
                        SmartSetupCopy.HEADLINE,
                        Modifier.padding(top = Spacing.s).line(0).focusRequester(title).focusable(),
                        style = MaterialTheme.typography.headlineMedium,
                        maxLines = Int.MAX_VALUE,
                    )
                    // The three lines are one list for TalkBack.
                    Column(
                        Modifier.padding(top = Spacing.m).line(1).fillMaxWidth().semantics { collectionInfo = CollectionInfo(rowCount = SmartSetupCopy.LINES.size, columnCount = 1) },
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        SmartSetupCopy.LINES.zip(lineIcons).forEachIndexed { i, (label, icon) -> FeatureLine(icon, label, i) }
                    }
                    FactsCard(SmartSetupCopy.size(), SmartSetupCopy.how(mobileAllowed), SmartSetupCopy.sources(), SmartSetupCopy.SENT, dot, Modifier.padding(top = Spacing.m).line(2))
                    TextButton(
                        onClick = { details = true },
                        modifier = Modifier.padding(top = Spacing.xs).line(3).heightIn(min = Spacing.touchTarget),
                    ) { Text(dotCase(SmartSetupCopy.DETAILS)) }
                    Spacer(Modifier.height(Spacing.s))
                }
            }
            Column(Modifier.navigationBarsPadding().padding(horizontal = Spacing.l).padding(bottom = Spacing.m).line(SmartStepMotion.TEXT_ITEMS - 1)) {
                Button(
                    onClick = { answer(SetupAnswer.DOWNLOAD) },
                    contentPadding = ButtonDefaults.MediumContentPadding,
                    modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
                ) { Text(dotCase(SmartSetupCopy.downloadLabel(mobileAllowed)), textAlign = TextAlign.Center) }
                for (line in helpers) Helper(line, if (line == SmartSetupCopy.LOW_BATTERY) Icons.Outlined.BatteryAlert else Icons.Outlined.SignalCellularAlt)
                TextButton(
                    onClick = { answer(SetupAnswer.NOT_NOW) },
                    modifier = Modifier.fillMaxWidth().padding(top = Spacing.xs).heightIn(min = Spacing.touchTarget),
                ) { Text(dotCase(SmartSetupCopy.NOT_NOW)) }
                Text(
                    SmartSetupCopy.CHANGE,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = Spacing.xs),
                )
            }
        }
    }
    if (details) SmartFeaturesDetails(onClose = { details = false })
}

/** A 40 dp well and one line: part of the list the three lines make. */
@Composable
private fun FeatureLine(icon: ImageVector, label: String, index: Int) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
            collectionItemInfo = CollectionItemInfo(rowIndex = index, rowSpan = 1, columnIndex = 0, columnSpan = 1)
        },
    ) {
        IconWell(icon)
        Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = Spacing.sm))
    }
}

/**
 * The size with how it goes, and where it comes from with what is sent: two items, each read by TalkBack as one. Standard: a
 * tonal card; Dot: one outlined group split by a dotted rule (like the welcome's facts).
 */
@Composable
private fun FactsCard(size: String, how: String, sources: String, sent: String, dot: Boolean, modifier: Modifier) {
    val container = if (dot) Modifier.dotOutlined() else Modifier.background(MaterialTheme.colorScheme.surfaceContainer, GalleryShape.l)
    Column(modifier.fillMaxWidth().then(container).padding(vertical = Spacing.xs)) {
        Fact(Icons.Outlined.CloudDownload, size, how)
        if (dot) DotDivider(Modifier.padding(horizontal = Spacing.m))
        Fact(Icons.Outlined.Public, sources, sent)
    }
}

@Composable
private fun Fact(icon: ImageVector, title: String, body: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.padding(start = Spacing.sm)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** What the download will wait for, under the button: an icon and one sentence. The button itself does not change. */
@Composable
private fun Helper(text: String, icon: ImageVector) {
    Row(
        Modifier.fillMaxWidth().padding(top = Spacing.sm).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = Spacing.s))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false))
    }
}
