package com.markfoundry.gallery.ui.stats

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.domain.StatsSlice
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.Route
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens

/**
 * Stats, start to finish, behind one composable: the numbers and, for a tapped figure, the photos behind it, with their
 * own back stack (saved across rotation; system back pops it, then calls [onBack]). [onOpen] is the shell's viewer
 * opener; [actions] is the shell's `MediaActions` for the selection bar of the photos screen. [onOpenRoute] opens another
 * area by its route (Library size: Cleanup's large files).
 */
@Composable
fun StatsEntry(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenRoute: (String) -> Unit = {},
) {
    // The stack holds the encoded slices ("" is the numbers), so it survives the process being recreated.
    var stack by rememberSaveable { mutableStateOf(listOf(OVERVIEW)) }
    var forward by remember { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    var calendarYear by rememberSaveable { mutableStateOf<Int?>(null) }
    val list = rememberLazyListState()
    val ui = rememberStatsUi(vm, retry)
    val motion = LocalMotion.current

    fun push(slice: StatsSlice) {
        forward = true
        stack = stack + slice.encode()
    }

    fun pop() {
        if (stack.size > 1) {
            forward = false
            stack = stack.dropLast(1)
        } else {
            onBack()
        }
    }

    BackHandler(enabled = stack.size > 1) { pop() }

    AnimatedContent(
        stack.last(),
        modifier = modifier.fillMaxSize(),
        transitionSpec = { stackTransition(forward, motion) },
        label = "statsStack",
    ) { route ->
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            val slice = if (route == OVERVIEW) null else StatsSlice.decode(route)
            if (slice == null) {
                StatsScreen(
                    ui = ui,
                    list = list,
                    calendarYear = calendarYear,
                    onCalendarYear = { calendarYear = it },
                    onSlice = ::push,
                    onLargeFiles = { onOpenRoute(largeFilesRoute()) },
                    onRetry = { retry++ },
                    onBack = ::pop,
                )
            } else {
                StatsPhotosScreen(vm, settings, actions, slice, onOpen, onBack = ::pop)
            }
        }
    }
}

private const val OVERVIEW = ""

/** Pushing grows the new screen in from 0.96; going back shrinks the leaving one towards 0.9 (design 4.4). */
private fun AnimatedContentTransitionScope<String>.stackTransition(forward: Boolean, m: MotionTokens): ContentTransform = when {
    m.reduced -> fadeIn(m.effects()) togetherWith fadeOut(m.effects())
    forward -> (fadeIn(m.effects()) + scaleIn(m.spatial(), initialScale = PUSH_SCALE)) togetherWith fadeOut(m.effectsFast())
    else -> fadeIn(m.effects()) togetherWith (fadeOut(m.effects()) + scaleOut(m.spatial(), targetScale = POP_SCALE))
}

private const val PUSH_SCALE = 0.96f
private const val POP_SCALE = 0.9f

/** Where the Size row goes: Cleanup's large files (the route [CleanupKind.fromRoute] reads back). */
internal fun largeFilesRoute(): String = Route.cleanup(CleanupKind.LARGE)
