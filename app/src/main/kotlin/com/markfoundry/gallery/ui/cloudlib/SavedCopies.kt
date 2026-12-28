package com.markfoundry.gallery.ui.cloudlib

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.backup.BackupTargetIds
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.library.CachePolicy
import com.markfoundry.gallery.backup.cloud.library.CloudCaches
import com.markfoundry.gallery.backup.cloud.library.SealedStore
import java.io.File
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.settings.SegmentedChoice
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The words and numbers of "Saved copies" (docs/CLOUD_BACKUP.md 13.9): what the cloud library keeps on this phone of what was opened. */
object SavedCopiesText {
    const val TITLE = "Saved copies"
    const val NONE = "Nothing saved on this phone"
    const val LIMIT = "Keep at most"

    /**
     * How long they are kept ([CachePolicy]): 24 hours after the last open, 7 days for what was taken in the last week (photos and videos alike). Nothing
     * runs in the background, so one past its time goes the first time the app runs after that (a start, a visit, an open).
     */
    const val KEPT = "Kept encrypted for 24 hours after you last opened them (7 days for photos and videos taken in the last week), and removed the first time the app runs after that."

    /** "3 items, 1.2 MB saved on this phone"; [NONE] when nothing is. */
    fun summary(saved: SealedStore.Saved, locale: Locale = Locale.getDefault()): String =
        if (saved.items <= 0) NONE else "${saved.items} ${if (saved.items == 1) "item" else "items"}, ${SizeFormat.bytes(saved.bytes, locale)} saved on this phone"

    /**
     * A cap of [CachePolicy.CAP_CHOICES] as the owner chooses it, in the decimal units of every size the app shows: "2 GB" for a whole number of
     * gigabytes, else as any size is written ([SizeFormat]). Made from the engine's own choices, never written out here.
     */
    fun capLabel(bytes: Long, locale: Locale = Locale.getDefault()): String =
        if (bytes > 0 && bytes % GB == 0L) "${bytes / GB} GB" else SizeFormat.bytes(bytes, locale)

    fun capLabels(locale: Locale = Locale.getDefault()): List<String> = CachePolicy.CAP_CHOICES.map { capLabel(it, locale) }

    private const val GB = 1_000_000_000L
}

/** What "Saved copies" shows: the counts and the cap, read off the main thread. */
data class SavedCopiesNow(val saved: SealedStore.Saved, val capBytes: Long)

object SavedCopies {
    /** The counts of the destination set up now (its key and place: another key's copies, left by a Stop using cut short, are not counted) and the cap. Blocking. */
    fun now(context: Context): SavedCopiesNow {
        val app = context.applicationContext
        return SavedCopiesNow(counted(CloudCaches.mediaRoot(app), currentStamp(app), { CloudCaches.capBytes(app) }, CloudCaches.freeBytes(app)), CloudCaches.capBytes(app))
    }

    /** What the copies of [stamp] hold under [root]; nothing when there is no destination ([stamp] null). Blocking. */
    fun counted(root: File, stamp: String?, capBytes: () -> Long, freeBytes: () -> Long): SealedStore.Saved =
        if (stamp == null) SealedStore.Saved(0, 0) else SealedStore.of(root, stamp, capBytes, freeBytes).saved()

    /**
     * The stamp of the destination set up now, as its sessions name its copies ([CloudKeys.stamp] of its place); null when no key is saved or it cannot
     * be opened. The keys are wiped at once. Blocking.
     */
    private fun currentStamp(app: Context): String? {
        val config = CloudStores.config(app).flow.value
        val secrets = CloudStores.secrets(app).load() ?: return null
        return try {
            val keys = CloudKeys(secrets.master)
            try {
                keys.stamp(BackupTargetIds.cloud(config.host, config.bucket, config.prefix))
            } finally {
                keys.wipe()
            }
        } finally {
            secrets.master.fill(0)
            secrets.code.wipe()
        }
    }

    /**
     * "Clear saved copies" with no visit of the library (the Back up page): the saved list, the saved thumbnails and the copies of what was opened go,
     * as the library's own Clear does. Blocking: off the main thread.
     */
    fun clearAll(context: Context) {
        val parts = PhoneLibraryParts(context)
        parts.forgetSaved()
        parts.clearSavedCopies()
    }
}

/** The counts and the cap, read off the main thread again whenever [version] changes; null until read. */
@Composable
fun rememberSavedCopies(version: Any): SavedCopiesNow? {
    val context = LocalContext.current
    val now by produceState<SavedCopiesNow?>(null, version) { value = withContext(Dispatchers.IO) { SavedCopies.now(context.applicationContext) } }
    return now
}

/**
 * "Saved copies" (docs/CLOUD_BACKUP.md 13.9), from the Back up page and from the Cloud library's menu: what is saved on this phone, how long it is
 * kept, the cap (1, 2, 5 or 10 GB; a new one sweeps at once) and "Clear saved copies", which asks first in the caller's own words ([onClear]), and
 * is off with its reason ([clearOff]) while a restore reads the saved list. Every read and write is off the main thread.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedCopiesSheet(clearOff: String?, onClear: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    val now = rememberSavedCopies(version)
    val dot = LocalUiStyle.current.isDot
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.screenMargin)
                .padding(bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            if (dot) DotHeading(SavedCopiesText.TITLE) else Text(SavedCopiesText.TITLE, style = MaterialTheme.typography.titleLarge)
            Text(
                now?.let { SavedCopiesText.summary(it.saved, locale) } ?: "",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(SavedCopiesText.KEPT, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(dotCase(SavedCopiesText.LIMIT), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SegmentedChoice(
                labels = SavedCopiesText.capLabels(locale),
                selected = CachePolicy.CAP_CHOICES.indexOf(now?.capBytes ?: CachePolicy.DEFAULT_CAP),
                onSelect = { i ->
                    val cap = CachePolicy.CAP_CHOICES[i]
                    scope.launch {
                        // A smaller cap sweeps what is over it at once: the counts are read again after.
                        withContext(Dispatchers.IO) { CloudCaches.setCapBytes(context.applicationContext, cap) }
                        version++
                    }
                },
                enabled = now != null,
                description = SavedCopiesText.LIMIT,
            )
            FilledTonalButton(
                onClick = onClear,
                enabled = clearOff == null,
                modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget),
            ) { Text(dotCase(CloudLibraryText.CLEAR_SAVED)) }
            // The reason is read at full secondary contrast, as the menu's is.
            if (clearOff != null) Text(clearOff, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
