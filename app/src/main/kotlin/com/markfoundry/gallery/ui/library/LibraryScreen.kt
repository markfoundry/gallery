package com.markfoundry.gallery.ui.library

import android.content.res.Configuration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row as LayoutRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import coil3.compose.AsyncImage
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBarsPadding
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaManage
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.LaunchedEffect

@Composable
fun LibraryRoute(settings: AppSettings, onSettings: ((AppSettings) -> AppSettings) -> Unit) {
    val context = LocalContext.current
    var access by remember { mutableStateOf(MediaAccess.current(context)) }
    var canManage by remember { mutableStateOf(MediaManage.isGranted(context)) }
    var items by remember { mutableStateOf<List<MediaItem>?>(null) }
    var reload by remember { mutableStateOf(0) }

    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = MediaAccess.current(context)
        reload++
    }

    // The user can change access in system settings, and photos can change while we are away.
    LifecycleResumeEffect(Unit) {
        access = MediaAccess.current(context)
        canManage = MediaManage.isGranted(context)
        reload++
        onPauseOrDispose {}
    }

    LaunchedEffect(access, reload) {
        items = if (access == Access.NONE) null else withContext(Dispatchers.IO) { MediaSource.load(context) }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when {
            access == Access.NONE -> PermissionPrompt(onAllow = { request.launch(MediaAccess.permissionsToRequest()) })
            items == null -> CenterText("Loading your library...")
            items!!.isEmpty() -> CenterText("No photos or videos yet.")
            else -> {
                val partial = access == Access.PARTIAL
                // Asked once; "Not now" and "Allow" both count. Deleting still works without it, with a system dialog.
                val askManage = MediaManage.supported() && !canManage && !settings.manageMediaPrompted
                Column {
                    if (partial || askManage) {
                        Column(Modifier.statusBarsPadding()) {
                            if (partial) {
                                PartialBanner(onSelectMore = { request.launch(MediaAccess.permissionsToRequest()) })
                            }
                            if (askManage) {
                                ManageMediaBanner(
                                    onAllow = {
                                        onSettings { it.copy(manageMediaPrompted = true) }
                                        context.startActivity(MediaManage.settingsIntent(context))
                                    },
                                    onNotNow = { onSettings { it.copy(manageMediaPrompted = true) } },
                                )
                            }
                        }
                    }
                    Timeline(items!!, settings, topInsetHandled = partial || askManage)
                }
            }
        }
    }
}

@Composable
private fun Timeline(items: List<MediaItem>, settings: AppSettings, topInsetHandled: Boolean) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val columns = if (landscape) settings.columnsLandscape else settings.columnsPortrait
    val rows = remember(items, settings.grouping) { Grouping.rows(items, settings.grouping) }
    val gap = settings.spacingDp.dp
    // Ask for a thumbnail a bit larger than the tile so it stays sharp after rounding.
    val tilePx = with(LocalDensity.current) { (LocalConfiguration.current.screenWidthDp.dp / columns).roundToPx() }

    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = Modifier.fillMaxSize(),
        // The banners above already clear the status bar.
        contentPadding = WindowInsets.safeDrawing
            .let { if (topInsetHandled) it.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom) else it }
            .asPaddingValues(),
        verticalArrangement = Arrangement.spacedBy(gap),
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        items(
            items = rows,
            key = { it.key },
            span = { if (it is Row.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
            contentType = { if (it is Row.Header) "header" else "tile" },
        ) { row ->
            when (row) {
                is Row.Header -> Text(
                    text = row.label,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                )
                is Row.Tile -> Tile(row.item, tilePx)
            }
        }
    }
}

@Composable
private fun Tile(item: MediaItem, sizePx: Int) {
    Box(modifier = Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)) {
        AsyncImage(
            model = MediaThumb(item.uri, sizePx.coerceAtLeast(96)),
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (item.isVideo) {
            Text(
                text = formatDuration(item.durationMs),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(Color(0x99000000))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
    }
}

internal fun formatDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

@Composable
private fun PermissionPrompt(onAllow: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Photos", style = MaterialTheme.typography.headlineMedium)
        Text(
            "To show your photos and videos, Photos needs access to them. Everything stays on this phone: the app has no internet permission.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 16.dp),
        )
        Button(onClick = onAllow) { Text("Allow access") }
    }
}

@Composable
private fun PartialBanner(onSelectMore: () -> Unit) {
    LayoutRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(PaddingValues(horizontal = 12.dp, vertical = 4.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Showing only the photos you selected.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onSelectMore) { Text("Select more") }
    }
}

@Composable
private fun ManageMediaBanner(onAllow: () -> Unit, onNotNow: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.tertiaryContainer)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            "Delete and edit without a confirmation for every photo? Allow media management in the next screen. " +
                "Deleted photos always go to Trash first.",
            style = MaterialTheme.typography.bodyMedium,
        )
        LayoutRow {
            TextButton(onClick = onNotNow) { Text("Not now") }
            TextButton(onClick = onAllow) { Text("Allow") }
        }
    }
}

@Composable
private fun CenterText(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}
