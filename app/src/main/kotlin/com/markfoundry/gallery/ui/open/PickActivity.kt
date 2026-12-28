package com.markfoundry.gallery.ui.open

import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaRead
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.domain.FormatKind
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.ui.cloudlib.ForegroundSweep
import com.markfoundry.gallery.ui.privacy.SecureAppWindow
import com.markfoundry.gallery.ui.albums.CoverThumb
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.thumbPx
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.tileDescription
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.GalleryTheme
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The app as a picker (owner request): GET_CONTENT and PICK for photos and videos. Lists the library items the
 * request accepts (its type and EXTRA_MIME_TYPES), one or several (EXTRA_ALLOW_MULTIPLE), and answers with their Uris
 * and a one-time read grant only, never a persistable or write grant.
 */
class PickActivity : ComponentActivity() {
    // cloudlib: this is the app coming to the front too, so the saved copies past their time go (docs/CLOUD_BACKUP.md 13.10).
    override fun onResume() {
        super.onResume()
        ForegroundSweep.onForeground(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // An extra of the caller's own class makes every read of the extras throw here: such a request is read as one with none.
        val extra = runCatching { intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList() }.getOrNull().orEmpty()
        val type = intent.type
        val kinds = OpenRequests.pickKinds(type, extra)
        val multiple = runCatching { intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) }.getOrDefault(false)
        val wanted: (MediaItem) -> Boolean = { item ->
            (if (item.isVideo) FormatKind.VIDEO else FormatKind.IMAGE) in kinds && OpenRequests.accepts(item.mime, type, extra)
        }
        val store = SettingsStore(applicationContext)
        setResult(RESULT_CANCELED)
        setContent {
            val settings by store.flow.collectAsStateWithLifecycle()
            SecureAppWindow(settings.hideRecentsPreview) // statsblur: "Hide app preview in recent apps" covers every screen of the app
            GalleryTheme(settings) {
                PickScreen(OpenRequests.pickTitle(kinds, multiple), multiple, wanted, onPicked = ::answer, onCancel = ::finish)
            }
        }
    }

    private fun answer(items: List<MediaItem>) {
        if (items.isEmpty()) return finish()
        val clip = ClipData.newRawUri(null, items.first().uri).apply { items.drop(1).forEach { addItem(ClipData.Item(it.uri)) } }
        val result = Intent().setData(items.first().uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        result.clipData = clip
        setResult(RESULT_OK, result)
        finish()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickScreen(title: String, multiple: Boolean, wanted: (MediaItem) -> Boolean, onPicked: (List<MediaItem>) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    var access by remember { mutableStateOf(MediaAccess.current(context)) }
    var reload by remember { mutableStateOf(0) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = MediaAccess.current(context)
        reload++
    }
    LifecycleResumeEffect(Unit) {
        access = MediaAccess.current(context)
        onPauseOrDispose {}
    }
    val items by produceState<List<MediaItem>?>(null, access, reload) {
        value = if (access == Access.NONE) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) {
                when (val r = MediaSource.read(context)) {
                    is MediaRead.Items -> r.items.filter(wanted)
                    is MediaRead.Failed -> emptyList()
                }
            }
        }
    }
    val chosen = remember { mutableStateListOf<MediaItem>() }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = {
            PushedTopBar(
                if (chosen.isEmpty()) title else "${chosen.size} selected",
                onCancel,
                scroll,
                actions = {
                    if (multiple && chosen.isNotEmpty()) TextButton(onClick = { onPicked(chosen.toList()) }) { Text("Done") }
                },
            )
        },
    ) { padding ->
        val list = items
        when {
            access == Access.NONE -> EmptyState(
                Icons.Outlined.PhotoLibrary,
                "Allow access to photos",
                Modifier.padding(padding),
                body = "To choose from here, allow ${AppInfo.NAME} to see your photos and videos. Nothing leaves this phone.",
                actionLabel = "Allow access",
                onAction = { request.launch(MediaAccess.permissionsToRequest()) },
            )
            list == null -> EmptyState(Icons.Outlined.PhotoLibrary, "Loading", Modifier.padding(padding), tone = EmptyTone.WORKING)
            list.isEmpty() -> EmptyState(Icons.Outlined.PhotoLibrary, "Nothing to choose", Modifier.padding(padding), body = "No photo or video here fits what the other app asked for.")
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(PickTile),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = Spacing.groupItemGap,
                    end = Spacing.groupItemGap,
                    top = padding.calculateTopPadding(),
                    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + Spacing.m,
                ),
                horizontalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
                verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
            ) {
                items(list, key = { it.id }) { item ->
                    val selected = item in chosen
                    PickTileView(item, selected) {
                        when {
                            !multiple -> onPicked(listOf(item))
                            selected -> chosen.remove(item)
                            else -> chosen.add(item)
                        }
                    }
                }
            }
        }
    }
}

private val PickTile = Spacing.xxl * 2

@Composable
private fun PickTileView(item: MediaItem, selected: Boolean, onToggle: () -> Unit) {
    val ring = if (selected) BorderStroke(Spacing.xs, MaterialTheme.colorScheme.primary) else null
    Box(
        Modifier
            .aspectRatio(1f)
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics { contentDescription = tileDescription(item) }
            .then(if (ring != null) Modifier.border(ring, GalleryShape.xs) else Modifier),
    ) {
        CoverThumb(item, thumbPx(PickTile), GalleryShape.xs, Modifier.fillMaxSize())
        if (item.isVideo) {
            // White over the photo, as the grid's own badges are.
            Icon(Icons.Outlined.PlayCircle, contentDescription = null, tint = Color.White, modifier = Modifier.align(Alignment.Center))
        }
        if (selected) {
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(Spacing.xs),
            )
        }
    }
}
