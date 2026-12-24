package com.markfoundry.gallery.ui.viewer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MotionPhotosOn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MotionPhotoReader
import com.markfoundry.gallery.ui.components.dot.SignalDot
import com.markfoundry.gallery.ui.theme.DotPalette
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.ViewerSizes
import com.markfoundry.gallery.ui.theme.isDot
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val STILL_RETURN_MS = 200L

/**
 * Motion Photos in the viewer (design 5.9): which items have an embedded clip, and playing it over the still through
 * the viewer's one player. The clip is copied once to the app's cache (the player cannot read a byte range of a
 * content URI) and that copy also serves "Save video as a copy".
 */
@Stable
internal class MotionPhotos(private val context: Context, private val video: ViewerVideo) {
    /** Probed items: the clip, or null when the photo has none (flagged or not). Missing key = not probed yet. */
    private val found = mutableStateMapOf<Long, MotionPhotoReader.Embedded?>()

    /** The still whose clip is on screen, or null. */
    var playingId by mutableStateOf<Long?>(null)
        private set
    /** True while the clip plays because a finger holds the photo (released = back to the still at once). */
    var held by mutableStateOf(false)
        private set

    fun clipOf(id: Long): MotionPhotoReader.Embedded? = found[id]

    fun isMotion(id: Long): Boolean = found[id] != null

    suspend fun probe(item: MediaItem) {
        if (item.isVideo || item.id in found) return
        if (item.mime != "image/jpeg") {
            found[item.id] = null
            return
        }
        found[item.id] = withContext(Dispatchers.IO) { MotionFiles.locate(context, item) }
    }

    /** Plays the clip of [item] once; [hold] = while a finger is down. False when there is nothing to play. */
    suspend fun play(item: MediaItem, hold: Boolean): Boolean {
        val clip = found[item.id] ?: return false
        val file = withContext(Dispatchers.IO) { MotionFiles.clipFile(context, item, clip) } ?: return false
        held = hold
        playingId = item.id
        video.playClip(item.id, Uri.fromFile(file))
        return true
    }

    fun stop() {
        val id = playingId ?: return
        playingId = null
        held = false
        video.unload(id)
    }

    /** The clip reached its end: back to the still. */
    fun finished() = stop()
}

@Composable
internal fun rememberMotionPhotos(video: ViewerVideo): MotionPhotos {
    val context = LocalContext.current.applicationContext
    val motion = remember(video) { MotionPhotos(context, video) }
    LaunchedEffect(motion, video.ended, motion.playingId) {
        if (motion.playingId != null && video.ended) {
            // 200 ms back to the still (design 5.9), then the clip is unloaded.
            delay(STILL_RETURN_MS)
            motion.finished()
        }
    }
    return motion
}

/** The clip over the still: cross-fades in over 120 ms once its first frame is drawn (design 5.9). */
@Composable
internal fun MotionOverlay(item: MediaItem, motion: MotionPhotos, video: ViewerVideo) {
    if (motion.playingId != item.id || video.loadedId != item.id) return
    val shown = video.renderedId == item.id && !video.ended
    val tokens = LocalMotion.current
    val alpha by animateFloatAsState(
        if (shown) 1f else 0f,
        tokens.tweenOrFade(if (shown) MOTION_FADE_IN_MS else MOTION_FADE_OUT_MS, easing = LinearEasing),
        label = "motionFade",
    )
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val aspect = video.aspect.takeIf { it > 0f }
        VideoSurface(
            video,
            Modifier
                .then(if (aspect != null) Modifier.aspectRatio(aspect) else Modifier.fillMaxSize())
                .graphicsLayer { this.alpha = alpha },
        )
    }
}

/**
 * The "Motion" chip (design 5.9): black 50% with the motion icon while still; filled white with black text and a thin
 * progress ring round the icon while playing. Tapping plays the clip once; it is also the tap alternative to holding.
 */
@Composable
internal fun MotionChip(playing: Boolean, progress: Float, onPlay: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalMotion.current
    // Dot: the chip stays black and dotted; a signal dot says it is playing (DESIGN-DOT 5, "Overlay chip").
    val dot = LocalUiStyle.current.isDot
    val container by animateColorAsState(if (playing && !dot) Color.White else Color.Black.copy(alpha = 0.5f), tokens.effects(), label = "motionChip")
    val content by animateColorAsState(if (playing && !dot) Color.Black else Color.White, tokens.effects(), label = "motionChipText")
    OverlayChip(
        text = "Motion",
        icon = null,
        container = container,
        content = content,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onPlay)
            .semantics(mergeDescendants = true) { contentDescription = "Motion Photo. Double tap to play." },
        leading = {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(OVERLAY_CHIP_ICON)) {
                if (playing && dot) {
                    SignalDot(color = Color(DotPalette.SIGNAL_DARK))
                } else if (playing) {
                    CircularProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.size(OVERLAY_CHIP_ICON),
                        color = content,
                        trackColor = content.copy(alpha = 0.2f),
                        strokeWidth = ViewerSizes.motionRingStroke,
                    )
                    Icon(Icons.Outlined.MotionPhotosOn, contentDescription = null, tint = content, modifier = Modifier.size(ViewerSizes.motionIcon))
                } else {
                    Icon(Icons.Outlined.MotionPhotosOn, contentDescription = null, tint = content, modifier = Modifier.size(OVERLAY_CHIP_ICON))
                }
            }
        },
    )
}

private const val MOTION_FADE_IN_MS = 120
private const val MOTION_FADE_OUT_MS = 200

/** File work for Motion Photos: finding the clip, copying it out, and the two "Save ... as a copy" actions. */
internal object MotionFiles {
    private const val CACHE_DIR = "motion"
    private const val KEEP = 6

    fun locate(context: Context, item: MediaItem): MotionPhotoReader.Embedded? = runCatching {
        context.contentResolver.openFileDescriptor(item.uri, "r")?.use { pfd ->
            val size = pfd.statSize.takeIf { it > 0 } ?: return@use null
            FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                val read = { pos: Long, count: Int ->
                    val n = minOf(count.toLong(), size - pos).toInt()
                    if (pos < 0 || n <= 0) {
                        null
                    } else {
                        val buf = ByteBuffer.allocate(n)
                        var total = 0
                        while (total < n) {
                            val r = ch.read(buf, pos + total)
                            if (r <= 0) break
                            total += r
                        }
                        buf.array().copyOf(total)
                    }
                }
                val head = read(0L, MotionPhotoReader.HEAD_BYTES) ?: return@use null
                MotionPhotoReader.locate(head, size, read)
            }
        }
    }.getOrNull()

    /** The clip as a file in the cache (copied on first use; only the last few are kept). */
    fun clipFile(context: Context, item: MediaItem, clip: MotionPhotoReader.Embedded): File? = runCatching {
        val dir = File(context.cacheDir, CACHE_DIR).apply { mkdirs() }
        val file = File(dir, "${item.id}-${item.modifiedSec}.mp4")
        if (file.isFile && file.length() == clip.length) return@runCatching file
        context.contentResolver.openFileDescriptor(item.uri, "r")?.use { pfd -> copyRange(pfd, clip.offset, clip.length, file) } ?: return@runCatching null
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP)?.forEach { it.delete() }
        file
    }.getOrNull()

    /** Saves the clip as a new video next to the photo. Returns false when it could not be written. */
    fun saveClip(context: Context, item: MediaItem, clip: MotionPhotoReader.Embedded): Boolean {
        val name = "${item.name.substringBeforeLast('.')}_motion.mp4"
        return insertCopy(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, name, "video/mp4", item.relativePath, "Movies/") { out ->
            context.contentResolver.openFileDescriptor(item.uri, "r")?.use { pfd -> copyRange(pfd, clip.offset, clip.length, out) } != null
        }
    }

    /** Saves the still alone (the bytes before the clip) as a new JPEG next to the photo. */
    fun saveStill(context: Context, item: MediaItem, clip: MotionPhotoReader.Embedded): Boolean {
        val name = "${item.name.substringBeforeLast('.')}_still.jpg"
        return insertCopy(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, name, "image/jpeg", item.relativePath, "Pictures/") { out ->
            context.contentResolver.openFileDescriptor(item.uri, "r")?.use { pfd -> copyRange(pfd, 0, clip.offset, out) } != null
        }
    }

    /**
     * A new MediaStore item written in place (pending until done). Tries the original's folder first; the system only
     * accepts some folders per media type, so [fallbackPath] is used when that one is refused.
     */
    internal fun insertCopy(
        context: Context,
        collection: Uri,
        name: String,
        mime: String,
        path: String,
        fallbackPath: String,
        write: (File) -> Boolean,
    ): Boolean {
        val resolver = context.contentResolver
        val tmp = File(context.cacheDir, "copy-${System.nanoTime()}")
        try {
            if (!write(tmp)) return false
            for (folder in listOf(path, fallbackPath).filter { it.isNotEmpty() }.distinct()) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: continue
                val ok = runCatching {
                    resolver.openOutputStream(uri)?.use { out -> tmp.inputStream().use { it.copyTo(out) } } != null
                }.getOrDefault(false)
                if (!ok) {
                    runCatching { resolver.delete(uri, null, null) }
                    return false
                }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                return true
            }
            return false
        } finally {
            tmp.delete()
        }
    }

    private fun copyRange(pfd: ParcelFileDescriptor, offset: Long, length: Long, to: File) {
        FileInputStream(pfd.fileDescriptor).channel.use { src ->
            to.outputStream().channel.use { dst ->
                var done = 0L
                while (done < length) {
                    val n = src.transferTo(offset + done, length - done, dst)
                    if (n <= 0) break
                    done += n
                }
                if (done != length) error("short copy")
            }
        }
    }
}
