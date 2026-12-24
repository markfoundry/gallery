package com.markfoundry.gallery.ui.vault

// PLACEHOLDER UI. Plain screens that exercise the vault engine on a device. The designed screens
// (DESIGN 5.28 to 5.33) replace this file; nothing outside ui/vault depends on it.

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.markfoundry.gallery.R
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import com.markfoundry.gallery.vault.AutoLock
import com.markfoundry.gallery.vault.BiometricStart
import com.markfoundry.gallery.vault.ExportInfo
import com.markfoundry.gallery.vault.ExportSecret
import com.markfoundry.gallery.vault.ImportCandidate
import com.markfoundry.gallery.vault.PassphraseRules
import com.markfoundry.gallery.vault.RecoveryCode
import com.markfoundry.gallery.vault.SetupDraft
import com.markfoundry.gallery.vault.SetupStart
import com.markfoundry.gallery.vault.Vault
import com.markfoundry.gallery.vault.VaultConfig
import com.markfoundry.gallery.vault.VaultController
import com.markfoundry.gallery.vault.VaultController.Task
import com.markfoundry.gallery.vault.VaultItem
import com.markfoundry.gallery.vault.VaultState
import com.markfoundry.gallery.vault.VaultStore
import com.markfoundry.gallery.vault.android.BiometricOutcome
import com.markfoundry.gallery.vault.android.MediaStoreImportSource
import com.markfoundry.gallery.vault.android.MediaStoreWriter
import com.markfoundry.gallery.vault.android.VaultDataSource
import com.markfoundry.gallery.vault.android.VaultHolder
import com.markfoundry.gallery.vault.android.VaultImages
import com.markfoundry.gallery.vault.android.VaultSpace
import com.markfoundry.gallery.vault.android.rememberVaultTrasher
import com.markfoundry.gallery.vault.android.showVaultBiometricPrompt
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Gap = 16.dp
private val TileSize = 104.dp

// ---- Setup, unlock, new PIN ----

@Composable
internal fun PlainSetup(c: VaultController, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf<SetupDraft?>(null) }
    var lastFour by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val d = draft
    PlainPage(if (d == null) "A locked place for photos" else "Save your recovery code", onClose) {
        if (d == null) {
            Text("Photos you move here are encrypted on this phone and leave your library. Opening the Vault needs your PIN or fingerprint.")
            Warning(null, VaultCopy.uninstallWarning(stringResource(R.string.app_name)))
            PinField("Choose a 6-digit PIN", pin) { pin = it; error = null }
            Text(VaultCopy.SEPARATE_PIN, style = MaterialTheme.typography.bodySmall)
            PinField("Enter the PIN again", confirm) { confirm = it; error = null }
            Button(
                enabled = pin.length == 6 && confirm.length == 6,
                onClick = {
                    scope.launch {
                        when (val r = c.beginSetup(pin, confirm)) {
                            is SetupStart.Ready -> draft = r.draft
                            is SetupStart.Refused -> error = VaultCopy.pinProblem(r.problem)
                            SetupStart.Mismatch -> {
                                error = "The PINs did not match. Try again."
                                confirm = ""
                            }
                        }
                    }
                },
            ) { Text("Next") }
        } else {
            Text(VaultCopy.RECOVERY_INTRO)
            RecoveryCodeCard(d.recoveryCode)
            val wrong = lastFour.length == 4 && !d.recoveryCode.matchesLastFour(lastFour)
            OutlinedTextField(
                value = lastFour,
                onValueChange = { lastFour = RecoveryCode.normalize(it).take(4) },
                label = { Text("Type the last 4 characters to confirm you saved it") },
                singleLine = true,
                isError = wrong,
                supportingText = { if (wrong) Text(VaultCopy.LAST_FOUR_MISMATCH) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(enabled = d.recoveryCode.matchesLastFour(lastFour), onClick = { scope.launch { c.finishSetup(d, lastFour) } }) { Text("Create Vault") }
        }
        error?.let { ErrorText(it) }
    }
}

@Composable
internal fun PlainUnlock(c: VaultController, s: VaultState.Locked, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val activity = LocalActivity.current
    var pin by remember { mutableStateOf("") }
    var code by remember { mutableStateOf(TextFieldValue()) }
    var useCode by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var waitMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(s) {
        while (true) {
            waitMs = c.vault.waitMs()
            if (waitMs <= 0) break
            delay(1_000)
        }
    }
    val biometric = {
        when (val b = c.vault.biometricStart()) {
            is BiometricStart.Prompt -> if (activity != null) {
                showVaultBiometricPrompt(activity, b.cipher, "Open Vault", "Use PIN") { out ->
                    when (out) {
                        is BiometricOutcome.Success -> scope.launch {
                            message = VaultCopy.unlockMessage(withContext(Dispatchers.Default) { c.vault.unlockWithBiometric(out.cipher) })
                        }
                        is BiometricOutcome.Error -> message = out.message
                        BiometricOutcome.UsePin -> Unit
                    }
                }
            }
            BiometricStart.Invalidated -> message = VaultCopy.BIOMETRIC_CHANGED
            else -> Unit
        }
    }
    LaunchedEffect(Unit) { if (s.biometricOn) biometric() }
    PlainPage("Vault is locked", onClose) {
        if (s.biometricInvalidated) Text(VaultCopy.BIOMETRIC_CHANGED)
        if (!useCode) {
            PinField("Enter your 6-digit PIN", pin, enabled = waitMs == 0L) { pin = it }
            Button(
                enabled = pin.length == 6 && waitMs == 0L,
                onClick = {
                    scope.launch {
                        val r = c.unlockWithPin(pin)
                        pin = ""
                        message = VaultCopy.unlockMessage(r)
                        waitMs = c.vault.waitMs()
                    }
                },
            ) { Text("Unlock") }
            if (s.biometricOn) OutlinedButton(onClick = { biometric() }) { Text("Use fingerprint") }
            TextButton(onClick = { useCode = true; message = null }) { Text("Use recovery code") }
        } else {
            OutlinedTextField(
                value = code,
                onValueChange = { v -> RecoveryCode.formatPartial(v.text).let { code = TextFieldValue(it, TextRange(it.length)) } },
                label = { Text("Recovery code") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(enabled = waitMs == 0L, onClick = { scope.launch { message = VaultCopy.unlockMessage(c.unlockWithRecoveryCode(code.text)) } }) { Text("Open with recovery code") }
            TextButton(onClick = { useCode = false; message = null }) { Text("Use PIN") }
        }
        if (waitMs > 0) Text(VaultCopy.waitText(waitMs), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        message?.let { ErrorText(it) }
    }
}

@Composable
internal fun PlainNewPin(c: VaultController) {
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    PlainPage("Choose a new PIN", onClose = null) {
        Text("You opened the Vault with the recovery code. Choose a new PIN to continue.")
        PinField("New 6-digit PIN", pin) { pin = it }
        PinField("Enter the PIN again", confirm) { confirm = it }
        Button(enabled = pin.length == 6 && confirm.length == 6, onClick = { scope.launch { error = pinChangeMessage(c.changePin(null, pin, confirm)) } }) { Text("Save PIN") }
        error?.let { ErrorText(it) }
    }
}

private fun pinChangeMessage(r: Vault.PinChange): String? = when (r) {
    Vault.PinChange.Changed -> null
    is Vault.PinChange.Refused -> VaultCopy.pinProblem(r.problem)
    Vault.PinChange.Mismatch -> "The PINs did not match. Try again."
    is Vault.PinChange.Denied -> VaultCopy.unlockMessage(r.reason)
}

// ---- Open vault ----

private enum class Page { GRID, PICK, EXPORT, SETTINGS }

@Composable
internal fun PlainHome(c: VaultController, s: VaultState.Open, library: List<MediaItem>, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val items by s.store.items.collectAsStateWithLifecycle()
    val task by c.task.collectAsStateWithLifecycle()
    val config by c.config.collectAsStateWithLifecycle()
    var page by remember { mutableStateOf(Page.GRID) }
    var viewing by remember { mutableStateOf<VaultItem?>(null) }
    val source = remember { MediaStoreImportSource(context) }
    val space = remember { VaultSpace(context) }
    val writer = remember { MediaStoreWriter(context) }
    val trasher = rememberVaultTrasher()
    val pending = remember(items, task) { c.vault.pendingImport() }
    if (page != Page.GRID || viewing != null) BackHandler { if (viewing != null) viewing = null else page = Page.GRID }

    val t = task
    val shown = viewing
    when {
        t !is Task.Idle -> PlainTask(c, t, onDone = { c.dismissResult(); page = Page.GRID })
        shown != null -> PlainViewer(
            s.store, shown,
            onBack = { viewing = null },
            onMoveOut = { c.moveOut(listOf(shown), writer); viewing = null },
            onDelete = {
                scope.launch(Dispatchers.IO) { s.store.remove(listOf(shown.uuid)) }
                viewing = null
            },
        )
        page == Page.PICK -> PlainPicker(library, onBack = { page = Page.GRID }) { picked ->
            c.import(picked.map(ImportCandidate::from), source, trasher, space)
        }
        page == Page.EXPORT -> PlainExport(c, items, config, onBack = { page = Page.GRID })
        page == Page.SETTINGS -> PlainSettings(c, onBack = { page = Page.GRID })
        else -> Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.padding(horizontal = Gap, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Vault", style = MaterialTheme.typography.headlineSmall)
                    Text(VaultCopy.countAndSize(items.size, items.sumOf { it.sizeBytes }), style = MaterialTheme.typography.bodyMedium)
                }
                IconButton(onClick = c::lock) { Icon(Icons.Outlined.Lock, contentDescription = "Lock now") }
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "Close") }
            }
            Row(Modifier.padding(horizontal = Gap), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { page = Page.PICK }) { Text("Add") }
                OutlinedButton(onClick = { page = Page.EXPORT }) { Text("Export") }
                OutlinedButton(onClick = { page = Page.SETTINGS }) { Text("Settings") }
            }
            Column(Modifier.padding(Gap), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                pending?.let { p ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(Gap)) {
                            Text("Finish adding ${p.toCopy + p.toTrash} items?")
                            Row {
                                TextButton(onClick = { c.resumeImport(source, trasher, space) }) { Text("Resume") }
                                TextButton(onClick = { scope.launch { c.abandonImport(source, trasher, space) } }) { Text("Leave them") }
                            }
                        }
                    }
                }
                if (config.exportReminderDue(items)) {
                    Warning(null, "Not exported yet. If ${stringResource(R.string.app_name)} is uninstalled, these are gone.")
                    TextButton(onClick = { page = Page.EXPORT }) { Text("Export now") }
                }
            }
            if (items.isEmpty()) {
                Column(Modifier.padding(Gap), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Lock, contentDescription = null)
                    Text("Nothing in the Vault yet", style = MaterialTheme.typography.titleMedium)
                    Text("Add photos and videos to lock them away from your library and other apps.")
                    Button(onClick = { page = Page.PICK }) { Text("Add photos") }
                }
            } else {
                LazyVerticalGrid(GridCells.Adaptive(TileSize), Modifier.fillMaxSize()) {
                    items(items, key = { it.uuid }) { item -> VaultTile(s.store, item) { viewing = item } }
                }
            }
        }
    }
}

@Composable
private fun VaultTile(store: VaultStore, item: VaultItem, onClick: () -> Unit) {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { TileSize.roundToPx() }
    val request = remember(store.sessionId, item.uuid) { VaultImages.request(context, store, item, px) }
    var broken by remember { mutableStateOf(!item.hasThumb) }
    Box(
        Modifier
            .aspectRatio(1f)
            .padding(2.dp)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .semantics { contentDescription = VaultCopy.tileLabel(item.isVideo, item.takenMs) },
    ) {
        if (broken) {
            Icon(Icons.Outlined.BrokenImage, contentDescription = null, modifier = Modifier.align(Alignment.Center))
        } else {
            AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), onError = { broken = true })
        }
        if (item.isVideo) Icon(Icons.Filled.PlayCircle, contentDescription = null, tint = Color.White, modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp))
    }
}

@Composable
private fun PlainViewer(store: VaultStore, item: VaultItem, onBack: () -> Unit, onMoveOut: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    var confirmDelete by remember { mutableStateOf(false) }
    var damaged by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = Color.White) }
            Text(item.name, color = Color.White, modifier = Modifier.weight(1f), maxLines = 1)
            TextButton(onClick = onMoveOut) { Text("Move out") }
            TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                damaged -> Text(VaultCopy.DAMAGED_ITEM, color = Color.White, modifier = Modifier.align(Alignment.Center).padding(Gap))
                item.isVideo -> VaultVideo(item)
                else -> AsyncImage(
                    model = remember(item.uuid) { VaultImages.request(context, store, item, 2048, full = true) },
                    contentDescription = item.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                    onError = { damaged = true },
                )
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(VaultCopy.deleteTitle(1)) },
            text = { Text(VaultCopy.DELETE_BODY) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Delete permanently", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VaultVideo(item: VaultItem) {
    val context = LocalContext.current
    val player = remember(item.uuid) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(ProgressiveMediaSource.Factory(VaultDataSource.Factory { VaultHolder.get(context).store }))
            .build()
            .apply {
                setMediaItem(androidx.media3.common.MediaItem.fromUri(VaultDataSource.uriFor(item.uuid)))
                prepare()
                playWhenReady = true
            }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(factory = { PlayerView(it).apply { this.player = player } }, modifier = Modifier.fillMaxSize())
}

@Composable
private fun PlainPicker(library: List<MediaItem>, onBack: () -> Unit, onAdd: (List<MediaItem>) -> Unit) {
    var picked by remember { mutableStateOf(setOf<Long>()) }
    val px = with(LocalDensity.current) { TileSize.roundToPx() }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Outlined.Close, contentDescription = "Close") }
            Text("Add to Vault", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Button(enabled = picked.isNotEmpty(), onClick = { onAdd(library.filter { it.id in picked }) }) { Text("Add ${picked.size}") }
        }
        LazyVerticalGrid(GridCells.Adaptive(TileSize), Modifier.fillMaxSize()) {
            items(library, key = { it.id }) { m ->
                val on = m.id in picked
                Box(Modifier.aspectRatio(1f).padding(2.dp).toggleable(on) { picked = if (it) picked + m.id else picked - m.id }) {
                    AsyncImage(model = MediaThumb(m.uri, px), contentDescription = m.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    if (on) Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp))
                }
            }
        }
    }
}

@Composable
private fun PlainTask(c: VaultController, t: Task, onDone: () -> Unit) {
    BackHandler { if (c.isBusy) c.stop() else onDone() }
    val title = when (t) {
        is Task.Importing, is Task.Imported -> "Add to Vault"
        is Task.Exporting, is Task.Exported -> "Export Vault"
        is Task.ReadingFile, is Task.FileImported -> "Import an export file"
        is Task.MovingOut, is Task.MovedOut -> "Move out of Vault"
        Task.Idle -> ""
    }
    PlainPage(title, onClose = null) {
        when (t) {
            is Task.Importing -> {
                val p = t.progress
                if (p != null) {
                    Text("Moving ${p.total} items")
                    LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
                    Text("${(p.fraction * 100).toInt()}%   ${p.processed} of ${p.total}", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    p.currentName?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Text("Copied and encrypted: ${p.copied}")
                    Text("Checked against original: ${p.verified}")
                    Text("Originals moved to Trash: ${p.trashed}")
                }
                Text("Keep the app open. You can stop safely at any point.")
                OutlinedButton(onClick = c::stop) { Text("Stop") }
            }
            is Task.Imported -> {
                VaultCopy.importSummary(t.result).forEach { Text(it) }
                Button(onClick = onDone) { Text("Done") }
            }
            is Task.Exporting -> Progress("Writing", t.bytesDone, t.bytesTotal, c)
            is Task.Exported -> {
                Text(VaultCopy.exportMessage(t.outcome))
                Button(onClick = onDone) { Text("Done") }
            }
            is Task.ReadingFile -> Progress("Reading", t.bytesDone, t.bytesTotal, c)
            is Task.FileImported -> {
                Text(VaultCopy.fileImportMessage(t.result))
                Button(onClick = onDone) { Text("Done") }
            }
            is Task.MovingOut -> Progress("Moving out", t.done.toLong(), t.total.toLong(), c)
            is Task.MovedOut -> {
                Text(VaultCopy.moveOutMessage(t.result))
                Button(onClick = onDone) { Text("Done") }
            }
            Task.Idle -> Unit
        }
    }
}

@Composable
private fun Progress(verb: String, done: Long, total: Long, c: VaultController) {
    val f = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    Text("$verb ${(f * 100).toInt()}%", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
    OutlinedButton(onClick = c::stop) { Text("Stop") }
}

@Composable
private fun PlainExport(c: VaultController, items: List<VaultItem>, config: VaultConfig, onBack: () -> Unit) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    var phrase by remember { mutableStateOf("") }
    var importUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var info by remember { mutableStateOf<ExportInfo?>(null) }
    var secretText by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        c.vault.releaseAutoLock()
        if (uri != null) {
            c.export(
                open = { resolver.openOutputStream(uri, "wt") ?: throw IOException("cannot write") },
                reopen = { resolver.openInputStream(uri) ?: throw IOException("cannot read") },
                phrase = phrase.takeIf { it.isNotEmpty() }?.toCharArray(),
                onFailed = { runCatching { DocumentsContract.deleteDocument(resolver, uri) } },
            )
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        c.vault.releaseAutoLock()
        if (uri != null) {
            importUri = uri
            info = c.vault.exportInfo { resolver.openInputStream(uri) ?: throw IOException("cannot read") }
            error = if (info == null) VaultCopy.DAMAGED_FILE else null
        }
    }
    val phraseOk = phrase.isEmpty() || PassphraseRules.isAcceptable(phrase.toCharArray())
    PlainPage("Export Vault", onBack) {
        Warning("The Vault lives only inside this app", VaultCopy.exportWarning(stringResource(R.string.app_name)))
        Text("Export file", style = MaterialTheme.typography.titleMedium)
        Text("One encrypted file with all ${VaultCopy.countAndSize(items.size, items.sumOf { it.sizeBytes })}. It opens only with your recovery code, or with the passphrase below if you set one.")
        Text(
            "Last export: " + if (config.lastExportMs == 0L) "never" else "${VaultCopy.date(config.lastExportMs)}, ${config.lastExportItems} items",
            color = if (config.lastExportMs == 0L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        OutlinedTextField(
            value = phrase,
            onValueChange = { phrase = it },
            label = { Text("Passphrase (optional, ${PassphraseRules.MIN_LENGTH}+ characters, not only digits)") },
            singleLine = true,
            isError = !phraseOk,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(enabled = phraseOk, onClick = { c.vault.holdAutoLock(); create.launch("photos-vault-${LocalDate.now()}.pvault") }) { Text("Choose where to save") }
        TextButton(onClick = { c.vault.holdAutoLock(); open.launch(arrayOf("*/*")) }) { Text("Import an export file") }
        info?.let { i ->
            Text("Export file with ${VaultCopy.countAndSize(i.items, i.bytes)}")
            OutlinedTextField(
                value = secretText,
                onValueChange = { secretText = it },
                label = { Text(if (i.hasPassphrase) "Recovery code or passphrase" else "Recovery code of the Vault that made it") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = {
                val parsed = RecoveryCode.parse(secretText)
                val secret = when {
                    parsed is RecoveryCode.Parsed.Ok -> ExportSecret.Recovery(parsed.code)
                    i.hasPassphrase -> ExportSecret.Passphrase(secretText.toCharArray())
                    else -> null
                }
                val uri = importUri
                if (secret == null || uri == null) {
                    error = "That code has a typo. Check each group of 4."
                } else {
                    c.importFile({ resolver.openInputStream(uri) ?: throw IOException("cannot read") }, secret)
                }
            }) { Text("Import") }
        }
        error?.let { ErrorText(it) }
    }
}

@Composable
private fun PlainSettings(c: VaultController, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val activity = LocalActivity.current
    val config by c.config.collectAsStateWithLifecycle()
    var current by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var newCode by remember { mutableStateOf<RecoveryCode?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var bioOn by remember { mutableStateOf(c.vault.biometricOn) }
    PlainPage("Vault settings", onBack) {
        Text("Changing the PIN, making a new recovery code and deleting the Vault need your current PIN.", style = MaterialTheme.typography.bodySmall)
        PinField("Current PIN", current) { current = it }
        Text("Change PIN", style = MaterialTheme.typography.titleMedium)
        PinField("New 6-digit PIN", pin) { pin = it }
        PinField("Enter the PIN again", confirm) { confirm = it }
        Button(enabled = current.length == 6 && pin.length == 6 && confirm.length == 6, onClick = {
            scope.launch {
                message = pinChangeMessage(c.changePin(current, pin, confirm)) ?: "PIN changed"
                current = ""
                pin = ""
                confirm = ""
            }
        }) { Text("Save PIN") }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Unlock with fingerprint or face", Modifier.weight(1f))
            Switch(checked = bioOn, onCheckedChange = { on ->
                if (!on) {
                    c.vault.disableBiometric()
                    bioOn = false
                } else {
                    val cipher = c.vault.biometricEnrollCipher()
                    if (cipher == null || activity == null) {
                        message = "Add a fingerprint in the phone's settings first."
                    } else {
                        showVaultBiometricPrompt(activity, cipher, "Turn on fingerprint unlock", "Cancel") { out ->
                            if (out is BiometricOutcome.Success) {
                                c.vault.enableBiometric(out.cipher)
                                bioOn = true
                            }
                        }
                    }
                }
            })
        }

        Text("Lock after leaving the app", style = MaterialTheme.typography.titleMedium)
        for (sec in AutoLock.CHOICES_SEC) {
            Choice(VaultCopy.lockLabel(sec), config.lockAfterSec == sec) { c.vault.updateConfig { it.copy(lockAfterSec = sec) } }
        }

        Text("Delete the Vault after wrong PINs", style = MaterialTheme.typography.titleMedium)
        Text("Off unless you turn it on. When on, that many wrong PINs in a row delete the Vault for good.", style = MaterialTheme.typography.bodySmall)
        for (n in VaultConfig.WIPE_CHOICES) {
            Choice(n?.let { "After $it wrong PINs" } ?: "Off", config.wipeAfterFailures == n) { c.vault.updateConfig { it.copy(wipeAfterFailures = n) } }
        }

        Text("Recovery code", style = MaterialTheme.typography.titleMedium)
        Text("Lost it? Make a new one. The old code stops opening this Vault; export files made before still open with the old code.", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(enabled = current.length == 6, onClick = {
            scope.launch {
                when (val r = c.newRecoveryCode(current)) {
                    is Vault.PinGated.Done -> newCode = r.value
                    is Vault.PinGated.Denied -> message = VaultCopy.unlockMessage(r.reason)
                }
                current = ""
            }
        }) { Text("Make a new recovery code") }
        newCode?.let {
            RecoveryCodeCard(it)
            Text("Save it now. It is not shown again.")
        }

        Text("Delete Vault", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
        Warning(null, VaultCopy.uninstallWarning(stringResource(R.string.app_name)))
        OutlinedButton(enabled = current.length == 6, onClick = { confirmDelete = true }) { Text("Delete Vault", color = MaterialTheme.colorScheme.error) }
        message?.let { Text(it) }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete the Vault?") },
            text = { Text("Every item in the Vault is deleted for good. They are not in Trash. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        val r = c.deleteVault(current)
                        current = ""
                        if (r is Vault.PinGated.Denied) message = VaultCopy.unlockMessage(r.reason)
                    }
                }) { Text("Delete permanently", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

// ---- Small parts ----

@Composable
private fun PlainPage(title: String, onClose: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(Gap),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            if (onClose != null) IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "Close") }
        }
        content()
    }
}

@Composable
private fun PinField(label: String, value: String, enabled: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.filter(Char::isDigit).take(6)) },
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun RecoveryCodeCard(code: RecoveryCode) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        SelectionContainer {
            Text(
                code.groups.chunked(4).joinToString("\n") { it.joinToString("-") },
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(Gap).semantics { contentDescription = code.forSpeech().joinToString(". ") },
            )
        }
    }
    FilledTonalButton(onClick = { copySensitive(context, code.text) }) { Text("Copy") }
}

/** The clipboard entry is marked sensitive, so the system hides it from the clipboard preview. */
private fun copySensitive(context: Context, text: String) {
    val clip = ClipData.newPlainText("Recovery code", text)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    Toast.makeText(context, VaultCopy.COPIED, Toast.LENGTH_SHORT).show()
}

@Composable
private fun Warning(title: String?, body: String) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.padding(Gap), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Outlined.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Column {
                title?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer) }
                Text(body, color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}

@Composable
private fun ErrorText(text: String) = Text(text, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })

@Composable
private fun Choice(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, onClick = onSelect), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Text(label, Modifier.padding(start = 8.dp))
    }
}
