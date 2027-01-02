package com.markfoundry.gallery.cloudlib

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.CloudLibrary
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryHealth
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRow
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.ObjectsCheck
import com.markfoundry.sealedbucket.backup.cloud.library.ListRows
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalOpener
import com.markfoundry.sealedbucket.backup.cloud.library.PhonePlace
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbResult
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbSource
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Debug builds only: a Cloud library with no bucket and no network. The items and their thumbnails are made on the phone (shapes on a gradient,
 * seeded by the item's place), so every state of the screens can be seen on the emulator. [scenario] says which state it settles in; see
 * [CloudLibraryHarnessActivity]. Nothing here reads a photo of the phone or sends anything anywhere.
 */
class DemoCloudLibrary(context: Context, private val scenario: String, open: String = "ok", count: Int = 240) : CloudLibrary {
    private val rows: LibraryRows = DemoRows.rows(count)
    private val savedAtMs = DemoRows.BASE_MS - 20 * 60_000L
    private val _state = MutableStateFlow<LibraryState>(LibraryState.Idle)
    override val state: StateFlow<LibraryState> get() = _state

    private var job: kotlinx.coroutines.Job? = null

    /** The ids in the list's order (a harness opens the viewer over them). */
    fun ids(): List<String> = (0 until rows.size).map { rows.id(it) }

    override fun read(scope: CoroutineScope, allowMetered: Boolean) {
        job?.cancel()
        job = scope.launch {
            val final = settled(allowMetered)
            // A visit that is shown reading first: the counts move, then the list settles (the demo's counts, not a real bucket's).
            if (scenario == "ready-after-reading") {
                for (done in 1..12) {
                    _state.value = LibraryState.Reading(done, 12, DemoRows.part(rows, done * 20))
                    delay(300)
                }
            }
            _state.value = final
        }
    }

    private fun settled(allowMetered: Boolean): LibraryState {
        val health = LibraryHealth()
        return when (scenario) {
            "idle" -> LibraryState.Idle
            "reading" -> LibraryState.Reading(0, 0, null)
            "reading-counts" -> LibraryState.Reading(340, 1020, null)
            "reading-tiles" -> LibraryState.Reading(340, 1020, DemoRows.part(rows, 90))
            "checking" -> LibraryState.Reading(3, 12, rows, savedAtMs)
            "ready", "ready-after-reading" -> LibraryState.Ready(rows, health, savedAtMs, fresh = true)
            "ready-lost" -> LibraryState.Ready(rows, health.copy(lost = 5), savedAtMs, fresh = true)
            "ready-partial" -> LibraryState.Ready(rows, health.copy(unreadable = 3), savedAtMs, fresh = true)
            "ready-partial-lost" -> LibraryState.Ready(rows, health.copy(unreadable = 3, lost = 5), savedAtMs, fresh = true)
            "ready-gaps" -> LibraryState.Ready(rows, health.copy(gaps = 2), savedAtMs, fresh = true)
            "ready-checking" -> LibraryState.Ready(rows, health.copy(objects = ObjectsCheck.CHECKING), savedAtMs, fresh = true)
            "ready-repairing" -> LibraryState.Ready(rows, health.copy(objects = ObjectsCheck.CHECKED, unlisted = 23), savedAtMs, fresh = true)
            "ready-not-shown" -> LibraryState.Ready(rows, health.copy(objects = ObjectsCheck.CHECKED, unlisted = 2000, hidden = 310, moreToRead = true), savedAtMs, fresh = true)
            "ready-not-shown-for-now" -> LibraryState.Ready(rows, health.copy(objects = ObjectsCheck.CHECKED, unlisted = 20000, hidden = 310), savedAtMs, fresh = true)
            "ready-could-not-check" -> LibraryState.Ready(rows, health.copy(objects = ObjectsCheck.PARTIAL), savedAtMs, fresh = true)
            "ready-gaps-whole" -> LibraryState.Ready(rows, health.copy(gaps = 2, objects = ObjectsCheck.CHECKED), savedAtMs, fresh = true)
            "ready-notfresh" -> LibraryState.Ready(rows, health, savedAtMs, fresh = false)
            "ready-nokey" -> LibraryState.Ready(rows, health.copy(keyObjectMissing = true), savedAtMs, fresh = true)
            "empty" -> LibraryState.Ready(LibraryRows.EMPTY, health.copy(objects = ObjectsCheck.CHECKED), savedAtMs, fresh = true)
            "empty-not-read" -> LibraryState.Ready(LibraryRows.EMPTY, health.copy(objects = ObjectsCheck.PARTIAL, hidden = 3, moreToRead = true), savedAtMs, fresh = true)
            "offline" -> LibraryState.Offline(rows, savedAtMs)
            "offline-none" -> LibraryState.Offline(null, 0)
            "metered" -> if (allowMetered) LibraryState.Ready(rows, health, savedAtMs, fresh = true) else LibraryState.NeedsMeteredOk(4_000_000, null)
            "metered-saved" -> if (allowMetered) LibraryState.Ready(rows, health, savedAtMs, fresh = true) else LibraryState.NeedsMeteredOk(4_000_000, rows, savedAtMs)
            "off" -> LibraryState.Refused(CloudWhy.NOT_ALLOWED)
            "refused-noconn" -> LibraryState.Refused(CloudWhy.NO_CONNECTION)
            "refused-noconn-saved" -> LibraryState.Refused(CloudWhy.NO_CONNECTION, rows, savedAtMs)
            else -> if (scenario.startsWith("refused-")) {
                LibraryState.Refused(CloudWhy.entries.firstOrNull { it.name.equals(scenario.removePrefix("refused-"), ignoreCase = true) } ?: CloudWhy.WRONG_CODE)
            } else {
                LibraryState.Ready(rows, health, savedAtMs, fresh = true)
            }
        }
    }

    override suspend fun details(id: String): CloudEntry? {
        val i = DemoRows.indexOf(id)
        if (i < 0 || i >= rows.size) return null
        val video = rows.isVideo(i)
        return CloudEntry(
            id = id, name = if (video) "clip_${i + 1}.mp4" else "photo_${i + 1}.jpg", folder = "DCIM/Camera/", mime = rows.mime(i), size = rows.sizeBytes(i),
            modifiedMs = rows.takenMs(i), takenMs = rows.takenMs(i), width = rows.width(i), height = rows.height(i), privateFolder = rows.isPrivate(i),
            sha256 = null, thumbnail = rows.hasThumb(i), atMs = DemoRows.BASE_MS,
        )
    }

    override suspend fun olderCopies(id: String): List<CloudEntry> {
        val i = DemoRows.indexOf(id)
        if (i < 0 || i >= rows.size) return emptyList()
        return (1..rows.olderCount(i)).mapNotNull { n -> details(id)?.let { it.copy(size = it.size - n * 90_000L, atMs = it.atMs - n * 86_400_000L * 3) } }
    }

    override suspend fun phonePlace(id: String): PhonePlace {
        val i = DemoRows.indexOf(id)
        return when {
            i < 0 || i >= rows.size -> PhonePlace.NotChecked
            rows.onPhone(i) -> PhonePlace.Here("DCIM/Camera/")
            i % 5 == 1 -> PhonePlace.InTrash
            else -> PhonePlace.NotFound
        }
    }

    override val thumbs: ThumbSource = object : ThumbSource {
        override suspend fun jpeg(id: String, allowMetered: Boolean): ThumbResult {
            val i = DemoRows.indexOf(id)
            if (i < 0) return ThumbResult.None
            delay(120L + (i % 7) * 60L)
            return when {
                i % 23 == 5 -> ThumbResult.Damaged
                i % 29 == 7 -> ThumbResult.None
                else -> ThumbResult.Jpeg(DemoThumbs.jpeg(i, rows.width(i).coerceAtLeast(1), rows.height(i).coerceAtLeast(1)))
            }
        }
    }

    override val originals: OriginalOpener = DemoOriginals(context.applicationContext, rows, open)

    override suspend fun clearSaved(): Boolean {
        delay(300)
        return true
    }
}

/** The demo's rows: dates newest first, a mix of photos and videos, a few private, on the phone, lost, without a thumbnail or with older copies. */
internal object DemoRows {
    /** 26 Dec 2026, 14:20 UTC. */
    const val BASE_MS = 1_798_294_800_000L
    private const val DAY_MS = 86_400_000L

    private val ids = HashMap<String, Int>()

    /** The object id of item [i]: 64 lower-case hex characters, made at run time (never written as text in the source). */
    fun idOf(i: Int): String = MessageDigest.getInstance("SHA-256").digest("demo-item-$i".toByteArray()).joinToString("") { "%02x".format(it) }

    fun indexOf(id: String): Int = synchronized(ids) { ids[id] } ?: -1

    fun rows(count: Int): LibraryRows {
        val list = (0 until count).map { i ->
            val id = idOf(i)
            synchronized(ids) { ids[id] = i }
            val video = i % 9 == 4
            val portrait = i % 4 == 1
            LibraryRow(
                id = id,
                takenMs = BASE_MS - (i / 6) * DAY_MS - (i % 6) * 3_600_000L,
                sizeBytes = if (video) 48_000_000L + i * 700_000L else 3_100_000L + (i % 11) * 410_000L,
                mime = if (video) "video/mp4" else "image/jpeg",
                width = if (portrait) 1200 else 1600,
                height = if (portrait) 1600 else 1200,
                isPrivate = i % 13 == 3,
                hasThumb = i % 17 != 9,
                onPhone = i % 3 == 0,
                lost = scenarioLost(i),
                olderCount = if (i % 31 == 2) 2 else 0,
            )
        }
        return ListRows(list, entryCount = 18_204, entryBytes = 96_100_000_000L)
    }

    private fun scenarioLost(i: Int): Boolean = i % 41 == 6

    /** The first [n] rows only: what a read that has fetched a few parts shows. */
    fun part(all: LibraryRows, n: Int): LibraryRows = ListRows((0 until minOf(n, all.size)).map { i ->
        LibraryRow(all.id(i), all.takenMs(i), all.sizeBytes(i), all.mime(i), all.width(i), all.height(i), all.isPrivate(i), all.hasThumb(i), all.onPhone(i), all.lost(i), all.olderCount(i))
    })
}

/** Pictures made on the phone: a gradient with a few shapes, different for every item, so a blurred tile is plainly a blur of something. */
internal object DemoThumbs {
    /** [longEdge] 320 is a thumbnail; a larger one is the photo itself and says [label] across it (so a photo is told from its thumbnail). */
    fun jpeg(seed: Int, width: Int, height: Int, longEdge: Int = 320, label: String? = null): ByteArray {
        val long = longEdge.toFloat() / maxOf(width, height)
        val w = maxOf(1, (width * long).toInt())
        val h = maxOf(1, (height * long).toInt())
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val hue = (seed * 37 % 360).toFloat()
        val top = Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.95f))
        val bottom = Color.HSVToColor(floatArrayOf((hue + 50f) % 360f, 0.7f, 0.55f))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        paint.color = Color.argb(230, 255, 255, 255)
        canvas.drawCircle(w * (0.25f + (seed % 5) * 0.12f), h * 0.3f, h * 0.14f, paint)
        paint.color = Color.argb(200, 20, 20, 30)
        canvas.drawRect(w * 0.1f, h * 0.62f, w * (0.5f + (seed % 3) * 0.15f), h * 0.9f, paint)
        paint.color = Color.argb(220, 255, 210, 60)
        canvas.drawRect(w * 0.62f, h * 0.45f, w * 0.78f, h * 0.9f, paint)
        if (label != null) {
            paint.color = Color.WHITE
            paint.textSize = h * 0.12f
            paint.isFakeBoldText = true
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(label, w / 2f, h * 0.55f, paint)
            // A fine grid, so a zoom shows detail the thumbnail never had.
            paint.strokeWidth = 2f
            paint.color = Color.argb(70, 255, 255, 255)
            for (n in 1 until 16) {
                canvas.drawLine(w * n / 16f, 0f, w * n / 16f, h.toFloat(), paint)
                canvas.drawLine(0f, h * n / 16f, w.toFloat(), h * n / 16f, paint)
            }
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 72, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
