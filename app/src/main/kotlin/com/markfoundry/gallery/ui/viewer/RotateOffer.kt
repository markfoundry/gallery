package com.markfoundry.gallery.ui.viewer

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.markfoundry.gallery.actions.RotateText
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.GalleryShape

/** A rotate that could not keep the file's format, waiting for the user's yes or no to a JPEG copy. */
internal class RotateAsk(val item: MediaItem, val degrees: Int, val offer: RotateText.Offer)

/**
 * Asked only when nothing that keeps the photo's format worked (owner report 12-25: a rotate must never turn a HEIC into
 * a JPG on its own). The button says what it will do; Cancel leaves everything as it was.
 */
@Composable
internal fun RotateOfferDialog(ask: RotateAsk, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = GalleryShape.xl,
        title = { Text(ask.offer.title) },
        text = { Text(ask.offer.body) },
        confirmButton = {
            Button(onClick = onConfirm) { Text(dotCase(ask.offer.confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dotCase(ask.offer.dismiss)) }
        },
    )
}
