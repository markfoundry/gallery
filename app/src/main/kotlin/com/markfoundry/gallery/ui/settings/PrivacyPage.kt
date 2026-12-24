package com.markfoundry.gallery.ui.settings

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.ManageStatus
import com.markfoundry.gallery.ml.PeoplePrefs
import com.markfoundry.gallery.settings.PrivacyReport
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.people.PeopleText
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What Android says about this install: version and the permissions it requested (the merged manifest). */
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

/**
 * The statement card (design 5.44): no internet permission, read from the installed app, with the button that opens
 * the system App info page so it can be checked. If a build ever requests the internet, the card says so instead.
 */
@Composable
fun NoInternetCard(requested: List<String>, onAppInfo: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val offline = PrivacyReport.offline(requested)
    Surface(
        shape = GalleryShape.l,
        color = if (offline) c.tertiaryContainer else c.errorContainer,
        contentColor = if (offline) c.onTertiaryContainer else c.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(Spacing.cardPadding), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Icon(if (offline) Icons.Outlined.WifiOff else Icons.Outlined.Wifi, contentDescription = null, modifier = Modifier.size(Spacing.icon))
            Column(Modifier.weight(1f)) {
                Text(
                    if (offline) "No internet permission" else "This build has the internet permission",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    if (offline) "Photos cannot open a network connection. You can check:" else "It could connect to the internet. Check where this build came from.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = Spacing.xs),
                )
                OutlinedButton(onClick = onAppInfo, modifier = Modifier.padding(top = Spacing.s)) { Text("App info > Permissions") }
            }
        }
    }
}

/**
 * Every permission the installed app requested, grouped in plain words with its live state and reason; each row
 * opens the system page where it can be changed. Read again when the app comes back from system settings.
 */
@Composable
fun PermissionRows(ctx: PageContext, flash: Boolean) {
    val context = LocalContext.current
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose {}
    }
    val requested = ctx.facts.requested
    val rows = remember(requested) { PrivacyReport.rows(requested) }
    val granted = remember(requested, resumes, ctx.access, ctx.manage) {
        requested.filter { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }.toSet()
    }
    val facts = PrivacyReport.Facts(
        photoAccess = ctx.access.name,
        granted = granted,
        canManageMedia = when (ctx.manage) {
            ManageStatus.UNSUPPORTED -> null
            ManageStatus.ALLOWED -> true
            ManageStatus.NOT_ALLOWED -> false
        },
    )
    val own = rows.filterNot { it.other }
    val other = rows.filter { it.other }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        own.forEachIndexed { i, row -> PermissionRow(row, facts, segmentShape(i, own.size), flash && i == 0, ctx) }
        if (other.isNotEmpty()) {
            GroupLabel("Other")
            other.forEachIndexed { i, row -> PermissionRow(row, facts, segmentShape(i, other.size), false, ctx) }
        }
        for (line in PrivacyReport.notYet(requested)) {
            Text(
                line,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Spacing.xs, top = Spacing.xs),
            )
        }
    }
}

@Composable
private fun PermissionRow(row: PrivacyReport.Row, facts: PrivacyReport.Facts, shape: Shape, flash: Boolean, ctx: PageContext) {
    val motion = LocalMotion.current
    val state = PrivacyReport.state(row, facts)
    val opens: (() -> Unit)? = when {
        row.kind == PrivacyReport.Kind.MEDIA_MANAGEMENT && facts.canManageMedia == null -> null
        row.kind == PrivacyReport.Kind.MEDIA_MANAGEMENT -> ctx.actions.openManageMedia
        row.other -> null
        else -> ctx.actions.openAppInfo
    }
    RowSurface(shape, highlight = flash, onClick = opens, role = if (opens != null) Role.Button else null, onClickLabel = if (opens != null) "Open system settings" else null) {
        RowContent(row.title, row.why) {
            if (state != null) RollingText(state, MaterialTheme.typography.labelLarge, MaterialTheme.colorScheme.onSurfaceVariant)
            if (opens != null) Chevron()
        }
        // Granting all photos in system settings and coming back folds the buttons away.
        if (row.kind == PrivacyReport.Kind.PHOTOS) AnimatedVisibility(
            ctx.access == Access.PARTIAL,
            enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
            exit = shrinkVertically(motion.spatial()) + fadeOut(motion.effects()),
        ) {
            Row(
                Modifier.padding(start = Spacing.listItemHorizontal, end = Spacing.listItemHorizontal, bottom = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                FilledTonalButton(onClick = ctx.actions.requestPhotos) { Text("Select more") }
                OutlinedButton(onClick = ctx.actions.openAppInfo) { Text("Allow all") }
            }
        }
    }
}

/** What the app keeps on this phone, and how big it is. Read from the files, off the main thread. */
data class OnDevice(val faceBytes: Long, val peopleOn: Boolean, val vaultBytes: Long, val vaultSetUp: Boolean, val appBytes: Long)

/**
 * Sizes from the folders People and the Vault use (`noBackupFilesDir/people`, `noBackupFilesDir/vault`), read
 * without opening either: opening them has side effects. People's switch is its own consent file.
 */
fun readOnDevice(context: Context): OnDevice {
    fun size(f: File): Long = if (f.exists()) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L
    val people = File(context.noBackupFilesDir, "people")
    val prefsFile = File(people, "people.json")
    val vault = File(context.noBackupFilesDir, "vault")
    // albums3: virtual_albums.json holds the albums the user makes (ids and names of photos, nothing else).
    // dates4: date_overrides.json holds the dates set in Photos (ids, names, folders and sizes of photos, and the dates).
    val app = listOf("settings.json", "album_prefs.json", "virtual_albums.json", "recent_searches.json", DateOverrideStore.FILE_NAME)
        .map { File(context.filesDir, it) }
    return OnDevice(
        faceBytes = size(people) - (if (prefsFile.isFile) prefsFile.length() else 0L),
        peopleOn = PeoplePrefs.fromJson(prefsFile.takeIf { it.isFile }?.readText()).enabled,
        vaultBytes = size(vault),
        vaultSetUp = File(vault, "keys.json").isFile,
        appBytes = app.sumOf { if (it.isFile) it.length() else 0L },
    )
}

/** "On this phone only" (design 5.44): face data, the Vault, the app's own files, and that Android backs none up. */
@Composable
fun OnDeviceRows(ctx: PageContext, flash: Boolean) {
    val context = LocalContext.current
    val data by produceState<OnDevice?>(null, ctx.settings) { value = withContext(Dispatchers.IO) { readOnDevice(context) } }
    val d = data
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    val open = ctx.actions.openRoute
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        val face = when {
            d == null -> "..."
            d.faceBytes > 0 -> size(d.faceBytes)
            else -> "None"
        }
        // People's claim is exact (review 25 Dec, P1 11): only face vectors and names are encrypted.
        val faceWhy = if (d?.peopleOn == true) PeopleText.PRIVACY_AT_REST else "People is off. No face data is made"
        val vault = when {
            d == null -> "..."
            d.vaultSetUp -> size(d.vaultBytes)
            else -> "Not set up"
        }
        if (open != null) {
            NavRow("People face data", faceWhy, segmentShape(0, 3), onClick = { open("people") }, icon = Icons.Outlined.Face, trailingText = face, highlight = flash)
            NavRow("Vault", "Encrypted, in the app's own storage", segmentShape(1, 3), onClick = { open("vault") }, icon = Icons.Outlined.Lock, trailingText = vault)
        } else {
            InfoRow("People face data", faceWhy, face, Icons.Outlined.Face, segmentShape(0, 3), flash)
            InfoRow("Vault", "Encrypted, in the app's own storage", vault, Icons.Outlined.Lock, segmentShape(1, 3), false)
        }
        InfoRow(
            "Settings and album choices", "Settings, pinned and hidden albums, recent searches",
            d?.let { size(it.appBytes) } ?: "...", Icons.Outlined.Tune, segmentShape(2, 3), false,
        )
        Text(
            "Not backed up by Android. Uninstalling Photos removes all of it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Spacing.xs, top = Spacing.xs),
        )
    }
}

@Composable
private fun InfoRow(title: String, why: String, value: String, icon: androidx.compose.ui.graphics.vector.ImageVector, shape: Shape, flash: Boolean) {
    RowSurface(shape, highlight = flash) {
        RowContent(title, why, icon = icon) {
            RollingText(value, MaterialTheme.typography.labelLarge, MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "Clear recent searches": how many are kept, and a tap removes them (with Undo from the screen). */
@Composable
fun ClearSearchesRow(count: Int, shape: Shape, flash: Boolean, onClear: () -> Unit) {
    RowSurface(shape, highlight = flash, enabled = count > 0, onClick = onClear, role = Role.Button) {
        RowContent(
            "Clear recent searches",
            when (count) {
                0 -> "None kept"
                1 -> "1 search kept on this phone"
                else -> "$count searches kept on this phone"
            },
            enabled = count > 0,
        )
    }
}
