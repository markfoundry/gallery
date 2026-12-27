package com.markfoundry.gallery.ui.vault

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.markfoundry.gallery.ui.components.dot.DotField
import com.markfoundry.gallery.ui.components.dot.DotPictograms
import com.markfoundry.gallery.ui.components.dot.PushedTitle
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.WellSize
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.tabular
import com.markfoundry.gallery.vault.AutoLock
import com.markfoundry.gallery.vault.Vault
import java.lang.ref.WeakReference

/**
 * Sizes the vault screens take from the design (5.28 to 5.33) that are not on the shared scales, built from the
 * spacing tokens so the screens hold no raw numbers.
 */
internal object VaultSizes {
    /** Keypad keys are 76 dp circles (6.4), never smaller than 56 on a short screen. */
    val keyMax: Dp = Spacing.touchTarget + Spacing.l + Spacing.xs
    val keyMin: Dp = Spacing.touchTarget + Spacing.s
    /** Keypad gaps: 14 dp between rows, 22 between columns (mockup). */
    val keyRowGap: Dp = Spacing.sm + Spacing.xs / 2
    val keyColumnGap: Dp = Spacing.l - Spacing.xs / 2
    /** PIN dots: 14 dp, 14 apart, a 2 dp ring while empty. */
    val dot: Dp = Spacing.sm + Spacing.xs / 2
    val dotGap: Dp = dot
    val dotRing: Dp = Spacing.xs / 2
    /** The wrong-PIN shake moves 8 dp each way; a setup step slides 24 dp. */
    val shake: Dp = Spacing.s
    val stepSlide: Dp = Spacing.l
    /** Primary buttons on vault pages are 56 dp high (6.4). */
    val button: Dp = Spacing.touchTarget + Spacing.s
    /** The import and export progress ring. */
    val ring: Dp = WellSize.LARGE.box + Spacing.xxl
    val ringStroke: Dp = Spacing.s
}

/** Keypad digits are 28 sp and never grow past 32 sp with large text (design 8). */
internal const val KEY_DIGIT_MAX_SP = 32f

/** What vault pages share for one visit: the message bar, and one-time notes passed from one page to the next. */
@Stable
internal class VaultSession {
    val snackbars = SnackbarHostState()

    /** Set when setup finished in this visit: the empty grid shows its one-time tip. */
    var justCreated by mutableStateOf(false)

    /** Setup asked for fingerprint unlock: the grid shows the prompt once the vault exists. */
    var enrollBiometric by mutableStateOf(false)

    /** A note for the next screen (for example after the vault was erased by wrong PINs). */
    var notice by mutableStateOf<String?>(null)

    /** How far above the navigation bar inset messages sit, so they clear the page's own bottom parts. */
    var snackbarLift by mutableStateOf(Spacing.m)

    /** The always-black viewer is open: messages take the Dot dark scheme there ([OnBlack]), or they would be black on black. */
    var overBlack by mutableStateOf(false)

    suspend fun say(message: String) {
        snackbars.currentSnackbarData?.dismiss()
        snackbars.showSnackbar(message)
    }
}

/** Messages sit 12 dp above a floating toolbar (design 6.6). */
internal val AboveToolbar: Dp = Spacing.barHeight + Spacing.barBottom + Spacing.sm

/** Messages sit above a 56 dp bottom button or the Add button. */
internal val AboveButton: Dp = VaultSizes.button + Spacing.m + Spacing.s

/**
 * The data-loss warning (design 5.28 and 5.33): an `errorContainer` card with the warning icon, never decorative.
 * The same words appear on setup, the grid reminder, Export and Delete Vault. Dot: an outlined card (no fill, which is
 * the look's rule for containers) with the one red in the icon.
 */
@Composable
internal fun WarningCard(body: String, modifier: Modifier = Modifier, title: String? = null) {
    val dot = LocalUiStyle.current.isDot
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = containerFill(scheme.errorContainer),
        contentColor = if (dot) scheme.onSurface else scheme.onErrorContainer,
        shape = containerShape(GalleryShape.l),
        modifier = modifier.fillMaxWidth().dotOutlined().semantics(mergeDescendants = true) {},
    ) {
        Row(Modifier.padding(Spacing.cardPadding), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Icon(Icons.Outlined.WarningAmber, contentDescription = "Warning", tint = if (dot) scheme.error else LocalContentColor.current, modifier = Modifier.size(Spacing.icon))
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                if (title != null) Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/**
 * The top row of a full-screen vault page: a close or back button at the start, an optional title, and optionally
 * the step counter ("1 of 3") at the end, which rolls when it changes.
 */
@Composable
internal fun VaultTopRow(nav: ToolbarAction?, modifier: Modifier = Modifier, counter: String? = null, motion: MotionTokens, title: String? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            // The app's own bar height (the Look's), so Back sits where it does on Settings and everywhere else.
            .heightIn(min = LocalLookTokens.current.topBarHeight)
            .padding(horizontal = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (nav != null) ToolbarIconButton(nav)
        Box(Modifier.weight(1f)) {
            if (title != null) {
                // Dot: a pushed screen's title in dot type (mono when it is long), as in every top bar.
                if (LocalUiStyle.current.isDot) {
                    PushedTitle(title, Modifier.padding(horizontal = Spacing.xs))
                } else {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = Spacing.xs).semantics { heading() },
                    )
                }
            }
        }
        if (counter != null) {
            AnimatedContent(counter, transitionSpec = { motion.rollUp() }, label = "stepCounter") { text ->
                Text(
                    text,
                    style = MaterialTheme.typography.labelLarge.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.sm),
                )
            }
        }
    }
}

/** The big headline block of a vault page: a 72 dp icon well, the title, and an optional sentence under it. */
@Composable
internal fun VaultHeadline(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    centered: Boolean = false,
    iconModifier: Modifier = Modifier,
) {
    val align = if (centered) Alignment.CenterHorizontally else Alignment.Start
    Column(modifier.fillMaxWidth(), horizontalAlignment = align) {
        // Dot: the lock (or other) pictogram in a dot field instead of the well (DESIGN-DOT 5, "Vault unlock").
        val pictogram = if (LocalUiStyle.current.isDot) DotPictograms.forIcon(icon.name) else null
        if (pictogram != null) {
            DotField(pictogram, iconModifier, cell = WellSize.MEDIUM.box / DotPictograms.SIZE)
        } else {
            IconWell(icon, size = WellSize.MEDIUM, modifier = iconModifier)
        }
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = if (centered) androidx.compose.ui.text.style.TextAlign.Center else null,
            modifier = Modifier.padding(top = Spacing.m).semantics { heading() },
        )
        if (body != null) {
            Text(
                body,
                style = if (centered) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = if (centered) androidx.compose.ui.text.style.TextAlign.Center else null,
                modifier = Modifier.padding(top = Spacing.s),
            )
        }
    }
}

/** A 56 dp full-width primary button (6.4: onboarding and vault). */
@Composable
internal fun VaultButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: (@Composable RowScope.() -> Unit)? = null) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = VaultSizes.button)) {
        if (content != null) content() else Text(dotCase(label))
    }
}

/** Counters roll up (design 7.8): the new value slides in from below and fades, the old one leaves upwards. */
internal fun MotionTokens.rollUp(): ContentTransform =
    if (reduced) {
        fadeIn(effects()) togetherWith fadeOut(effects())
    } else {
        (androidx.compose.animation.slideInVertically(spatialFast()) { it / 2 } + fadeIn(effects())) togetherWith
            (androidx.compose.animation.slideOutVertically(spatialFast()) { -it / 2 } + fadeOut(effects()))
    }

/** A page appearing over another inside the vault: fade and grow from 0.96, as pushed screens do in the shell. */
internal fun MotionTokens.pushPage(): ContentTransform =
    if (reduced) fadeIn(effects()) togetherWith fadeOut(effects()) else (fadeIn(effects()) + scaleIn(spatial(), initialScale = 0.96f)) togetherWith fadeOut(effectsFast())

/**
 * The auto-lock hold of one system picker: taken just before the picker opens, released when its result comes back.
 * When the result never comes (the picker stayed open until the vault locked), the vault drops the hold itself on
 * lock and when the app is back, so it cannot keep "lock right away" off.
 */
internal class PickerHold(private val vault: Vault) {
    private var hold: AutoLock.Hold? = null

    fun take() {
        vault.releaseAutoLock(hold)
        hold = vault.holdAutoLock()
    }

    fun release() {
        vault.releaseAutoLock(hold)
        hold = null
    }
}

/**
 * Copying the recovery code leaves the app for a password manager as "Save as file" leaves for a picker. With the lock
 * delay at 0 the Vault would lock at once, and the page with its new code would go: hold the auto-lock first.
 */
internal fun PickerHold.copyingOut(copy: () -> Unit) {
    take()
    copy()
}

/**
 * The recovery code on the clipboard (design 5.29): copied with the sensitive flag, so Android hides it from the
 * clipboard preview and keyboard suggestions, then cleared [CLEAR_AFTER_MS] later if it is still there. Best effort:
 * the timer lives in this process, and a keyboard's own clipboard history may keep a copy the app cannot reach
 * (the page says so, [VaultCopy.CLIPBOARD_NOTE]).
 */
internal object SensitiveClip {
    const val CLEAR_AFTER_MS = 60_000L

    /** What identifies a clip: its label and the time the system stamped on it. */
    data class Stamp(val label: String, val timestampMs: Long)

    private val main = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null

    /**
     * Whether to clear: when the clip is still [ours], not when something else was copied since or the clipboard is
     * empty. Android hides the clipboard from an app that is not in front ([canSee] false); the code may still be
     * there then, so it is cleared anyway.
     */
    fun shouldClear(ours: Stamp, current: Stamp?, canSee: Boolean): Boolean = if (!canSee) true else current == ours

    fun copy(context: Context, activity: Activity?, label: String, text: String) {
        // From the application context: the clear timer below is kept in this object, and a service made for an Activity holds that Activity.
        val clipboard = context.applicationContext.getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText(label, text)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        clipboard.setPrimaryClip(clip)
        // Read back while in front: the timestamp is the system's, set when the clip arrived.
        val ours = clipboard.primaryClipDescription?.let { Stamp(it.label?.toString().orEmpty(), it.timestamp) } ?: Stamp(label, 0)
        val focus = WeakReference(activity)
        pending?.let(main::removeCallbacks)
        pending = Runnable {
            pending = null
            val canSee = focus.get()?.hasWindowFocus() == true
            val current = clipboard.primaryClipDescription?.let { Stamp(it.label?.toString().orEmpty(), it.timestamp) }
            if (shouldClear(ours, current, canSee)) runCatching { clipboard.clearPrimaryClip() }
        }.also { main.postDelayed(it, CLEAR_AFTER_MS) }
    }
}
