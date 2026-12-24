package com.markfoundry.gallery.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.Copyright
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.markfoundry.gallery.R
import com.markfoundry.gallery.settings.OpenSourceLicences
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.WellSize
import com.markfoundry.gallery.ui.components.WellTone
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.Spacing

/** Version, the working name, the licence and the offline promise. Nothing here opens a link. */
@Composable
fun AboutCard(facts: PackageFacts, shape: Shape, flash: Boolean) {
    val name = stringResource(R.string.app_name)
    RowSurface(shape, highlight = flash) {
        Column(Modifier.padding(Spacing.cardPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                IconWell(Icons.Outlined.PhotoLibrary, size = WellSize.MEDIUM, tone = WellTone.PRIMARY)
                Column {
                    Text(name, style = MaterialTheme.typography.headlineSmall)
                    Text("Version ${facts.versionName} (${facts.versionCode})", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            AboutLine(Icons.AutoMirrored.Outlined.Label, "Working name", "\"$name\" is a working name. The final name is chosen before the store release.")
            AboutLine(
                Icons.Outlined.Gavel, "Licence",
                "PolyForm Strict 1.0.0. Free for personal and other noncommercial use. Sharing copies and making changed versions are not allowed.",
            )
            AboutLine(Icons.Outlined.Copyright, "Copyright", "Copyright (c) 2026 Priyanshu Garg")
            AboutLine(Icons.Outlined.WifiOff, "Offline", "No links, no update checks, no account. Everything here works without a connection.")
        }
    }
}

@Composable
private fun AboutLine(icon: ImageVector, title: String, text: String) {
    Row(Modifier.fillMaxWidth().padding(top = Spacing.m), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The libraries inside the app, each with its licence (design 5.38 group 3). */
@Composable
fun LicenceRows(flash: Boolean) {
    val all = OpenSourceLicences.all
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        GroupLabel("Open source licences")
        all.forEachIndexed { i, lib ->
            RowSurface(segmentShape(i, all.size), highlight = flash && i == 0) { RowContent(lib.name, lib.licence) }
        }
    }
}
