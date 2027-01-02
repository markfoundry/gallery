package com.markfoundry.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.backup.cloud.removal.DeleteItem
import com.markfoundry.gallery.cloudlib.DemoCloudDeletes
import com.markfoundry.gallery.cloudlib.DemoCloudLibrary
import com.markfoundry.gallery.cloudlib.DemoRestoreQueue
import com.markfoundry.gallery.cloudlib.DemoRows
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.settings.ThemeMode
import com.markfoundry.gallery.settings.UiStyle
import com.markfoundry.gallery.ui.cloudlib.CloudLibraryNav
import com.markfoundry.gallery.ui.cloudlib.CloudLibraryScreen
import com.markfoundry.gallery.ui.cloudlib.CloudViewerNav
import com.markfoundry.gallery.ui.cloudlib.CloudViewerScreen
import com.markfoundry.gallery.ui.cloudlib.DeleteSheet
import com.markfoundry.gallery.ui.cloudlib.DeletedScreen
import com.markfoundry.gallery.ui.cloudlib.rememberCloudImageLoader
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.gallery.ui.components.BarHost
import com.markfoundry.gallery.ui.components.LocalBarHost
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.rememberBarHostState
import com.markfoundry.gallery.ui.components.rememberHaptics
import com.markfoundry.gallery.ui.theme.GalleryTheme

/**
 * Debug builds only: the Cloud library screens over a demo library that has no bucket and no network (synthetic items and thumbnails made on the
 * phone). Start it from adb, every look and state one `am start`:
 * `adb -s emulator-5556 shell am start -n com.markfoundry.gallery/.CloudLibraryHarnessActivity --es state ready --es look dot --ez dark true`
 * - `state`: the library's state: `idle`, `reading`, `reading-counts`, `reading-tiles`, `checking`, `ready`, `ready-after-reading`, `ready-lost`,
 *   `ready-partial`, `ready-partial-lost`, `ready-gaps`, `ready-notfresh`, `ready-nokey`, `empty`, `offline`, `offline-none`, `metered`,
 *   `metered-saved`, `off`, `refused-noconn`, `refused-noconn-saved`, `refused-<reason>` (wrong_code, newer_format, wrong_key, clock, ...);
 * - `look`: `classic` (default) or `dot`; `dark`: true or false (default false);
 * - `restore`: the restore card's state (`idle`, `going`, `going-static`, `paused-network`, `paused-system`, `paused-backup`, `cannot-tell`, `no-room`, `stopped`, `refused`,
 *   `bad-answers`, `done`, `partial`, `trash`) and `check`: what the restore sheet finds (`ok`, `already`, `all-here`, `partial-access`,
 *   `no-location`, `no-room`, `backup`, `restore-running`, `slow`, `many`): see [DemoRestoreQueue];
 * - `view`: an item number to open the viewer on at once (a tap on a tile opens it too); `open`: what opening a photo or a video does: see [DemoOriginals]
 *   (`ok`, `slow`, `metered`, `damaged`, `missing`, `noroom`, `offline`, `bad`, `unreachable`, `refused`, `refused-noconn`).
 * - `delete`: the card of Delete from cloud (`none`, `waiting`, `busy`, `time`, `cannot`, `done`, `mixed`, `hidden`), `deleted`: what the list of
 *   deleted items shows (`some`, `empty`, `unknown`, `cannot-erase`), and `sheet`: a sheet to open at once (`delete`: the confirm sheet for 12
 *   items, 3 of them not on this phone; `delete-refused`: the same, and the request is not saved; `held`: the grid of deleted items): see [DemoCloudDeletes].
 *   Nothing is deleted anywhere: the harness has no cloud.
 * It needs the DUMP permission (the manifest), which only the shell holds, so no other app can start it.
 */
class CloudLibraryHarnessActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val state = intent.getStringExtra("state") ?: "ready"
        val restore = intent.getStringExtra("restore") ?: "idle"
        val check = intent.getStringExtra("check") ?: "ok"
        val open = intent.getStringExtra("open") ?: "ok"
        val view = intent.getIntExtra("view", -1)
        val delete = intent.getStringExtra("delete") ?: "none"
        val deleted = intent.getStringExtra("deleted") ?: "some"
        val sheet = intent.getStringExtra("sheet")
        val dot = intent.getStringExtra("look") == "dot"
        val dark = intent.getBooleanExtra("dark", false)
        val store = SettingsStore(applicationContext)
        setContent {
            val saved by store.flow.collectAsStateWithLifecycle()
            val settings = remember(saved, dot, dark) { saved.copy(uiStyle = if (dot) UiStyle.DOT else UiStyle.STANDARD, themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT) }
            val library = remember { DemoCloudLibrary(applicationContext, state, open) }
            var viewer by remember { mutableStateOf<Pair<List<String>, Int>?>(if (view >= 0) library.ids() to view else null) }
            val queue = remember { DemoRestoreQueue(restore, check) }
            val deletes = remember { DemoCloudDeletes(delete, deleted, refuse = sheet == "delete-refused") }
            var sheetNow by remember { mutableStateOf(sheet) }
            GalleryTheme(settings) {
                val barHost = rememberBarHostState()
                CompositionLocalProvider(LocalBarHost provides barHost, LocalHaptics provides rememberHaptics(settings.haptics)) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(Modifier.fillMaxSize()) {
                            CloudLibraryScreen(
                                library = library,
                                restore = queue,
                                nav = CloudLibraryNav(openViewer = { ids, i -> viewer = ids to i }, stopBackup = {}),
                                onBack = ::finish,
                                settings = settings,
                                host = "s3.example.invalid",
                                deletes = deletes,
                            )
                            when (sheetNow) {
                                "delete", "delete-refused" -> DeleteSheet(
                                    deletes, List(12) { DeleteItem(DemoRows.idOf(it), 28_000_000L + it * 1_000_000L, isVideo = it % 4 == 0, onPhone = it >= 3) }, librarySize = 30,
                                    onDismiss = { sheetNow = null }, onAsked = { sheetNow = null },
                                )
                                "held" -> Surface(Modifier.fillMaxSize()) {
                                    val loader = rememberCloudImageLoader(library.thumbs, allowMetered = false, epoch = 0, awake = { true })
                                    DeletedScreen(deletes, loader, LibraryRows.EMPTY, settings, openVault = null, onClose = { sheetNow = null })
                                }
                            }
                            viewer?.let { (ids, index) ->
                                CloudViewerScreen(
                                    library, queue, ids, index, CloudViewerNav(), onBack = { if (view >= 0) finish() else viewer = null },
                                    blurInViewer = settings.blurInViewer, restored = false,
                                )
                            }
                            BarHost(barHost, navBar = null, docked = false, hideOnScroll = false, modifier = Modifier.align(Alignment.BottomCenter))
                        }
                    }
                }
            }
        }
    }
}
