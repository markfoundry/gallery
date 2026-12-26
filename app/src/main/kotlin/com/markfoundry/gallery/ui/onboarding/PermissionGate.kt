package com.markfoundry.gallery.ui.onboarding

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.markfoundry.gallery.log.Log
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaManage
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelDisk
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.ml.SetupAnswer
import com.markfoundry.gallery.ml.SmartSetup
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionEasing
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** `onboarding.json` in app-private storage: the [OnboardingMemory]. One instance per process. */
internal object OnboardingStore {
    const val FILE = "onboarding.json"

    @Volatile private var memory: JsonFileState<OnboardingMemory>? = null

    fun memory(context: Context): JsonFileState<OnboardingMemory> = memory ?: synchronized(this) {
        memory ?: JsonFileState(File(context.applicationContext.filesDir, FILE), OnboardingMemory::fromJson, OnboardingMemory::toJson)
            .also { memory = it }
    }
}

/**
 * The first run's state and what the user can do about it, from [rememberOnboarding]. [state] is live (snapshot-backed);
 * the actions start Android's dialogs and pages and record the answers.
 */
@Stable
class Onboarding internal constructor(
    private val current: () -> OnboardingState,
    private val request: () -> Unit,
    private val openAppSettings: () -> Unit,
    private val answerManage: (allow: Boolean) -> Unit,
    private val hide: () -> Unit,
    private val answerSmart: (SetupAnswer) -> Unit,
) {
    val state: OnboardingState get() = current()

    /** The welcome's button: ask Android, or open the app's system settings once Android has stopped asking. */
    fun onWelcomeAction() {
        when (state.welcome) {
            WelcomeAction.REQUEST -> request()
            WelcomeAction.OPEN_SETTINGS -> openAppSettings()
            null -> Unit
        }
    }

    /** Partial access: Android's dialog again, which offers more photos. */
    fun selectMore() = request()

    /** Partial access: Android's dialog again, which offers "Allow all". */
    fun allowAll() = request()

    /** Swipe the partial-access banner away for this session. */
    fun hidePartialBanner() = hide()

    /** The media-management sheet's answers. Either one is final (`manageMediaPrompted`). */
    fun allowManageMedia() = answerManage(true)

    fun declineManageMedia() = answerManage(false)

    /** The smart features step: Download allows every model and queues them, Not now (and Back) only records that it was asked. */
    fun answerSmartFeatures(answer: SetupAnswer) = answerSmart(answer)
}

/**
 * Everything the first run needs from Android, in one place: the photo-access request and its result, what Android says
 * about asking again (rationale, re-read on every resume), `onboarding.json`, the two settings it writes
 * (`onboardingDone`, `manageMediaPrompted`, `smartFeaturesAsked`) and its snackbars on [snackbar]. Call [onAccessChanged] to
 * reload the library after a result (the view model's refresh). [tourRunning]: the tour is on screen (nothing else is offered then).
 */
@Composable
fun rememberOnboarding(
    access: Access,
    canManageMedia: Boolean,
    settings: AppSettings,
    onSettings: ((AppSettings) -> AppSettings) -> Unit,
    snackbar: SnackbarHostState,
    onAccessChanged: () -> Unit,
    tourRunning: Boolean = false,
): Onboarding {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val store = remember(context) { OnboardingStore.memory(context) }
    val memory by store.flow.collectAsStateWithLifecycle()
    // Only the welcome (access NONE) needs it, so the permission service is not asked otherwise.
    var rationale by remember { mutableStateOf(access == Access.NONE && activity.rationale()) }
    var bannerDismissed by rememberSaveable { mutableStateOf(false) }
    var awaitingManage by rememberSaveable { mutableStateOf(false) }
    var requestedAt by rememberSaveable { mutableLongStateOf(0L) }
    // One request at a time: a second tap while Android's dialog opens would come back empty at once.
    var requesting by remember { mutableStateOf(false) }
    val latestOnSettings by rememberUpdatedState(onSettings)
    val latestOnAccessChanged by rememberUpdatedState(onAccessChanged)
    val scope = rememberCoroutineScope()

    // The smart features step: whether any model is neither on the phone nor allowed. Read only while the step could still be
    // asked (access given, not answered), consent first, so a model that is allowed is never hashed; null until it is known.
    val runtime = remember(context) { ModelRuntime.get(context) }
    val consent by runtime.consent.flow.collectAsStateWithLifecycle()
    val stepPossible = access != Access.NONE && !settings.smartFeaturesAsked
    val modelsLeft by produceState<Boolean?>(null, stepPossible, consent) {
        value = if (!stepPossible) {
            null
        } else {
            withContext(Dispatchers.IO) { SmartSetup.toAsk(ModelCatalog.all, consent) { runtime.store.diskState(it) is ModelDisk.Ready }.isNotEmpty() }
        }
    }

    val state = OnboardingState(
        access = access,
        rationale = rationale,
        memory = memory,
        manage = MediaManage.status(canManageMedia),
        managePrompted = settings.manageMediaPrompted,
        onboardingDone = settings.onboardingDone,
        bannerDismissed = bannerDismissed,
        smartFeaturesAsked = settings.smartFeaturesAsked,
        tourOfferDismissed = settings.tourOfferDismissed,
        tourSeen = settings.tourSeen,
        smartModelsLeft = modelsLeft,
        tourRunning = tourRunning,
    )
    val current by rememberUpdatedState(state)

    fun show(notice: Notice) {
        scope.launch { snackbar.showSnackbar(OnboardingCopy.notice(notice)) }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        requesting = false
        val elapsed = SystemClock.elapsedRealtime() - requestedAt
        rationale = activity.rationale()
        val after = current.copy(access = MediaAccess.current(context), rationale = rationale)
        val quick = OnboardingState.noDialogShown(elapsed, answers.size)
        Log.d(TAG, "rememberOnboarding: request result access=${after.access} rationale=$rationale elapsedMs=$elapsed answered=${answers.size}")
        // Written only when it changes, so a user Android never refused never gets the file.
        if (after.afterRequest(quick) != after.memory) store.update { after.copy(memory = it).afterRequest(quick) }
        latestOnAccessChanged()
    }

    // Android's answer can change in system settings at any time: read it again whenever the app comes back.
    LifecycleResumeEffect(activity) {
        if (current.access == Access.NONE) rationale = activity.rationale()
        if (awaitingManage) {
            OnboardingState.manageNotice(awaiting = true, nowAllowed = MediaManage.isGranted(context))?.let(::show)
            awaitingManage = false
        }
        onPauseOrDispose {}
    }
    LaunchedEffect(state.access, state.rationale, memory) {
        if (state.observed() != memory) store.update { state.copy(memory = it).observed() }
    }
    val markDone = state.markOnboardingDone
    val markManage = state.markManagePrompted
    val markSmart = state.markSmartFeaturesAsked
    LaunchedEffect(markDone, markManage, markSmart) {
        if (markDone || markManage || markSmart) {
            latestOnSettings { s ->
                s.copy(
                    onboardingDone = s.onboardingDone || markDone,
                    manageMediaPrompted = s.manageMediaPrompted || markManage,
                    smartFeaturesAsked = s.smartFeaturesAsked || markSmart,
                )
            }
        }
    }
    val previousAccess = remember { mutableStateOf(access) }
    LaunchedEffect(access) {
        OnboardingState.accessNotice(previousAccess.value, access)?.let(::show)
        previousAccess.value = access
    }

    return remember {
        Onboarding(
            current = { current },
            request = {
                if (!requesting) {
                    requesting = true
                    requestedAt = SystemClock.elapsedRealtime()
                    launcher.launch(MediaAccess.permissionsToRequest())
                }
            },
            openAppSettings = { context.tryStart(MediaManage.appDetailsIntent(context)) },
            answerManage = { allow ->
                latestOnSettings { it.copy(manageMediaPrompted = true) }
                if (allow) {
                    awaitingManage = true
                    if (!context.tryStart(MediaManage.settingsIntent(context))) context.tryStart(MediaManage.appDetailsIntent(context))
                }
            },
            hide = { bannerDismissed = true },
            answerSmart = { answer ->
                // The settings part first: it ends the step on this frame. The disk and WorkManager part runs off the main thread.
                latestOnSettings(SmartSetup.settingsFor(answer))
                scope.launch(Dispatchers.IO) {
                    runtime.applySetup(SmartSetup.plan(answer, ModelCatalog.all) { runtime.store.diskState(it) is ModelDisk.Ready })
                }
            },
        )
    }
}

/** The welcome stays this long after a grant while its cards fly apart (design 5.1). */
private const val LEAVE_MS = 300

/**
 * The welcome over everything while photo access is NONE (design 5.1): put it last in the shell's root `Box`, over the
 * content. [welcome] is `state.welcome`. On a grant it stays until the library is [ready], then its cards fly apart and the
 * screen fades in 300 ms so the grid shows through; with reduced motion it only fades. Draws nothing otherwise.
 */
@Composable
fun PermissionGate(welcome: WelcomeAction?, ready: Boolean, onWelcomeAction: () -> Unit, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    var shown by remember { mutableStateOf(welcome) }
    val leave = remember { Animatable(0f) }
    LaunchedEffect(welcome, ready) {
        when {
            welcome != null -> {
                shown = welcome
                leave.snapTo(0f)
            }
            shown != null && ready -> {
                leave.animateTo(1f, motion.tweenOrFade(LEAVE_MS, easing = MotionEasing.emphasizedAccelerate))
                shown = null
            }
        }
    }
    val action = shown ?: return
    WelcomeScreen(
        action = action,
        // Taps while it leaves do nothing: access is already there.
        onAction = { if (welcome != null) onWelcomeAction() },
        modifier = modifier,
        leaving = { leave.value },
    )
}

private const val TAG = "Onboarding"

/** True when Android would show the photo dialog with an explanation: it said no once and will ask again. */
private fun Activity?.rationale(): Boolean =
    this != null && OnboardingState.accessPermissions(Build.VERSION.SDK_INT).any(::shouldShowRequestPermissionRationale)

/** Starts [intent]; false when no app handles it or the system refuses (some OEM settings pages are not exported). */
private fun Context.tryStart(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
