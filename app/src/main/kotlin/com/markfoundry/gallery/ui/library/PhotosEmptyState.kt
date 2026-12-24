package com.markfoundry.gallery.ui.library

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * The Photos tab with nothing to show. Either the library is empty (offer the camera) or the only
 * photos are screenshots that are hidden (offer to show them).
 */
@Composable
internal fun PhotosEmptyState(onlyScreenshots: Boolean, onShowScreenshots: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PhotoStack(if (onlyScreenshots) Icons.Rounded.Screenshot else Icons.Rounded.PhotoLibrary)
        Spacer(Modifier.height(28.dp))
        Text(
            text = if (onlyScreenshots) "Only screenshots here" else "No photos yet",
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (onlyScreenshots) {
                "Screenshots are hidden from Photos, and that is all there is right now."
            } else {
                "Photos and videos you take or save on this phone show up here, grouped by date."
            },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 320.dp),
        )
        Spacer(Modifier.height(24.dp))
        if (onlyScreenshots) {
            FilledTonalButton(onClick = onShowScreenshots, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text("Show screenshots")
            }
        } else {
            Button(
                onClick = {
                    val camera = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(camera)
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, "No camera app found", Toast.LENGTH_SHORT).show()
                    }
                },
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            ) {
                Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text("Open camera")
            }
        }
    }
}

/** Three fanned tonal cards with the icon on the front one. */
@Composable
private fun PhotoStack(icon: ImageVector) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.size(150.dp, 132.dp), contentAlignment = Alignment.Center) {
        Card(scheme.tertiaryContainer, rotation = -12f, dx = -26f)
        Card(scheme.secondaryContainer, rotation = 9f, dx = 24f)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(96.dp)
                .graphicsLayer {
                    shadowElevation = 6.dp.toPx()
                    shape = RoundedCornerShape(28.dp)
                    clip = true
                }
                .background(scheme.primaryContainer),
        ) {
            Icon(icon, contentDescription = null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(44.dp))
        }
    }
}

@Composable
private fun Card(color: Color, rotation: Float, dx: Float) {
    Box(
        Modifier
            .size(84.dp)
            .graphicsLayer {
                rotationZ = rotation
                translationX = dx * density
                shape = RoundedCornerShape(24.dp)
                clip = true
            }
            .background(color),
    )
}
