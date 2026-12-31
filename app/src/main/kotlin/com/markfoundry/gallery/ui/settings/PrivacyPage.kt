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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.ManageStatus
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.ml.ModelStore
import com.markfoundry.gallery.ml.PeoplePrefs
import com.markfoundry.gallery.settings.PrivacyReport
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.people.PeopleText
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.settings.Page
import com.markfoundry.gallery.ml.smart.SmartRuntime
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
 * The statement card (design 5.44): what the installed app can do on the network, read from its own permissions. With the
 * internet permission (every build that downloads models) the card says one line ([PrivacyReport.PROMISE]) and "Details" opens the
 * whole statement in a sheet: the honest sentence (connects to download model files you choose and, only if set up and allowed, to
 * back up to a bucket of the user's own, never sends an identifier), then the paragraph on share links. A build without it says it
 * cannot connect at all. Either way a button opens the system App info page so it can be checked.
 */
@Composable
fun InternetCard(requested: List<String>, onAppInfo: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val statement = PrivacyReport.statement(requested)
    // Dot: the statement is an outlined card with no fill.
    val dot = LocalUiStyle.current.isDot
    var details by remember { mutableStateOf(false) }
    Surface(
        shape = containerShape(GalleryShape.l),
        color = if (dot) Color.Transparent else c.tertiaryContainer,
        contentColor = if (dot) c.onSurface else c.onTertiaryContainer,
        modifier = Modifier.fillMaxWidth().then(if (dot) Modifier.dotOutlined() else Modifier),
    ) {
        Row(Modifier.padding(Spacing.cardPadding), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Icon(if (statement.connects) Icons.Outlined.CloudDownload else Icons.Outlined.WifiOff, contentDescription = null, modifier = Modifier.size(Spacing.icon))
            Column(Modifier.weight(1f)) {
                Text(statement.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Text(statement.promise, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = Spacing.xs))
                // Wraps to two rows at a large text size or on a narrow phone.
                FlowRow(Modifier.padding(top = Spacing.s), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    if (statement.connects) OutlinedButton(onClick = { details = true }) { Text(dotCase(DETAILS)) }
                    TextButton(onClick = onAppInfo, colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current)) {
                        Text(dotCase("App info > Permissions"))
                    }
                }
            }
        }
    }
    if (details) {
        DetailsSheet(statement.title, onDismiss = { details = false }) {
            Text(statement.body, style = MaterialTheme.typography.bodyMedium)
            statement.shareLinks?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

/** The label of every link that opens the whole text of a line in a sheet. */
internal const val DETAILS = "Details"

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
    val consent by remember(context) { ModelRuntime.get(context).consent.flow }.collectAsStateWithLifecycle()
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
        downloads = consent,
    )
    val own = rows.filterNot { it.other }
    val other = rows.filter { it.other }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        own.forEachIndexed { i, row -> PermissionRow(row, facts, segmentShape(i, own.size), flash && i == 0, ctx) }
        if (other.isNotEmpty()) {
            GroupLabel("Other")
            other.forEachIndexed { i, row -> PermissionRow(row, facts, segmentShape(i, other.size), false, ctx) }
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
    var details by remember { mutableStateOf(false) }
    RowSurface(shape, highlight = flash, onClick = opens, role = if (opens != null) Role.Button else null, onClickLabel = if (opens != null) "Open system settings" else null) {
        // A reason that is a list shows as one sentence; the whole reason is one tap away, under the same title.
        RowContent(row.title, row.line, below = if (row.brief != null) ({ DetailsLink { details = true } }) else null) {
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
                FilledTonalButton(onClick = ctx.actions.requestPhotos) { Text(dotCase("Select more")) }
                OutlinedButton(onClick = ctx.actions.openAppInfo) { Text(dotCase("Allow all")) }
            }
        }
    }
    if (details) {
        DetailsSheet(row.title, onDismiss = { details = false }) { Text(row.why + ".", style = MaterialTheme.typography.bodyMedium) }
    }
}

/** "Details" (or [label]) under a row's sentence, in the text column. */
@Composable
internal fun DetailsLink(label: String = DETAILS, onClick: () -> Unit) {
    TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 0.dp)) { Text(dotCase(label)) }
}

/** What the app keeps on this phone ([PrivacyReport.stored]), how big each group is, and People's and the Vault's state. */
data class OnDevice(
    val bytes: Map<PrivacyReport.StoreGroup, Long>,
    val peopleOn: Boolean,
    val vaultSetUp: Boolean,
    /** Smart search: the model files the user added, and the index made from them. */
    val smartModels: Long = 0,
    val smartIndex: Long = 0,
    /** Downloaded or added model files, by model title and size (every model of the catalogue that holds any bytes). */
    val models: List<Pair<String, Long>> = emptyList(),
)

/**
 * Sizes of everything in [PrivacyReport.stored], read without opening any store: opening People or the Vault has side
 * effects. People's switch is its own consent file, which is not counted as face data.
 */
fun readOnDevice(context: Context): OnDevice {
    fun size(f: File): Long = if (f.exists()) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L
    fun root(folder: PrivacyReport.Folder): File = when (folder) {
        PrivacyReport.Folder.FILES -> context.filesDir
        PrivacyReport.Folder.NO_BACKUP -> context.noBackupFilesDir
        PrivacyReport.Folder.DATABASES -> context.getDatabasePath("x").parentFile ?: context.filesDir
        PrivacyReport.Folder.CACHE -> context.cacheDir
        PrivacyReport.Folder.SHARED_PREFS -> File(context.dataDir, "shared_prefs")
        // Without shared storage the log is in files/logs (listed there too); the cache has no "logs", so this counts nothing twice.
        PrivacyReport.Folder.EXTERNAL_FILES -> context.getExternalFilesDir(null) ?: context.cacheDir
    }
    fun bytes(s: PrivacyReport.Stored): Long {
        val dir = root(s.folder)
        if (!s.path.endsWith("*")) {
            // A database has its journal and logs next to it, a JSON store its temp and moved-aside copies.
            val main = File(dir, s.path)
            return size(main) + PrivacyReport.companions(s.path).sumOf { size(File(dir, s.path + it)) }
        }
        val prefix = s.path.removeSuffix("*")
        return dir.listFiles().orEmpty().filter { it.name.startsWith(prefix) }.sumOf(::size)
    }
    val people = File(context.noBackupFilesDir, "people")
    val prefsFile = File(people, "people.json")
    val totals = PrivacyReport.stored.groupBy { it.group }.mapValues { (_, list) -> list.sumOf(::bytes) }.toMutableMap()
    totals[PrivacyReport.StoreGroup.PEOPLE] = (totals[PrivacyReport.StoreGroup.PEOPLE] ?: 0L) - (if (prefsFile.isFile) prefsFile.length() else 0L)
    fun path(p: String) = PrivacyReport.stored.firstOrNull { it.path == p }?.let(::bytes) ?: 0L
    return OnDevice(
        bytes = totals,
        peopleOn = PeoplePrefs.fromJson(prefsFile.takeIf { it.isFile }?.readText()).enabled,
        vaultSetUp = File(context.noBackupFilesDir, "vault/keys.json").isFile,
        smartModels = path(SmartRuntime.MODELS_DIR),
        smartIndex = path(SmartRuntime.INDEX_FILE),
        models = ModelStore(context.noBackupFilesDir).let { store -> ModelCatalog.all.map { it.title to store.bytesOnDisk(it) }.filter { it.second > 0 } },
    )
}

/**
 * What a group of [PrivacyReport.stored] holds, for its row. The groups with a long list say one sentence; the whole list is
 * behind "What is in it" ([storedItems]), so a row never runs over two screens.
 */
internal fun storedSummary(group: PrivacyReport.StoreGroup): String = when (group) {
    PrivacyReport.StoreGroup.INDEXES ->
        "Lists made on this phone so ${AppInfo.NAME} starts fast, finds duplicates and remembers its work, including what was backed up or freed up. " +
            "They hold, for example, names, sizes, dates, fingerprints, the places photos were taken, camera details and drive names, never the photos"
    PrivacyReport.StoreGroup.CHOICES ->
        "Your settings and what you set up, such as albums, tags and ratings, dates you set, recent searches, hidden memories, blurred folders, the photos you removed from Photos, drives and " +
            "backup folders, and where the cloud backup goes (never its keys)"
    PrivacyReport.StoreGroup.TEMPORARY ->
        "Copies and notes kept while a share, an edit, a conversion or a backup is under way, or so Undo can put a change back. " +
            "Most are removed when the work is done. Some stay longer, such as a shared copy until the next time you open the app once it is a day old, an original " +
            "kept for Undo until its change can be settled, or 30 days when the photo cannot be read, the cloud backup's notes for as long as it runs, and the " +
            "cloud library's saved copies of what you opened, still encrypted, until you next open the app a day (or a week) after you last opened them"
    else -> (storedItems(group).map { it.what } + listOfNotNull(PrivacyReport.groupNote(group))).joinToString(". ")
}

/** One sentence for the row of each long group; [storedSummary] is the first paragraph of its "What is in it" sheet. */
internal fun storedBrief(group: PrivacyReport.StoreGroup): String = when (group) {
    PrivacyReport.StoreGroup.INDEXES -> "Lists made on this phone so ${AppInfo.NAME} starts fast and remembers its work, never the photos"
    PrivacyReport.StoreGroup.CHOICES -> "Your settings and what you set up, such as albums, tags and backup folders"
    PrivacyReport.StoreGroup.TEMPORARY -> "Copies and notes kept while work is under way, or so Undo can put a change back"
    else -> storedSummary(group)
}

/** The titles of the three rows that open a "What is in it" sheet. */
internal const val LIBRARY_INDEX = "Library index"
internal const val SETTINGS_AND_CHOICES = "Settings and your choices"
internal const val TEMPORARY_COPIES = "Temporary copies"

/** The title of the "What is in it" sheet of [group]: it names what it lists. */
internal fun storedSheetTitle(group: PrivacyReport.StoreGroup): String = when (group) {
    PrivacyReport.StoreGroup.INDEXES -> "What is in the ${LIBRARY_INDEX.lowercase()}"
    PrivacyReport.StoreGroup.CHOICES -> "What is in your settings and choices"
    PrivacyReport.StoreGroup.TEMPORARY -> "What is in the ${TEMPORARY_COPIES.lowercase()}"
    else -> WHAT_IS_IN_IT
}

/** Every file or folder of [group], for the "What is in it" sheet. */
internal fun storedItems(group: PrivacyReport.StoreGroup): List<PrivacyReport.Stored> = PrivacyReport.stored.filter { it.group == group }

/**
 * "On this phone only" (design 5.44): face data, the Vault, the indexes, your choices and temporary copies, every one
 * from [PrivacyReport.stored], and that Android backs none of it up.
 */
@Composable
fun OnDeviceRows(ctx: PageContext, flash: Boolean) {
    val context = LocalContext.current
    val data by produceState<OnDevice?>(null, ctx.settings) { value = withContext(Dispatchers.IO) { readOnDevice(context) } }
    val d = data
    fun size(group: PrivacyReport.StoreGroup): String = d?.let { Formatter.formatShortFileSize(context, it.bytes[group] ?: 0L) } ?: LOADING
    val open = ctx.actions.openRoute
    val rows = 9
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        val faceBytes = d?.bytes?.get(PrivacyReport.StoreGroup.PEOPLE) ?: 0L
        val face = when {
            d == null -> LOADING
            faceBytes > 0 -> size(PrivacyReport.StoreGroup.PEOPLE)
            else -> "None"
        }
        // People's claim is exact (review 25 Dec, P1 11): only face vectors and names are encrypted.
        val faceWhy = if (d?.peopleOn == true) PeopleText.PRIVACY_AT_REST else "People is off. No face data is made"
        val vault = when {
            d == null -> LOADING
            d.vaultSetUp -> size(PrivacyReport.StoreGroup.VAULT)
            else -> "Not set up"
        }
        if (open != null) {
            NavRow("People face data", faceWhy, segmentShape(0, rows), onClick = { open("people") }, icon = Icons.Outlined.Face, trailingText = face, highlight = flash)
            NavRow("Vault", "Encrypted, in the app's own storage", segmentShape(1, rows), onClick = { open("vault") }, icon = Icons.Outlined.Lock, trailingText = vault)
        } else {
            InfoRow("People face data", faceWhy, face, Icons.Outlined.Face, segmentShape(0, rows), flash)
            InfoRow("Vault", "Encrypted, in the app's own storage", vault, Icons.Outlined.Lock, segmentShape(1, rows), false)
        }
        var details by remember { mutableStateOf<PrivacyReport.StoreGroup?>(null) }
        InfoRow(
            LIBRARY_INDEX, storedBrief(PrivacyReport.StoreGroup.INDEXES),
            size(PrivacyReport.StoreGroup.INDEXES), Icons.Outlined.Storage, segmentShape(2, rows), false,
            onDetails = { details = PrivacyReport.StoreGroup.INDEXES },
        )
        // Smart search (owner request 12-25): the model folder and the index, each with its size; a tap opens its page.
        val smartWhy = when {
            d == null -> LOADING
            d.smartModels + d.smartIndex == 0L -> "Not set up. Nothing is stored"
            else -> "Model files ${Formatter.formatShortFileSize(context, d.smartModels)}, index ${Formatter.formatShortFileSize(context, d.smartIndex)}. " +
                "Made and used on this phone; nothing is sent anywhere"
        }
        NavRow(
            "Smart search", smartWhy, segmentShape(3, rows), onClick = { ctx.actions.openPage(Page.SMART_SEARCH, null) },
            icon = Icons.Outlined.ImageSearch, trailingText = size(PrivacyReport.StoreGroup.SMART_SEARCH),
        )
        // Model downloads (owner decision 12-25): every model on this phone and its size; they can be deleted above.
        val modelsWhy = when {
            d == null -> LOADING
            d.models.isEmpty() -> "None downloaded. ${AppInfo.NAME} asks before it downloads one"
            else -> d.models.joinToString(", ") { (title, bytes) -> "$title ${Formatter.formatShortFileSize(context, bytes)}" }
        }
        // Not "Downloaded models": that is the name of the group of rows above, and one name should mean one thing on a page.
        InfoRow(
            "Model files", modelsWhy,
            d?.let { Formatter.formatShortFileSize(context, it.models.sumOf { m -> m.second }) } ?: LOADING, Icons.Outlined.CloudDownload, segmentShape(4, rows), false,
        )
        // Live Text (12-25): the words found in photos, kept as plain text in the app's own storage.
        val textWhy = when {
            d == null -> LOADING
            (d.bytes[PrivacyReport.StoreGroup.LIVE_TEXT] ?: 0L) == 0L -> "Nothing read yet. Nothing is stored"
            else -> "The words found in your photos, as plain text only ${AppInfo.NAME} can open. Made on this phone; nothing is sent anywhere"
        }
        NavRow(
            "Live Text", textWhy, segmentShape(5, rows), onClick = { ctx.actions.openPage(Page.LIVE_TEXT, null) },
            icon = Icons.Outlined.TextFields, trailingText = size(PrivacyReport.StoreGroup.LIVE_TEXT),
        )
        // The log file (12-29): what the app did, kept on this phone; the switch and the two buttons are under "Log file" below.
        val logWhy = when {
            d == null -> LOADING
            (d.bytes[PrivacyReport.StoreGroup.LOG] ?: 0L) == 0L -> "Nothing logged. Counts, ids and reasons only, never file or place names"
            else -> "What ${AppInfo.NAME} did, as counts, ids and reasons, never file or place names"
        }
        var logDetails by remember { mutableStateOf(false) }
        InfoRow(
            "Log file", logWhy, size(PrivacyReport.StoreGroup.LOG), Icons.Outlined.Description, segmentShape(6, rows), false,
            onDetails = { logDetails = true }, detailsLabel = DETAILS,
        )
        if (logDetails) {
            DetailsSheet("Log file", onDismiss = { logDetails = false }) { Text(LOG_DETAILS, style = MaterialTheme.typography.bodyMedium) }
        }
        InfoRow(
            SETTINGS_AND_CHOICES, storedBrief(PrivacyReport.StoreGroup.CHOICES),
            size(PrivacyReport.StoreGroup.CHOICES), Icons.Outlined.Tune, segmentShape(7, rows), false,
            onDetails = { details = PrivacyReport.StoreGroup.CHOICES },
        )
        InfoRow(
            TEMPORARY_COPIES, storedBrief(PrivacyReport.StoreGroup.TEMPORARY),
            size(PrivacyReport.StoreGroup.TEMPORARY), Icons.Outlined.ContentCopy, segmentShape(8, rows), false,
            onDetails = { details = PrivacyReport.StoreGroup.TEMPORARY },
        )
        Text(
            "Not backed up by Android. Uninstalling ${AppInfo.NAME} removes all of it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Spacing.xs, top = Spacing.xs),
        )
        details?.let { StoredSheet(it, onDismiss = { details = null }) }
    }
}

/** A row of "On this phone only": icon and size level with the title; [onDetails] adds "What is in it" under the sentence. */
@Composable
private fun InfoRow(
    title: String,
    why: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    shape: Shape,
    flash: Boolean,
    onDetails: (() -> Unit)? = null,
    detailsLabel: String = WHAT_IS_IN_IT,
) {
    RowSurface(shape, highlight = flash) {
        RowContent(title, why, icon = icon, alignTop = true, below = onDetails?.let { open -> { DetailsLink(detailsLabel, open) } }) {
            RollingText(value, MaterialTheme.typography.labelLarge, MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal const val WHAT_IS_IN_IT = "What is in it"

/** The trailing size and the sentence of a row before its files were read: nothing, so no placeholder flashes. */
private const val LOADING = ""

/** The whole description of the log file, behind the row's "Details". */
internal val LOG_DETAILS = "What ${AppInfo.NAME} did, as counts, ids and reasons, never file or place names, and no error messages in a release build. " +
    "A computer can read it over USB; other apps cannot."

/** The whole list of [group]: each file or folder the app keeps, in words, with its name under it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StoredSheet(group: PrivacyReport.StoreGroup, onDismiss: () -> Unit) {
    DetailsSheet(storedSheetTitle(group), onDismiss) {
        // The sentence the row shortens, then every file.
        if (storedBrief(group) != storedSummary(group)) Text(storedSummary(group) + ".", style = MaterialTheme.typography.bodyMedium)
        for (item in storedItems(group)) {
            Column {
                Text(item.what, style = MaterialTheme.typography.bodyMedium)
                Text(item.path, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        PrivacyReport.groupNote(group)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** A sheet for text a row or a card shortens: [title], then [content] in a column that scrolls, clear of the gesture bar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetailsSheet(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            content()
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
