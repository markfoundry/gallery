package com.markfoundry.gallery.ui.viewer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.domain.PhotoDetails
import com.markfoundry.gallery.ui.components.formatDuration
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Details of one photo or video: when, what file, which camera, where. Rows with no data are left out. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InfoSheet(item: MediaItem, onDismiss: () -> Unit, onOpenMap: (Double, Double) -> Unit) {
    val context = LocalContext.current
    val sheetState = rememberBottomSheetState(SheetValue.Hidden)
    val details by produceState<PhotoDetails?>(null, item.id) {
        value = withContext(Dispatchers.IO) { loadDetails(context, item) }
    }
    val locale = LocalConfiguration.current.locales[0]
    val is24h = DateFormat.is24HourFormat(context)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp)
                .navigationBarsPadding()
                .animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                item.name,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(MediaFormat.type(item.mime, item.isVideo), if (item.isVideo) Icons.Outlined.Videocam else Icons.Outlined.Image)
                if (item.sizeBytes > 0) Pill(MediaFormat.fileSize(item.sizeBytes))
            }

            val date = MediaFormat.longDate(item.takenMs, ZoneId.systemDefault(), locale, is24h)
            if (date != null) {
                InfoCard(Icons.Outlined.CalendarToday, "Date") {
                    Primary(date)
                    Secondary(MediaFormat.dateSource(item.dateSource))
                }
            }

            val dims = listOfNotNull(
                MediaFormat.resolution(item.width, item.height),
                MediaFormat.megapixels(item.width, item.height).takeIf { !item.isVideo },
            )
            val length = item.durationMs.takeIf { item.isVideo && it > 0 }?.let { "Length ${formatDuration(it)}" }
            if (dims.isNotEmpty() || length != null) {
                InfoCard(if (item.isVideo) Icons.Outlined.Videocam else Icons.Outlined.Image, "Size") {
                    if (dims.isNotEmpty()) Primary(dims.joinToString(" · "))
                    length?.let { Secondary(it) }
                }
            }

            val path = item.relativePath.trimEnd('/').ifEmpty { item.bucket }
            if (path.isNotEmpty()) {
                InfoCard(Icons.Outlined.Folder, "Folder") {
                    Primary(item.bucket.ifEmpty { path.substringAfterLast('/') })
                    Secondary(path)
                }
            }

            val d = details
            AnimatedVisibility(visible = d?.hasCamera == true, enter = fadeIn()) {
                if (d != null) {
                    InfoCard(Icons.Outlined.CameraAlt, "Camera") {
                        d.camera?.let { Primary(it) }
                        d.lens?.let { Secondary(it) }
                        d.settingsLine?.let { Secondary(it) }
                        d.flash?.let { Secondary(it) }
                    }
                }
            }
            AnimatedVisibility(visible = d?.hasLocation == true, enter = fadeIn()) {
                val lat = d?.latitude
                val lon = d?.longitude
                if (lat != null && lon != null) {
                    InfoCard(Icons.Outlined.Place, "Location") {
                        Primary(MediaFormat.coordinates(lat, lon))
                        Spacer(Modifier.size(8.dp))
                        FilledTonalButton(onClick = { onOpenMap(lat, lon) }) {
                            Icon(Icons.Outlined.Map, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Open in maps")
                        }
                    }
                }
            }
            if (item.dateSource != DateSource.TAKEN && item.dateSource != DateSource.UNKNOWN) {
                Text(
                    "This file has no capture date, so the date shown is an estimate.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

/** A read-only label, not a button. */
@Composable
private fun Pill(text: String, icon: ImageVector? = null) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
            Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

@Composable
private fun InfoCard(icon: ImageVector, label: String, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp).size(22.dp))
            Spacer(Modifier.width(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                content()
            }
        }
    }
}

@Composable
private fun Primary(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun Secondary(text: String) {
    if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * Reads EXIF (photos) or the container's location (videos). With ACCESS_MEDIA_LOCATION the original is
 * opened so GPS is not redacted; without it, location is simply missing.
 */
private fun loadDetails(context: Context, item: MediaItem): PhotoDetails {
    val original = originalUri(context, item.uri)
    // The original can be refused (no permission after all): then the redacted file still has the camera data.
    return read(context, item, original) ?: read(context, item, item.uri).takeIf { original != item.uri } ?: PhotoDetails()
}

private fun read(context: Context, item: MediaItem, uri: Uri): PhotoDetails? = if (item.isVideo) {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val loc = MediaFormat.iso6709(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
        PhotoDetails(latitude = loc?.first, longitude = loc?.second)
    } catch (_: Exception) {
        null
    } finally {
        try {
            retriever.release()
        } catch (_: Exception) {
            // Already released or never opened.
        }
    }
} else {
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val exif = ExifInterface(stream)
            PhotoDetails.fromExif { exif.getAttribute(it) }
        }
    }.getOrNull()
}

private fun originalUri(context: Context, uri: Uri): Uri {
    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
    if (!granted) return uri
    return runCatching { MediaStore.setRequireOriginal(uri) }.getOrDefault(uri)
}
