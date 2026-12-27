package com.markfoundry.gallery

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.gallery.freeup.BracketedRead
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
import com.markfoundry.gallery.ui.freeup.FreedScreen
import com.markfoundry.gallery.ui.theme.GalleryTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Debug builds only: the three measurements of docs/FREE_UP_SPACE.md, on the emulator. Start it from adb with
 * `adb shell am start -n com.markfoundry.gallery/.FreeUpHarnessActivity --es probe <probe> ...` (the manifest entry needs
 * the DUMP permission, which only the shell holds) and read logcat tag `FreeUpHarness`. Probes:
 * - `read --el id N`: the item read plainly, as the original through [LocalOriginals] and [BracketedRead], and with a bare
 *   `setRequireOriginal`; sizes, hashes and how many bytes differ; the plain bytes are left in the app's cache for the host;
 * - `trash --el id N --ez to true|false`: one Trash or Restore request for the item, its answer and the row after;
 * - `bulk --ei n N`: N tiny photos of this app's own, then one Trash request for all of them: whether it can be made, the answer, how
 *   many landed;
 * - `cleanup`: deletes this app's own photos in the probe folder (Trash included);
 * - `screens --es scenario <name> [--es then ask,confirm,check,stop,show]`: the Free up space screens (the real words, page and controller)
 *   over [ScenarioEngine], which answers a named scenario and never opens MediaStore, a drive or a backup file: `choose`, `choose-nothing`,
 *   `choose-empty`, `choose-freed`, `choose-intrash`, `choose-both`, `choose-gone`, `choose-hanging`, `blocked-<refusal>` (nodestination,
 *   onthisphone, unknownstorage, nogrant, notconnected, locationaccessoff, nophotoaccess, vaultimportopen, backuprunning), `checking`,
 *   `checking-queued`, `ready`, `ready-mismatch`, `ready-nomatch`, `ready-android11`, `ready-allowed`, `moving`, `result`, `result-declined`,
 *   `result-stopped`, `result-couldnotask`, `result-noanswer`, `result-changed`, `freed`, `freed-empty`, and `card-*` for the Cleanup card.
 *   `--es then` runs those buttons in order once the screen has read the engine (`confirm` only does anything after `ask`).
 * The measuring probes only ever write the probe folder's own photos, and send Trash requests only for the item they are given.
 */
class FreeUpHarnessActivity : ComponentActivity() {
    private var answer: CountDownLatch? = null
    private var code = Int.MIN_VALUE
    private val launcher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        code = r.resultCode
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
        val id = intent.getLongExtra("id", -1L)
        val to = intent.getBooleanExtra("to", true)
        val n = intent.getIntExtra("n", 0)
        thread(name = "freeup-harness") {
            try {
                when (probe) {
                    "read" -> read(id)
                    "trash" -> trash(id, to)
                    "bulk" -> bulk(n)
                    "cleanup" -> cleanup()
                    else -> Log.i(TAG, "run: no probe")
                }
            } catch (e: Throwable) {
                Log.i(TAG, "run: $probe failed ${e.javaClass.name}")
            }
            Log.i(TAG, "run: $probe end")
        }
    }

    /** The screens of Free up space over a scenario: the real composables, a scripted engine, nothing sent anywhere. */
    private fun showScreens() {
        val scenario = intent.getStringExtra("scenario") ?: "choose"
        val then = intent.getStringExtra("then").orEmpty().split(',').filter { it.isNotBlank() }
        val engine = ScenarioEngine(scenario)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = FreeUpController(engine, { HarnessRequests }, scope, driveName = { "Backup SSD" }, manage = { engine.manage })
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
            allowMediaManagement = { Log.i(TAG, "screens: nav media management") },
        )
        setContent {
            val settings by store.flow.collectAsStateWithLifecycle()
            GalleryTheme(settings) {
                when {
                    scenario.startsWith("freed") -> FreedScreen(controller, onBack = ::finish, onOpenTrash = nav.openTrash, onOpenDrives = nav.openDrives, phoneFree = { 63_000_000_000L })
                    scenario.startsWith("card") -> Box(Modifier.padding(WindowInsets.systemBars.asPaddingValues()).padding(16.dp)) {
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
                    }
                    Thread.sleep(800)
                }
            }
            Log.i(TAG, "screens: $scenario ready")
        }
    }

    private fun imageUri(id: Long): Uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

    private fun bytesOf(open: () -> java.io.InputStream?): Result<ByteArray> = runCatching { open()?.use { it.readBytes() } ?: error("no stream") }

    private fun describe(r: Result<ByteArray>): String = r.fold(
        { b -> "${b.size}/${Fingerprint.of(b.inputStream()).sha256.take(12)}" },
        { e -> e.javaClass.simpleName },
    )

    private fun read(id: Long) {
        val local = LocalOriginals(this)
        val ref = LocalRef(id, video = false, untyped = false)
        val row = runCatching { local.row(ref) }
        Log.i(TAG, "read: access=${local.canReadOriginals} row=${row.getOrNull()?.let { "size=${it.sizeBytes} modified=${it.modifiedSec} generation=${it.generation} trashed=${it.trashed} expires=${it.expiresSec}" } ?: row.exceptionOrNull()?.javaClass?.simpleName}")
        val plain = bytesOf { contentResolver.openInputStream(imageUri(id)) }
        val original = bytesOf { local.openOriginal(ref, trashed = row.getOrNull()?.trashed == true) }
        val raw = bytesOf { contentResolver.openInputStream(MediaStore.setRequireOriginal(imageUri(id))) }
        Log.i(TAG, "read: plain=${describe(plain)} original=${describe(original)} rawRequireOriginal=${describe(raw)}")
        // The plain bytes, for a byte-by-byte look from the host (`run-as`, debug builds only).
        plain.getOrNull()?.let { java.io.File(cacheDir, "freeup-plain.jpg").writeBytes(it) }
        val a = plain.getOrNull()
        val b = original.getOrNull()
        if (a != null && b != null) {
            val diff = (0 until minOf(a.size, b.size)).filter { a[it] != b[it] }
            val zeroed = diff.count { a[it] == 0.toByte() }
            Log.i(TAG, "read: sameSize=${a.size == b.size} differingBytes=${diff.size} zeroedInPlain=$zeroed first=${diff.firstOrNull()} last=${diff.lastOrNull()}")
        }
        val bracketed = runCatching { BracketedRead.read(local, ref, trashed = row.getOrNull()?.trashed == true) }
        Log.i(TAG, "read: bracketed=${bracketed.getOrNull()?.let { r -> if (r is LocalRead.Read) "Read ${r.print.size}/${r.print.sha256.take(12)}" else r.toString() } ?: bracketed.exceptionOrNull()?.javaClass?.simpleName}")
    }

    /** Sends [pending] and waits for its answer (up to five minutes). */
    private fun ask(pending: android.app.PendingIntent): Int {
        val latch = CountDownLatch(1)
        answer = latch
        code = Int.MIN_VALUE
        runOnUiThread { launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build()) }
        latch.await(5, TimeUnit.MINUTES)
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
        Log.i(TAG, "trash: to=$to result=$result ms=${System.currentTimeMillis() - t0}")
        Log.i(TAG, "trash: before size=${before?.sizeBytes} modified=${before?.modifiedSec} generation=${before?.generation} trashed=${before?.trashed}")
        Log.i(TAG, "trash: after size=${after?.sizeBytes} modified=${after?.modifiedSec} generation=${after?.generation} trashed=${after?.trashed} expires=${after?.expiresSec}")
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
        Log.i(TAG, "cleanup: deleted=$deleted")
    }

    private companion object {
        const val TAG = "FreeUpHarness"
        const val FOLDER = "Pictures/FreeUpProbe/"
    }
}
