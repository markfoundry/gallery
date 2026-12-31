package com.markfoundry.gallery.ui.onboarding

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import kotlin.math.abs

/**
 * "Showing {n} selected photos" with "Select more" and "Allow all" (design 5.2), for the top of the Photos grid, inside
 * its scroll: it scrolls away with the content. [visible] is `state.showPartialBanner`; [count] is how many items the
 * app can see. Swiping it sideways hides it for the session ([onHide]; TalkBack offers the same as an action). Carries its
 * own 16 dp side margin.
 */
@Composable
fun PartialAccessBanner(
    visible: Boolean,
    count: Int,
    onSelectMore: () -> Unit,
    onAllowAll: () -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(motion.effects()) + expandVertically(motion.spatial()),
        exit = fadeOut(motion.effects()) + shrinkVertically(motion.spatial()),
        modifier = modifier,
    ) {
        val swipe = rememberSwipeToDismissBoxState()
        // Read when the banner shows or the count changes: the permissions change only while the app is away, and both do then.
        val context = LocalContext.current
        val kind = remember(count) { MediaAccess.partialKind(context) }
        val text = remember(count, kind) { OnboardingCopy.partialBanner(count, kind = kind) }
        SwipeToDismissBox(
            state = swipe,
            backgroundContent = {},
            onDismiss = { onHide() },
            modifier = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s),
        ) {
            Banner(
                text = text,
                icon = Icons.Outlined.Info,
                tone = BannerTone.INFO,
                actions = listOfNotNull(
                    BannerAction(OnboardingCopy.SELECT_MORE, onSelectMore).takeIf { OnboardingCopy.offersSelectMore(kind) },
                    BannerAction(OnboardingCopy.ALLOW_ALL, onAllowAll),
                ),
                modifier = Modifier
                    .animateContentSize(motion.spatial())
                    // It fades as it follows the finger.
                    .graphicsLayer {
                        val dragged = runCatching { swipe.requireOffset() }.getOrDefault(0f)
                        alpha = if (size.width > 0f) 1f - (abs(dragged) / size.width).coerceIn(0f, 1f) else 1f
                    }
                    .semantics {
                        isTraversalGroup = true
                        customActions = listOf(CustomAccessibilityAction(OnboardingCopy.HIDE_BANNER) { onHide(); true })
                    },
            )
        }
    }
}
