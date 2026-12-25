package com.markfoundry.gallery.ui.people

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FaceRetouchingOff
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.markfoundry.gallery.AppName
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.SegmentedList
import com.markfoundry.gallery.ui.components.WellSize
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.Spacing

/**
 * People is on but this build has no face models (they are not bundled until the owner approves fetching them,
 * docs/models.md). Said plainly: what is missing, that nothing was scanned and no face data exists, and the way out.
 * The engine opens no face database in this state, so the claims stay true.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsMissingScreen(onBack: () -> Unit, onSettings: () -> Unit, onTurnOff: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PushedTopBar(
            "People", onBack, TopAppBarDefaults.pinnedScrollBehavior(),
            actions = { PeopleMenu(listOf(MenuEntry("People settings", Icons.Outlined.Settings, onClick = onSettings))) },
        )
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Spacing.screenMargin),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            IconWell(Icons.Outlined.FaceRetouchingOff, Modifier.padding(top = Spacing.xl).appear(), size = WellSize.LARGE)
            Text(
                "Face models are not installed",
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = Spacing.l).semantics { heading() },
            )
            Text(
                "People is on, but this version of ${AppName.NAME} does not include the two files it needs to find faces. " +
                    "Nothing has been scanned and no face data is stored.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = Spacing.s).widthIn(max = PeopleSizes.reviewCard + Spacing.xxl),
            )
            SegmentedList(Modifier.padding(top = Spacing.l)) {
                item("Face detector", supporting = "YuNet, about 230 KB", icon = Icons.Outlined.Extension, trailing = { NotInstalled() })
                item("Face grouping model", supporting = "SFace, about 9.9 MB", icon = Icons.Outlined.Extension, trailing = { NotInstalled() })
            }
            Text(
                "${AppName.NAME} downloads model files only for Smart search, Live Text and Cutout. The face models are part of the app, so they can only arrive with an update of the app.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = Spacing.sm, start = Spacing.xs, end = Spacing.xs),
            )
            OutlinedButton(onClick = onTurnOff, modifier = Modifier.padding(vertical = Spacing.l).heightIn(min = Spacing.touchTarget)) {
                Text(dotCase("Turn off People"))
            }
        }
    }
}

@Composable
private fun NotInstalled() {
    Text(dotCase("Not installed"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * The models are present but could not be used, or People's own data could not be read (design 5.24 error state):
 * "Try again" reads again and retries the scan, and the way out is pinned below it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleNotWorkingScreen(onBack: () -> Unit, onSettings: () -> Unit, onTryAgain: () -> Unit, onTurnOff: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PushedTopBar(
            "People", onBack, TopAppBarDefaults.pinnedScrollBehavior(),
            actions = { PeopleMenu(listOf(MenuEntry("People settings", Icons.Outlined.Settings, onClick = onSettings))) },
        )
        EmptyState(
            Icons.Outlined.ErrorOutline,
            "People is not working on this phone",
            body = "Face grouping could not start. Nothing was changed.",
            actionLabel = "Try again",
            onAction = onTryAgain,
            tone = EmptyTone.ERROR,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = onTurnOff,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = Spacing.l).heightIn(min = Spacing.touchTarget),
        ) { Text(dotCase("Turn off People")) }
    }
}

/** Before the first answer about the models arrives: the bar and the grid's placeholders, never a spinner. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleLoadingScreen(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Top) {
        PushedTopBar("People", onBack, TopAppBarDefaults.pinnedScrollBehavior())
        PlaceholderGrid()
    }
}
