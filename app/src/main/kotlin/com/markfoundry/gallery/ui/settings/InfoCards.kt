package com.markfoundry.gallery.ui.settings

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.Copyright
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.R
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.ManageStatus
import com.markfoundry.gallery.settings.PrivacyReport

/** What Android says about this install: version and the permissions it requested (merged manifest). */
data class PackageFacts(val versionName: String, val versionCode: Long, val requested: List<String>)

fun readPackageFacts(context: Context): PackageFacts {
    val pm = context.packageManager
    val info = if (Build.VERSION.SDK_INT >= 33) {
        pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
    }
    return PackageFacts(info.versionName ?: "unknown", info.longVersionCode, info.requestedPermissions?.toList().orEmpty())
}

@Composable
private fun IconBadge(icon: ImageVector, container: Color, content: Color) {
    Box(Modifier.size(44.dp).background(container, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun Pill(text: String, container: Color, content: Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = content,
        modifier = Modifier.background(container, CircleShape).padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

@Composable
private fun CardHeader(icon: ImageVector, container: Color, content: Color, title: String, pill: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconBadge(icon, container, content)
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (pill != null) Box(Modifier.padding(top = 4.dp)) { pill() }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.padding(top = 12.dp),
    ) { content() }
}

private val CardPadding = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp)

@Composable
fun AccessCard(access: Access, onSelectMore: () -> Unit, onAppSettings: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val (icon, pair) = when (access) {
        Access.FULL -> Icons.Outlined.CheckCircle to (c.primaryContainer to c.onPrimaryContainer)
        Access.PARTIAL -> Icons.Outlined.Collections to (c.tertiaryContainer to c.onTertiaryContainer)
        Access.NONE -> Icons.Outlined.Block to (c.errorContainer to c.onErrorContainer)
    }
    val label = when (access) {
        Access.FULL -> "Full"
        Access.PARTIAL -> "Selected photos only"
        Access.NONE -> "None"
    }
    Column(CardPadding.fillMaxWidth()) {
        CardHeader(icon, pair.first, pair.second, "Photo access") { Pill(label, pair.first, pair.second) }
        Supporting(
            when (access) {
                Access.FULL -> "Photos can see every photo and video on this phone. It only reads them; every change goes through Android."
                Access.PARTIAL -> "Photos sees only the items you picked. Pick more at any time, or allow all of them in app settings."
                Access.NONE -> "Photos cannot see your library. Allow access in app settings."
            },
            Modifier.padding(top = 10.dp),
        )
        Actions {
            if (access == Access.PARTIAL) {
                FilledTonalButton(onClick = onSelectMore) { Text("Select more") }
            }
            OutlinedButton(onClick = onAppSettings) { Text("App settings") }
        }
    }
}

@Composable
fun MediaManagementCard(status: ManageStatus, onOpen: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val (label, pair) = when (status) {
        ManageStatus.ALLOWED -> "Allowed" to (c.primaryContainer to c.onPrimaryContainer)
        ManageStatus.NOT_ALLOWED -> "Off" to (c.secondaryContainer to c.onSecondaryContainer)
        ManageStatus.UNSUPPORTED -> "Needs Android 12" to (c.surfaceContainerHighest to c.onSurfaceVariant)
    }
    Column(CardPadding.fillMaxWidth()) {
        CardHeader(Icons.Outlined.AdminPanelSettings, pair.first, pair.second, "Media management") { Pill(label, pair.first, pair.second) }
        Supporting(
            when (status) {
                ManageStatus.ALLOWED -> "Moving to Trash, moving and editing happen without a prompt for every photo. Deletes still go to Trash first."
                ManageStatus.NOT_ALLOWED -> "Android asks you to confirm each delete, move or edit. Allow media management to skip those prompts. Deletes still go to Trash first."
                ManageStatus.UNSUPPORTED -> "This phone's Android version does not have it, so Android asks you to confirm each change instead."
            },
            Modifier.padding(top = 10.dp),
        )
        if (status != ManageStatus.UNSUPPORTED) {
            Actions {
                if (status == ManageStatus.NOT_ALLOWED) {
                    FilledTonalButton(onClick = onOpen) { Text("Allow") }
                } else {
                    OutlinedButton(onClick = onOpen) { Text("Review") }
                }
            }
        }
    }
}

@Composable
private fun Promise(icon: ImageVector, text: String) {
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 12.dp))
    }
}

/** The privacy promise, and every permission Android says this app requested, read live. */
@Composable
fun PrivacyCard(requested: List<String>) {
    val c = MaterialTheme.colorScheme
    val lines = PrivacyReport.lines(requested)
    val offline = PrivacyReport.offline(requested)
    var expanded by rememberSaveable { mutableStateOf(false) }
    val shown = if (expanded) lines else lines.take(3)
    Column(CardPadding.fillMaxWidth().animateContentSize(spring(stiffness = 600f))) {
        CardHeader(Icons.Outlined.Shield, c.primaryContainer, c.onPrimaryContainer, "Private by design") {
            if (offline) Pill("Offline", c.primaryContainer, c.onPrimaryContainer) else Pill("Can go online", c.errorContainer, c.onErrorContainer)
        }
        Promise(Icons.Outlined.CloudOff, if (offline) "No internet permission: nothing can leave this phone." else "This build has the internet permission.")
        Promise(Icons.Outlined.VisibilityOff, "No analytics, no ads, no account, no tracking.")
        Promise(Icons.Outlined.PhoneAndroid, "Photos, settings and backups stay on this phone.")

        Text("What Android lets this app do", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 20.dp))
        Text(
            "Read from Android just now, not written by hand.",
            style = MaterialTheme.typography.bodySmall,
            color = c.onSurfaceVariant,
        )
        for (line in shown) {
            Row(Modifier.padding(top = 12.dp)) {
                Box(
                    Modifier
                        .padding(top = 6.dp)
                        .size(8.dp)
                        .background(
                            when {
                                line.permission == PrivacyReport.INTERNET && !line.requested -> c.primary
                                line.kind == PrivacyReport.Kind.UNKNOWN || line.kind == PrivacyReport.Kind.NETWORK -> c.error
                                else -> c.outline
                            },
                            CircleShape,
                        ),
                )
                Column(Modifier.padding(start = 12.dp)) {
                    Text(line.title, style = MaterialTheme.typography.bodyLarge)
                    Text(line.why, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                }
            }
        }
        if (lines.size > 3) {
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.padding(top = 4.dp)) {
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
                Text(if (expanded) "Show less" else "Show all ${lines.size}", modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

@Composable
fun BackupCard(onExport: () -> Unit, onImport: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(CardPadding.fillMaxWidth()) {
        CardHeader(Icons.Outlined.SettingsBackupRestore, c.secondaryContainer, c.onSecondaryContainer, "Export or import settings")
        Supporting(
            "Saves every setting to a file you choose, such as Downloads. Your photos are not in it, and the file stays on this phone unless you move it.",
            Modifier.padding(top = 10.dp),
        )
        Actions {
            Button(onClick = onExport) {
                Icon(Icons.Outlined.FileUpload, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Text("Export", modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
            }
            OutlinedButton(onClick = onImport) {
                Icon(Icons.Outlined.FileDownload, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Text("Import", modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
            }
        }
    }
}

@Composable
fun ResetAllCard(changed: Int, onReset: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(CardPadding.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconBadge(Icons.Outlined.RestartAlt, c.errorContainer, c.onErrorContainer)
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text("Reset all settings", style = MaterialTheme.typography.titleMedium)
            Supporting(if (changed == 0) "Everything is as the app came." else "$changed changed from how the app came.")
        }
        TextButton(onClick = onReset, enabled = changed > 0, colors = ButtonDefaults.textButtonColors(contentColor = c.error)) {
            Text("Reset")
        }
    }
}

@Composable
private fun AboutLine(icon: ImageVector, title: String, text: String) {
    Row(Modifier.padding(top = 16.dp)) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Column(Modifier.padding(start = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Supporting(text)
        }
    }
}

@Composable
fun AboutCard(facts: PackageFacts) {
    val c = MaterialTheme.colorScheme
    Column(CardPadding.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(64.dp).background(c.primaryContainer, RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, tint = c.onPrimaryContainer, modifier = Modifier.size(64.dp))
            }
            Column(Modifier.padding(start = 16.dp)) {
                Text("Photos", style = MaterialTheme.typography.headlineSmall)
                Supporting("Version ${facts.versionName} (${facts.versionCode})")
            }
        }
        AboutLine(Icons.AutoMirrored.Outlined.Label, "Working name", "\"Photos\" is a working name. The final name is chosen before the store release.")
        AboutLine(
            Icons.Outlined.Gavel, "Licence",
            "PolyForm Strict 1.0.0. Free for personal and other noncommercial use. Sharing copies and making changed versions are not allowed.",
        )
        AboutLine(Icons.Outlined.Copyright, "Copyright", "Copyright (c) 2026 Priyanshu Garg")
        AboutLine(Icons.Outlined.WifiOff, "Offline", "No links, no update checks, no account. Everything here works without a connection.")
    }
}
