package com.markfoundry.gallery.ui.onboarding

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.R
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.DotSheetHandle
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalThemeFlags
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The offer waits this long after the grid is first on screen, so it never covers the first look (design 5.3). */
private const val OFFER_DELAY_MS = 600L

/** The sheet's content follows it up: well, title, text, buttons, 20 ms apart (design 7.6 and 7.7). */
internal object SheetMotion {
    const val BASE_MS = 80L
    const val STEP_MS = 20L
    const val ITEMS = 4
}

/**
 * The one-time media-management offer (design 5.3): shows [ManageMediaSheet] 600 ms after [eligible] turns true, which is
 * `state.offerManageMedia(gridShown)` with a grid on screen. Either answer is final.
 */
@Composable
fun ManageMediaOffer(eligible: Boolean, onAllow: () -> Unit, onNotNow: () -> Unit) {
    var showing by remember { mutableStateOf(false) }
    LaunchedEffect(eligible) {
        if (eligible) {
            delay(OFFER_DELAY_MS)
            showing = true
        } else {
            showing = false
        }
    }
    if (showing) {
        ManageMediaSheet(
            onAllow = {
                showing = false
                onAllow()
            },
            onNotNow = {
                showing = false
                onNotNow()
            },
        )
    }
}

/**
 * "Skip the extra confirmations" (design 5.3): what media management does, in plain words, with "Allow" and "Not now".
 * Swiping it down, tapping the scrim or Back count as "Not now". The buttons close the sheet first, then answer.
 * Material's sheet gives the 32% scrim and the 640 dp width cap (design 6.6); its content rises in after it, briefly.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageMediaSheet(onAllow: () -> Unit, onNotNow: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    val title = remember { FocusRequester() }
    // Reduced motion: the content is simply there with the sheet (design 7.10).
    val content = rememberEntrance(SheetMotion.ITEMS, SheetMotion.BASE_MS, SheetMotion.STEP_MS, motion.effects(), play = !motion.reduced)
    val rise = with(LocalDensity.current) { Spacing.s.toPx() }
    fun Modifier.part(i: Int) = entering({ content[i].value }, rise)
    fun closeThen(answer: () -> Unit) {
        scope.launch { sheet.hide() }.invokeOnCompletion { answer() }
    }
    ModalBottomSheet(
        onDismissRequest = onNotNow,
        sheetState = sheet,
        shape = GalleryShape.sheet,
        containerColor = scheme.surfaceContainerLow,
        // The handle's slot is the sheet's top edge; on black that edge gets a 1 dp line (design 2.3). Dot: the kit's
        // three-dot handle, which draws the sheet's outline itself.
        dragHandle = if (LocalUiStyle.current.isDot) {
            { DotSheetHandle() }
        } else {
            {
                val edge = if (LocalThemeFlags.current.amoled) Modifier.topEdge(scheme.outlineVariant) else Modifier
                Box(edge.fillMaxWidth(), contentAlignment = Alignment.Center) { BottomSheetDefaults.DragHandle() }
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.l).padding(bottom = Spacing.l)) {
            IconWell(Icons.Outlined.AutoFixHigh, Modifier.part(0))
            if (LocalUiStyle.current.isDot) {
                // Dot: a sheet heading in dot type (mono capitals when it is long), still where focus lands.
                DotHeading(
                    OnboardingCopy.SHEET_TITLE,
                    Modifier.padding(top = Spacing.m).part(1).focusRequester(title).focusable(),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = Int.MAX_VALUE,
                )
            } else {
                Text(
                    OnboardingCopy.SHEET_TITLE,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .padding(top = Spacing.m)
                        .part(1)
                        .semantics { heading() }
                        .focusRequester(title)
                        .focusable(),
                )
            }
            Column(Modifier.part(2)) {
                Text(
                    OnboardingCopy.sheetBody(stringResource(R.string.app_name)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Spacing.sm),
                )
                Text(
                    OnboardingCopy.SHEET_TRASH,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Spacing.sm),
                )
            }
            Column(Modifier.part(3)) {
                Button(
                    onClick = { closeThen(onAllow) },
                    modifier = Modifier.fillMaxWidth().padding(top = Spacing.l).heightIn(min = Spacing.touchTarget),
                ) { Text(dotCase(OnboardingCopy.SHEET_ALLOW)) }
                TextButton(
                    onClick = { closeThen(onNotNow) },
                    modifier = Modifier.fillMaxWidth().padding(top = Spacing.s).heightIn(min = Spacing.touchTarget),
                ) { Text(dotCase(OnboardingCopy.SHEET_NOT_NOW)) }
            }
        }
        // Focus lands on the title (design 5.3).
        LaunchedEffect(Unit) { title.requestFocus() }
    }
}

/** A 1 dp line along the top edge of a sheet, following its [Corners.xl] corners. */
internal fun Modifier.topEdge(color: Color): Modifier = drawBehind {
    val stroke = 1.dp.toPx()
    val inset = stroke / 2
    val r = Corners.xl.toPx()
    val w = size.width
    val edge = Path().apply {
        moveTo(inset, r)
        arcTo(Rect(inset, inset, 2 * r - inset, 2 * r - inset), 180f, 90f, forceMoveTo = false)
        lineTo(w - r, inset)
        arcTo(Rect(w - 2 * r + inset, inset, w - inset, 2 * r - inset), 270f, 90f, forceMoveTo = false)
    }
    drawPath(edge, color, style = Stroke(stroke))
}
