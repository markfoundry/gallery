package com.markfoundry.gallery

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.gallery.actions.rememberMediaActions
import com.markfoundry.gallery.data.drive.TreeIds
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.freeup.BracketedRead
import com.markfoundry.gallery.freeup.FreeUp
import com.markfoundry.gallery.freeup.FreeUpRules
import com.markfoundry.gallery.freeup.LocalOriginals
import com.markfoundry.gallery.freeup.LocalRead
import com.markfoundry.gallery.freeup.LocalRef
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.ui.freeup.FolderChoice
import com.markfoundry.gallery.ui.freeup.FreeUpAction
import com.markfoundry.gallery.ui.freeup.FreeUpController
import com.markfoundry.gallery.ui.freeup.FreeUpNav
import com.markfoundry.gallery.ui.freeup.FreeUpScreen
import com.markfoundry.gallery.ui.freeup.FreeUpToolCard
import com.markfoundry.gallery.ui.freeup.FreedEntry
import com.markfoundry.gallery.ui.freeup.FreedScreen
import com.markfoundry.gallery.ui.freeup.rememberFreeUpHost
import com.markfoundry.gallery.ui.theme.GalleryTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Debug builds only: the emulator measurements of docs/FREE_UP_SPACE.md. Start it from adb with
 * `adb shell am start -n com.markfoundry.gallery/.FreeUpHarnessActivity --es probe <probe> ...` (the manifest entry needs the DUMP
 * permission, which only the shell holds) and read logcat tag `FreeUpHarness`. It logs counts, booleans and ids only: no name, no
 * path, no size, no hash. Probes:
 * - `read --el id N`: the item read plainly, as the original through [LocalOriginals] and [BracketedRead], and with a bare
 *   `setRequireOriginal`: whether each read worked, whether they agree, how many bytes differ and how many of those are zeros;
 * - `trash --el id N --ez to true|false`: one Trash or Restore request for the item, its answer and what changed in its row;
 * - `bulk --ei n N`: N tiny photos of this app's own, then one Trash request for all of them: whether it can be made, the answer, how
 *   many landed;
 * - `tree [--es initial <authority>/<document id>]`: the system folder picker; of the tree picked, its provider, its root id, whether its id is a "raw:" path, how many
 *   folders deep it is, and what Free up space makes of it (nothing is granted or kept);
 * - `screens --es scenario <name> [--es then ask,confirm,check,stop,putback,show]`: the Free up space screens (the real words, page and controller)
 *   over [ScenarioEngine], which answers a named scenario and never opens MediaStore, a drive or a backup file: `choose`, `choose-nothing`,
 *   `choose-empty`, `choose-freed`, `choose-intrash`, `choose-both`, `choose-gone`, `choose-hanging`, `blocked-<refusal>` (nodestination,
 *   onthisphone, unknownstorage, nogrant, notconnected, locationaccessoff, nophotoaccess, vaultimportopen, backuprunning), `checking`,
 *   `checking-queued`, `ready`, `ready-mismatch`, `ready-nomatch`, `ready-android11`, `ready-allowed`, `moving`, `result`, `result-declined`,
 *   `result-stopped`, `result-couldnotask`, `result-noanswer`, `result-changed`, `result-late`, `result-rest`, `result-putbackrest` and `result-putbackgone` (with `--es then ask,confirm,putback`), and each of them as `bucket-<name>` with a bucket as destination
 *   (`bucket-result-gone` with `--es then ask,confirm,putbackgone`: a copy gone after the move), `result-locationlost`, `result-threw` (the move throws), `result-threw-waiting` (it throws while 200 wait for Android; 15 seconds later the Allow lands), `result-noroom` (with `--es then ask,confirm,putback`), `checking-resuming`,
 *   `freed`, `freed-empty`, `freed-two-drives`, and `card-*` for the Cleanup card.
 *   `--es then` runs those buttons in order once the screen has read the engine (`confirm` only does anything after `ask`).
 * - `cleanup`: deletes this app's own photos in the probe folder (Trash included).
 * The measuring probes only ever write the probe folder's own photos, and send Trash requests only for the item they are given; the `screens` probe sends nothing.
 */
class FreeUpHarnessActivity : ComponentActivity() {
    private var answer: CountDownLatch? = null
    private var code = Int.MIN_VALUE
    private var picked: Uri? = null
    private val launcher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        code = r.resultCode
        answer?.countDown()
    }
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        picked = uri
        answer?.countDown()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val probe = intent.getStringExtra("probe").orEmpty()
        if (probe == "screens") {
            showScreens()
            return
        }
        if (probe == "host") {
            showHost()
            return
        }
        if (probe == "backupcfg") {
            // The emulator's own backup settings, to see the Back up page with a drive destination: `--es tree <uri>` sets one, `--es
            // tree clear` takes it away again. Logs whether a destination was there before and after, never the value.
            val store = com.markfoundry.gallery.backup.BackupStores.config(applicationContext)
            val tree = intent.getStringExtra("tree")
            Log.i(TAG, "backupcfg: before has destination=${store.flow.value.treeUri != null}")
            if (tree != null) store.update { it.copy(treeUri = tree.takeIf { t -> t != "clear" }, destName = if (tree == "clear") "" else "Test card") }
            Thread.sleep(500)
            Log.i(TAG, "backupcfg: after has destination=${store.flow.value.treeUri != null}")
            finish()
            return
        }
        val id = intent.getLongExtra("id", -1L)
        val to = intent.getBooleanExtra("to", true)
        val n = intent.getIntExtra("n", 0)
        val initial = intent.getStringExtra("initial")
        thread(name = "freeup-harness") {
            try {
                when (probe) {
                    "read" -> read(id)
                    "trash" -> trash(id, to)
                    "bulk" -> bulk(n)
                    "tree" -> tree(initial)
                    "cleanup" -> cleanup()
                    else -> Log.i(TAG, "run: no probe")
                }
            } catch (e: Throwable) {
                Log.i(TAG, "run: $probe failed ${e.javaClass.name}")
            }
            Log.i(TAG, "run: $probe end")
        }
    }

    /**
     * Free up space and Freed up as the shell has them: one `MediaActions` handed to both through the real [rememberFreeUpHost], and
     * the screens swapped in and out of the composition as navigation does (the new one composes before the old one is disposed, and
     * back). With scenario `host-ready` the Move taps ask the real requests for one request (a job, never an answer: it is cancelled at
     * once, and the item is one no library has), so a move that finds no requests ends "Could not ask Android" and one that finds
     * them "Moved 1 item to Trash". Start it with `--es probe host --es scenario host-ready`.
     */
    private fun showHost() {
        val scenario = intent.getStringExtra("scenario") ?: "host-ready"
        val engine = ScenarioEngine(scenario)
        val store = SettingsStore(applicationContext)
        setContent {
            val settings by store.flow.collectAsStateWithLifecycle()
            GalleryTheme(settings) {
                val actions = rememberMediaActions(onChanged = {})
                var screen by remember { mutableStateOf("freeup") }
                BackHandler(enabled = screen == "freed") { screen = "freeup" }
                if (screen == "freeup") {
                    val host = rememberFreeUpHost(actions, engine)
                    val nav = FreeUpNav(
                        openTrash = { Log.i(TAG, "host: nav trash") },
                        openBackup = { Log.i(TAG, "host: nav backup") },
                        openVault = { Log.i(TAG, "host: nav vault") },
                        openFreed = { Log.i(TAG, "host: nav freed"); screen = "freed" },
                        openDrives = { Log.i(TAG, "host: nav drives") },
                        startBackup = { Log.i(TAG, "host: nav start backup") },
                        openLocationSettings = { Log.i(TAG, "host: nav location settings") },
                        allowLocation = { Log.i(TAG, "host: nav allow location") },
                        allowMediaManagement = { Log.i(TAG, "host: nav media management") },
                    )
                    FreeUpScreen(host.controller, nav, onBack = ::finish)
                } else {
                    FreedEntry(actions, onBack = { screen = "freeup" }, onOpenTrash = {}, onOpenDrives = {}, onOpenDriveAt = {}, engine = engine)
                }
            }
        }
    }

    /** The screens of Free up space over a scenario: the real composables, a scripted engine, nothing sent anywhere. */
    private fun showScreens() {
        val scenario = intent.getStringExtra("scenario") ?: "choose"
        val then = intent.getStringExtra("then").orEmpty().split(',').filter { it.isNotBlank() }
        val engine = ScenarioEngine(scenario)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = FreeUpController(engine, { HarnessRequests }, scope, driveName = { engine.destName }, manage = { engine.manage })
        // What the shell reads from the backup's list: three folders, so the Folders row and its sheet show something.
        controller.setFolderList(listOf(FolderChoice("DCIM/Camera/", "Camera", 6_200), FolderChoice("Pictures/Screenshots/", "Screenshots", 2_400), FolderChoice("WhatsApp/Media/WhatsApp Images/", "WhatsApp Images", 1_100)))
        val store = SettingsStore(applicationContext)
        val nav = FreeUpNav(
            openTrash = { Log.i(TAG, "screens: nav trash") },
            openBackup = { Log.i(TAG, "screens: nav backup") },
            openVault = { Log.i(TAG, "screens: nav vault") },
            openFreed = { Log.i(TAG, "screens: nav freed") },
            openDrives = { Log.i(TAG, "screens: nav drives") },
            startBackup = { Log.i(TAG, "screens: nav start backup") },
            openLocationSettings = { Log.i(TAG, "screens: nav location settings") },
            allowLocation = { Log.i(TAG, "screens: nav allow location") },
            allowMediaManagement = { Log.i(TAG, "screens: nav media management") },
        )
        setContent {
            val settings by store.flow.collectAsStateWithLifecycle()
            GalleryTheme(settings) {
                when {
                    engine.name.startsWith("freed") -> FreedScreen(controller, onBack = ::finish, onOpenTrash = nav.openTrash, onOpenDrives = nav.openDrives, onOpenDriveAt = { Log.i(TAG, "screens: nav drive at a folder") }, phoneFree = { 63_000_000_000L })
                    engine.name.startsWith("card") -> Box(Modifier.padding(WindowInsets.systemBars.asPaddingValues()).padding(16.dp)) {
                        FreeUpToolCard(onOpen = { Log.i(TAG, "screens: card opened") }, engine = engine)
                    }
                    else -> FreeUpScreen(controller, nav, onBack = ::finish, showNoMatches = "show" in then)
                }
            }
        }
        // The buttons the scenario asks for, in order, once the screen has read the engine (a slow phone is waited for, never skipped).
        fun waitUntil(ms: Long, ok: () -> Boolean) {
            val end = System.currentTimeMillis() + ms
            while (!ok() && System.currentTimeMillis() < end) Thread.sleep(100)
        }
        thread(name = "freeup-harness-then") {
            runCatching {
                waitUntil(30_000) { controller.ui.value.loaded }
                Thread.sleep(1_000)
                for (step in then) {
                    when (step) {
                        "check" -> {
                            controller.perform(FreeUpAction.CHECK)
                            waitUntil(5_000) { controller.ui.value.check.active || controller.ui.value.refusal != null }
                        }
                        "ask" -> {
                            controller.perform(FreeUpAction.MOVE)
                            waitUntil(5_000) { controller.ui.value.confirming }
                        }
                        "confirm" -> {
                            controller.perform(FreeUpAction.CONFIRM_MOVE)
                            waitUntil(5_000) { controller.ui.value.move != null || controller.ui.value.result != null }
                        }
                        "stop" -> controller.perform(FreeUpAction.STOP_MOVE)
                        "choose" -> controller.perform(FreeUpAction.CHOOSE_AGAIN)
                        "tryagain" -> controller.perform(FreeUpAction.TRY_AGAIN)
                        "putback" -> controller.perform(FreeUpAction.PUT_BACK)
                        "putbackgone" -> controller.perform(FreeUpAction.PUT_BACK_GONE)
                    }
                    Thread.sleep(800)
                }
            }
            Log.i(TAG, "screens: $scenario ready")
        }
    }

    private fun imageUri(id: Long): Uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

    private fun bytesOf(open: () -> java.io.InputStream?): Result<ByteArray> = runCatching { open()?.use { it.readBytes() } ?: error("no stream") }

    private fun outcome(r: Result<ByteArray>): String = r.fold({ "read" }, { e -> e.javaClass.simpleName })

    private fun sha(b: ByteArray?): String? = b?.let { Fingerprint.of(it.inputStream()).sha256 }

    private fun read(id: Long) {
        val local = LocalOriginals(this)
        val ref = LocalRef(id, video = false, untyped = false)
        val row = runCatching { local.row(ref) }.getOrNull()
        Log.i(TAG, "read: access=${local.canReadOriginals} row=${row != null} trashed=${row?.trashed}")
        val plain = bytesOf { contentResolver.openInputStream(imageUri(id)) }
        val original = bytesOf { local.openOriginal(ref, trashed = row?.trashed == true) }
        val raw = bytesOf { contentResolver.openInputStream(MediaStore.setRequireOriginal(imageUri(id))) }
        Log.i(TAG, "read: plain=${outcome(plain)} original=${outcome(original)} rawRequireOriginal=${outcome(raw)}")
        val a = plain.getOrNull()
        val b = original.getOrNull()
        Log.i(TAG, "read: plainIsRowSize=${a != null && row != null && a.size.toLong() == row.sizeBytes} plainEqualsOriginal=${a != null && b != null && sha(a) == sha(b)}")
        if (a != null && b != null) {
            val diff = (0 until minOf(a.size, b.size)).filter { a[it] != b[it] }
            Log.i(TAG, "read: sameSize=${a.size == b.size} differingBytes=${diff.size} zeroedInPlain=${diff.count { a[it] == 0.toByte() }}")
        }
        val bracketed = runCatching { BracketedRead.read(local, ref, trashed = row?.trashed == true) }
        val print = (bracketed.getOrNull() as? LocalRead.Read)?.print
        Log.i(TAG, "read: bracketed=${bracketed.getOrNull()?.javaClass?.simpleName ?: bracketed.exceptionOrNull()?.javaClass?.simpleName} equalsOriginal=${print != null && b != null && print.sha256 == sha(b)}")
    }

    /** Waits up to five minutes for [launch]'s answer (a request's or the picker's). */
    private fun await(launch: () -> Unit) {
        val latch = CountDownLatch(1)
        answer = latch
        code = Int.MIN_VALUE
        runOnUiThread(launch)
        latch.await(5, TimeUnit.MINUTES)
    }

    private fun ask(pending: android.app.PendingIntent): Int {
        await { launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build()) }
        return code
    }

    private fun trash(id: Long, to: Boolean) {
        val local = LocalOriginals(this)
        val ref = LocalRef(id, video = false, untyped = false)
        val before = local.row(ref)
        val t0 = System.currentTimeMillis()
        val result = ask(MediaStore.createTrashRequest(contentResolver, listOf(imageUri(id)), to))
        Thread.sleep(1_000)
        val after = local.row(ref)
        Log.i(TAG, "trash: to=$to result=$result ms=${System.currentTimeMillis() - t0} trashed=${after?.trashed}")
        Log.i(TAG, "trash: sameSize=${before?.sizeBytes == after?.sizeBytes} sameModified=${before?.modifiedSec == after?.modifiedSec} generationChanged=${before?.generation != after?.generation} expiresInDays=${after?.expiresSec?.takeIf { it > 0 }?.let { (it * 1000 - System.currentTimeMillis()) / 86_400_000L }}")
    }

    private fun tree(initial: String?) {
        // `--es initial <authority>/<document id>` opens the picker there ("home:" is the storage provider's Documents root).
        val start = initial?.let { DocumentsContract.buildDocumentUri(it.substringBefore('/'), it.substringAfter('/')) }
        await { picker.launch(start) }
        val t = picked?.toString() ?: run {
            Log.i(TAG, "tree: none picked")
            return
        }
        val docId = TreeIds.treeDocumentId(t)
        val depth = docId?.let(TreeIds::pathOf)?.split('/')?.count { it.isNotEmpty() } ?: -1
        val system = TreeIds.authority(t) == TreeIds.EXTERNAL_STORAGE
        // A root id of the system's provider is a volume's id ("primary", "home", "1234-ABCD"); anything else is not logged.
        val root = if (system) docId?.let(TreeIds::volumeOf) else "(other provider)"
        val (dest, why) = FreeUpRules.destinationOf(BackupConfig(treeUri = t))
        val volumes = FreeUp.service(this).volumes()
        val onVolume = dest?.let { FreeUpRules.volumeRefusal(it, volumes) }
        Log.i(TAG, "tree: systemProvider=$system root=$root raw=${docId?.startsWith("raw:")} depth=$depth refusal=$why volumeRefusal=$onVolume")
        val listed = volumes.orEmpty()
        Log.i(TAG, "tree: volumesAnswered=${volumes != null} volumes=${listed.size} mounted=${listed.count { it.mounted }} removable=${listed.count { !it.primary }} ids=${listed.map { it.uuid ?: "(phone)" }}")
    }

    private fun tinyJpeg(i: Int): ByteArray {
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFF000000.toInt() or (i * 2654435761L).toInt().and(0xFFFFFF))
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    private fun bulk(n: Int) {
        val t0 = System.currentTimeMillis()
        val uris = ArrayList<Uri>(n)
        for (i in 0 until n) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "probe_$i.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: continue
            contentResolver.openOutputStream(uri)?.use { it.write(tinyJpeg(i)) }
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            uris += uri
        }
        Log.i(TAG, "bulk: inserted=${uris.size} ms=${System.currentTimeMillis() - t0}")
        val t1 = System.currentTimeMillis()
        val pending = try {
            MediaStore.createTrashRequest(contentResolver, uris, true)
        } catch (e: RuntimeException) {
            Log.i(TAG, "bulk: request for ${uris.size} not made ${e.javaClass.name}")
            return
        }
        Log.i(TAG, "bulk: request for ${uris.size} made ms=${System.currentTimeMillis() - t1}")
        val t2 = System.currentTimeMillis()
        val result = ask(pending)
        Log.i(TAG, "bulk: result=$result ms=${System.currentTimeMillis() - t2}")
        Thread.sleep(2_000)
        val rows = LocalOriginals(this).rows(uris.map { LocalRef(ContentUris.parseId(it), video = false, untyped = false) })
        Log.i(TAG, "bulk: trashed=${rows.values.count { it?.trashed == true }} inLibrary=${rows.values.count { it != null && !it.trashed }} gone=${rows.values.count { it == null }}")
    }

    private fun cleanup() {
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(FOLDER, packageName))
        }
        val deleted = contentResolver.delete(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), args)
        // An earlier version of this harness left a photo's plain bytes here for the host: never again, and gone now.
        val leftover = java.io.File(cacheDir, "freeup-plain.jpg").let { it.exists() && it.delete() }
        Log.i(TAG, "cleanup: deleted=$deleted leftoverRemoved=$leftover")
    }

    private companion object {
        const val TAG = "FreeUpHarness"
        const val FOLDER = "Pictures/FreeUpProbe/"
    }
}
