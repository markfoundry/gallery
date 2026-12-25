package com.markfoundry.gallery.ui.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.ImageNotSupported
import androidx.compose.material.icons.outlined.Share
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import com.markfoundry.gallery.domain.FormatSupport
import com.markfoundry.gallery.ui.theme.Spacing

/**
 * Why a photo could not be shown (design 5.7's error pill, per format): the file is gone ([MISSING]: "Remove from
 * library"), its format has no decoder on this phone ([UNSUPPORTED]: TIFF, JPEG XL, AVIF before Android 12, an unknown
 * type), or the phone decodes the format and this file still failed ([DAMAGED]: cut or corrupt). The last two offer
 * "Open with another app", never a blank page.
 */
internal enum class ImageProblem(val action: String?) {
    MISSING(null),
    UNSUPPORTED("Open with another app"),
    DAMAGED("Open with another app"),
    ;

    /** The pill's line; [format] is the format's name ("" when unknown). */
    fun title(format: String): String = when (this) {
        MISSING -> "This file could not be opened"
        UNSUPPORTED -> if (format.isEmpty()) "This photo can't be shown on this phone" else "$format can't be shown on this phone"
        DAMAGED -> if (format.isEmpty()) "This file looks damaged or incomplete" else "This $format file looks damaged or incomplete"
    }

    companion object {
        fun of(missing: Boolean, mime: String, name: String?, sdk: Int): ImageProblem = when {
            missing -> MISSING
            FormatSupport.canDecode(mime, name, sdk) -> DAMAGED
            else -> UNSUPPORTED
        }
    }
}

/**
 * The pill over the thumbnail (or the placeholder) with the format's name, and the way out: Open with another app and
 * Share, or Remove from library when the file is gone. White on black 55%, like every overlay on a photo.
 */
@Composable
internal fun ImageProblemState(
    problem: ImageProblem,
    format: String,
    onOpenWith: (() -> Unit)?,
    onShare: (() -> Unit)?,
    onRemoveMissing: (() -> Unit)?,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = Spacing.l)) {
        Row(
            Modifier
                .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                .padding(horizontal = Spacing.m, vertical = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val icon = if (problem == ImageProblem.UNSUPPORTED) Icons.Outlined.ImageNotSupported else Icons.Outlined.BrokenImage
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(OVERLAY_CHIP_ICON))
            Text(
                problem.title(format),
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(start = Spacing.s),
            )
        }
        when {
            problem == ImageProblem.MISSING && onRemoveMissing != null ->
                FilledTonalButton(onClick = onRemoveMissing, modifier = Modifier.padding(top = Spacing.sm)) { Text("Remove from library") }
            // Stacked: side by side they wrap in a large font or the Dot face.
            problem != ImageProblem.MISSING && (onOpenWith != null || onShare != null) -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.s),
                modifier = Modifier.padding(top = Spacing.sm),
            ) {
                if (onOpenWith != null) {
                    FilledTonalButton(onClick = onOpenWith) {
                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(OVERLAY_CHIP_ICON))
                        Text(problem.action.orEmpty(), modifier = Modifier.padding(start = Spacing.s))
                    }
                }
                if (onShare != null) {
                    FilledTonalButton(onClick = onShare) {
                        Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(OVERLAY_CHIP_ICON))
                        Text("Share", modifier = Modifier.padding(start = Spacing.s))
                    }
                }
            }
        }
    }
}
