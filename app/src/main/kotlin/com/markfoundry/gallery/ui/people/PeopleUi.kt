package com.markfoundry.gallery.ui.people

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.Checkbox
import com.markfoundry.gallery.ui.components.dot.DotContainerShape
import com.markfoundry.gallery.ui.components.dot.DotCounter
import com.markfoundry.gallery.ui.components.dot.DotGap
import com.markfoundry.gallery.ui.components.dot.DotProgress
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.LinearWavyProgressIndicator
import com.markfoundry.gallery.ui.components.dot.SignalDot
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotInsetStep
import com.markfoundry.gallery.ui.components.dot.dotCheckStep
import com.markfoundry.gallery.ui.components.dot.dotOutline
import com.markfoundry.gallery.ui.components.dot.dotPickSpec
import com.markfoundry.gallery.ui.components.topBarInsets
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ml.BannerAction
import com.markfoundry.gallery.ml.FaceRef
import com.markfoundry.gallery.ml.ScanBannerModel
import com.markfoundry.gallery.ml.ScanWorker
import com.markfoundry.gallery.perf.rememberScanStatusLine
import com.markfoundry.gallery.ui.albums.RollingCount
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction as UiBannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.WellSize
import com.markfoundry.gallery.ui.components.colors
import com.markfoundry.gallery.ui.theme.DotTileSizes
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.theme.Spacing
import java.text.NumberFormat

/** The People sizes of design 5.21 to 5.26, built from the spacing grid and the well sizes (no raw dp in screens). */
internal object PeopleSizes {
    /** Face crops in the People grid: 92 dp. */
    val gridFace: Dp = Spacing.xxl * 2 - Spacing.xs

    /** The person page's header face: 96 dp. */
    val headerFace: Dp = Spacing.xxl * 2

    /** The review card: a 240 dp square with 28 dp corners. */
    val reviewCard: Dp = Spacing.xxl * 5

    /** Consent circles and the review's comparison face: 72 dp. */
    val bigFace: Dp = WellSize.MEDIUM.box

    /** How far each consent circle sits from the previous one (they overlap by a third). */
    val consentStep: Dp = Spacing.xxl

    /** People row in Search: 56 dp avatars. */
    val searchFace: Dp = Spacing.xxl + Spacing.s

    /** Faces in lists and pickers: 40 dp, the size of a list icon well. */
    val listFace: Dp = WellSize.SMALL.box

    /** Faces in the info sheet's People chips. */
    val chipFace: Dp = Spacing.l

    /** The selected ring around a face (3 dp, like a selected tile). */
    val ring: Dp = Spacing.xs - 1.dp

    /** The gap between neighbouring consent circles' edges, in the canvas colour. */
    val circleGap: Dp = Spacing.xs - 1.dp
}

/** A selected face shrinks like a selected tile does (design 2.9). */
internal const val SELECTED_FACE_SCALE = 0.86f

/** People's own shared-element scope (face circle to person header, design 5.25 and 7.1); null in previews and tests. */
internal val LocalPeopleShared = staticCompositionLocalOf<SharedTransitionScope?> { null }

/** The enter and exit scope of the People page on show. */
internal val LocalPeopleVisibility = compositionLocalOf<AnimatedVisibilityScope?> { null }

internal fun personFaceKey(personId: Long) = "person-face-$personId"

/**
 * The person's face flies between their grid cell and their page header with the spatial spring (design 7.1). Under
 * reduced motion, or without the scopes, nothing is shared and the pages only cross-fade.
 */
@Composable
internal fun Modifier.sharedFace(personId: Long): Modifier {
    val shared = LocalPeopleShared.current
    val visibility = LocalPeopleVisibility.current
    val motion = LocalMotion.current
    if (shared == null || visibility == null || motion.reduced) return this
    return with(shared) {
        this@sharedFace.sharedElement(
            sharedContentState = rememberSharedContentState(personFaceKey(personId)),
            animatedVisibilityScope = visibility,
            boundsTransform = remember(motion) { BoundsTransform { _, _ -> motion.spatial(Rect.VisibilityThreshold) } },
            clipInOverlayDuringTransition = OverlayClip(CircleShape),
        )
    }
}

/** Pushing a page grows it in slightly; going back shrinks the leaving page towards 0.9 (the shell's pattern, design 4.4). */
internal fun MotionTokens.peoplePage(forward: Boolean): ContentTransform = when {
    reduced -> fadeIn(effects()) togetherWith fadeOut(effects())
    forward -> (fadeIn(effects()) + scaleIn(spatial(), initialScale = PUSH_FROM)) togetherWith fadeOut(effectsFast())
    else -> fadeIn(effects()) togetherWith (fadeOut(effects()) + scaleOut(spatial(), targetScale = POP_TO))
}

private const val PUSH_FROM = 0.96f
private const val POP_TO = 0.9f

/**
 * A face crop in a circle, shrinking with a primary ring while [selected] (design 2.9's selection, for people).
 * The ring and scale move on the fast spatial spring. Dot: [DotFaceAvatar].
 */
@Composable
internal fun FaceAvatar(face: FaceRef?, size: Dp, modifier: Modifier = Modifier, selected: Boolean = false, selectable: Boolean = false) {
    if (LocalUiStyle.current.isDot) {
        DotFaceAvatar(face, size, modifier, selected, selectable)
        return
    }
    val motion = LocalMotion.current
    val scale by animateFloatAsState(if (selected) SELECTED_FACE_SCALE else 1f, motion.spatialFast(), label = "faceScale")
    val ring by animateFloatAsState(if (selected) 1f else 0f, motion.spatialFast(), label = "faceRing")
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        if (selectable || ring > 0f) {
            // The ring: a primary disc with a canvas-coloured disc inside it, both fading with the selection.
            Box(Modifier.size(size).graphicsLayer { alpha = ring }.background(MaterialTheme.colorScheme.primary, CircleShape))
            Box(Modifier.size(size - PeopleSizes.ring * 2).graphicsLayer { alpha = ring }.background(MaterialTheme.colorScheme.background, CircleShape))
        }
        FaceCrop(
            face, size, CircleShape,
            Modifier.graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        )
    }
}

/**
 * [FaceAvatar] under Dot (DESIGN-DOT 5, "Tile selection", for a circle): no scale; the face steps inward by the tile's
 * inset inside a 2 dp `onSurface` ring, and the kit's round check (a filled `onSurface` circle with a surface tick,
 * an 18 dp dotted ring while it could be ticked) sits at the top end. Steps, not a spring, like the grid's tiles.
 */
@Composable
private fun DotFaceAvatar(face: FaceRef?, size: Dp, modifier: Modifier, selected: Boolean, selectable: Boolean) {
    val pick by animateFloatAsState(if (selected) 1f else 0f, dotPickSpec(LocalMotion.current.reduced), label = "facePick")
    val inset = DotTileSizes.inset * dotInsetStep(pick)
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        if (pick > 0f) Box(Modifier.size(size).border(DotTileSizes.frame, MaterialTheme.colorScheme.onSurface, CircleShape))
        FaceCrop(face, size - inset * 2, CircleShape)
        if (selectable || pick > 0f) Checkbox(checked = dotCheckStep(pick) >= DOT_CHECK_DONE, onCheckedChange = null, modifier = Modifier.align(Alignment.TopEnd))
    }
}

/** [dotCheckStep] of a finished check: the solid circle with its tick. */
private const val DOT_CHECK_DONE = 3

/**
 * The People scan banner (design 5.24): the info tone of the shared `Banner`, plus the count that rolls and a wavy
 * progress line (flat under reduced motion, design 7.10). Kept here because `Banner` has no progress slot yet.
 * [live] (a scan is running) decides, under Dot, between the signal dot and the face icon: paused or queued is not live.
 */
@Composable
internal fun ScanProgressBanner(b: ScanBannerModel, live: Boolean, onAction: (BannerAction) -> Unit, modifier: Modifier = Modifier) {
    // Dot (DESIGN-DOT 5, "Banner"): outlined, a leading signal dot while the scan runs, a dot progress row.
    val dot = LocalUiStyle.current.isDot
    val (container, content) = if (dot) Color.Transparent to MaterialTheme.colorScheme.onSurface else BannerTone.INFO.colors(MaterialTheme.colorScheme)
    val motion = LocalMotion.current
    val progress by animateFloatAsState(b.fraction, motion.effectsSlow(), label = "scanProgress")
    Surface(
        color = container,
        contentColor = content,
        shape = if (dot) DotContainerShape else GalleryShape.l,
        modifier = modifier.fillMaxWidth().then(if (dot) Modifier.dotOutline() else Modifier).semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(start = Spacing.m, end = Spacing.s, top = Spacing.sm, bottom = Spacing.xs)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                if (dot && live) {
                    SignalDot(Modifier.padding(top = Spacing.s))
                } else {
                    Icon(Icons.Outlined.Face, contentDescription = null, modifier = Modifier.padding(top = Spacing.xs / 2).size(Spacing.icon))
                }
                Column(Modifier.weight(1f).padding(end = Spacing.s)) {
                    RollingCount(b.titleKey()) { Text(dotCase(b.title), style = MaterialTheme.typography.titleSmall) }
                    Text(b.body, style = MaterialTheme.typography.bodyMedium)
                    // "Paused: phone is warm", "Waiting: Smart search is scanning" (perf/ScanBudget).
                    rememberScanStatusLine(ScanWorker.JOB)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
            val bar = Modifier.fillMaxWidth().padding(start = Spacing.xl + Spacing.xs, end = Spacing.s, top = Spacing.sm)
            if (dot) {
                // One live dot per screen (DESIGN-DOT 3.1): the banner's signal dot leads, so the row's head stays plain.
                DotProgress({ progress }, bar, head = content)
            } else if (motion.reduced) {
                LinearProgressIndicator(progress = { progress }, modifier = bar, color = MaterialTheme.colorScheme.tertiary, trackColor = content.copy(alpha = TRACK_ALPHA))
            } else {
                LinearWavyProgressIndicator(progress = { progress }, modifier = bar, color = MaterialTheme.colorScheme.tertiary, trackColor = content.copy(alpha = TRACK_ALPHA))
            }
            TextButton(
                onClick = { onAction(b.action) },
                colors = ButtonDefaults.textButtonColors(contentColor = content),
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(
                    dotCase(
                        when (b.action) {
                            BannerAction.SCAN_NOW -> "Scan now"
                            BannerAction.PAUSE -> "Pause"
                            BannerAction.CANCEL -> "Cancel"
                        },
                    ),
                )
            }
        }
    }
}

/**
 * Photos People kept although they vanished (review 25 Dec, P0 3): how many and why, and "Forget them" (the caller
 * confirms first). Shown above the scan banner until the photos come back or are forgotten.
 */
@Composable
internal fun MissingPhotosBanner(m: MissingPhotos, onForget: () -> Unit, modifier: Modifier = Modifier) {
    Banner(
        PeopleText.missingBanner(m),
        modifier,
        icon = Icons.Outlined.BrokenImage,
        tone = BannerTone.NEUTRAL,
        actions = listOf(UiBannerAction("Forget them", onForget)),
    )
}

/** "Forget {n} photos?": what goes (faces, and anyone seen only there with their name) and that photos are not touched. */
@Composable
internal fun ForgetMissingDialog(m: MissingPhotos, onDismiss: () -> Unit, onForget: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(PeopleText.forgetMissingTitle(m.count)) },
        text = { Text(PeopleText.forgetMissingBody(m.reason)) },
        confirmButton = {
            Button(
                onClick = onForget,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            ) { Text(dotCase("Forget")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dotCase("Cancel")) } },
    )
}

/** The number in the banner's title, so the line rolls when the count moves. */
private fun ScanBannerModel.titleKey(): Int = title.filter(Char::isDigit).take(9).toIntOrNull() ?: 0

private const val TRACK_ALPHA = 0.18f

/**
 * People's selection bar (design 6.1 `SelectionTopBar`, for people rather than photos): close, a rolling "{n} selected"
 * that TalkBack hears change, and an optional text action. Dot: no fill, the count in dot type and a mono "SELECTED".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PeopleSelectionBar(count: Int, onClose: () -> Unit, action: String? = null, onAction: () -> Unit = {}) {
    val dot = LocalUiStyle.current.isDot
    TopAppBar(
        windowInsets = topBarInsets(),
        title = {
            if (dot) {
                DotSelectedCount(count)
            } else {
                RollingCount(count, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { n ->
                    Text(if (n == 0) "Select people" else "$n selected")
                }
            }
        },
        navigationIcon = { ToolbarIconButton(ToolbarAction("Clear selection", Icons.Outlined.Close, onClose)) },
        actions = { if (action != null) TextButton(onClick = onAction) { Text(dotCase(action)) } },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = if (dot) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer),
    )
}

/** The selection bar's title under Dot: the count in dot type swapping column by column, then a mono "SELECTED" (DESIGN-DOT 5). */
@Composable
private fun DotSelectedCount(count: Int) {
    val format = remember { NumberFormat.getIntegerInstance() }
    val spoken = if (count == 0) "Select people" else "$count selected"
    // One node for both states, so TalkBack hears the change as a change.
    Row(
        Modifier.clearAndSetSemantics {
            contentDescription = spoken
            liveRegion = LiveRegionMode.Polite
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (count == 0) {
            Text(dotCase("Select people"), style = MaterialTheme.typography.labelLarge)
        } else {
            DotCounter(format.format(count), DotType.title, fallback = MaterialTheme.typography.titleLarge)
            Text("SELECTED", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = DotGap))
        }
    }
}

/** A grey stand-in for text while a page loads (design 5.46: placeholders in the final layout, no shimmer). */
@Composable
internal fun TextPlaceholder(width: Dp, modifier: Modifier = Modifier, height: Dp = Spacing.m) {
    Box(modifier.width(width).height(height).background(MaterialTheme.colorScheme.surfaceContainer, GalleryShape.full))
}
