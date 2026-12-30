package com.markfoundry.gallery.perf

/** Android's `PowerManager.THERMAL_STATUS_*` values (0 to 6), so this file needs no Android import. */
object Thermal {
    const val NONE = 0
    const val LIGHT = 1
    const val MODERATE = 2
    const val SEVERE = 3
    const val CRITICAL = 4
    const val EMERGENCY = 5
    const val SHUTDOWN = 6
}

/** Who asked for the work; a higher one jumps the queue ([ScanGate]) and may use more of the phone ([ScanBudget]). */
enum class JobPriority { AUTOMATIC, USER, MANUAL }

/**
 * One heavy scan. [name] is shown to the user ("Smart search"). [unattended]: a WorkManager pass nobody is watching, so
 * the battery rules apply; a scan the user started ("Scan now") or opened a screen for never waits for the charger.
 * [onlyWhileCharging]: the user's own "Only while charging" switch for this feature (default on). [light]: work that holds a few megabytes
 * (the cloud backup's uploads), judged by [MemoryRule.LIGHT]: swap alone never pauses it; every scan that holds a model keeps the stricter rule.
 */
data class ScanJob(
    val name: String,
    val priority: JobPriority,
    val unattended: Boolean = priority == JobPriority.AUTOMATIC,
    val onlyWhileCharging: Boolean = false,
    val light: Boolean = false,
)

/** How much memory the phone has left, as [MemoryPolicy] reads it. */
enum class MemoryPressure { NONE, ELEVATED, CRITICAL }

/** Why a scan is slowed or paused. The order is the order the reason is picked in when several apply. */
enum class Reason { THERMAL, LOW_MEMORY, BATTERY_SAVER, LOW_BATTERY, NOT_CHARGING, USING_APP }

/** RUN: full budget. SLOW: a smaller budget for [Decision.reason]. PAUSE: no work until the reason is gone. */
enum class Verdict { RUN, SLOW, PAUSE }

/**
 * What a scan may do right now. [cores] is the average CPU the scan may use, in cores (0.4 = 40% of one core), over
 * wall time: [DutyCycle] sleeps to keep the average under it. 0 while paused.
 */
data class Decision(val verdict: Verdict, val reason: Reason?, val cores: Float)

/** The phone as the budget sees it. The defaults are a phone with nothing wrong. */
data class DeviceState(
    val thermalStatus: Int = Thermal.NONE,
    /** `PowerManager.getThermalHeadroom`: 1.0 is where the phone starts to throttle; NaN when the phone cannot say. */
    val thermalHeadroom: Float = Float.NaN,
    /** The memory as a scan is judged ([MemoryRule.SCAN]); a [ScanJob.light] job reads [lightMemory] instead. Set both with [withMemory]. */
    val memory: MemoryPressure = MemoryPressure.NONE,
    /** The same reading as light work is judged ([MemoryRule.LIGHT]): swap never counts. */
    val lightMemory: MemoryPressure = MemoryPressure.NONE,
    /** Swap is nearly full and the available memory is under three critical lines ([MemoryPolicy.swapSqueezed]): uploads take fewer at once, they are not paused. */
    val swapSqueezed: Boolean = false,
    val batterySaver: Boolean = false,
    val batteryPercent: Int = 100,
    val charging: Boolean = true,
    val appVisible: Boolean = false,
    val userInteracting: Boolean = false,
) {
    /** This state with the memory of [reading] in all three places that carry it: the one way the app sets them, so none is left at its default. */
    fun withMemory(reading: MemoryReading): DeviceState = copy(memory = reading.scan, lightMemory = reading.light, swapSqueezed = reading.swapSqueezed)

    /** The memory pressure [job] is judged by. */
    internal fun memoryFor(job: ScanJob): MemoryPressure = if (job.light) lightMemory else memory
}

/**
 * The pause and slow rules for every heavy scan (Smart search, People, Cleanup, Places, and whatever is added later), in
 * one pure function so each can be tested and none is repeated per scan:
 * - thermal MODERATE or worse pauses, LIGHT slows; low memory (the system's flag, little memory left, a trim signal)
 *   pauses, a squeezed phone slows (a [ScanJob.light] job reads the memory without swap: [DeviceState.lightMemory]);
 * - unattended passes also pause on battery saver, on an unplugged battery under 20%, and (when their own switch is
 *   on) whenever the phone is not charging; a scan the user started never waits for the charger;
 * - while the app is on screen and a finger is on it, every scan slows to a trickle so a grid is never janked.
 */
object ScanBudget {
    /** Average cores a scan may use when nothing is wrong, by who asked. 0.4 is the owner's target for background work. */
    const val AUTOMATIC_CORES = 0.40f
    const val USER_CORES = 0.60f
    const val MANUAL_CORES = 0.80f

    /** SLOW (warm phone, squeezed memory) keeps this share of the normal budget. */
    const val SLOW_SHARE = 0.5f

    /** While the user is touching the app, at most this much of a core. */
    const val TRICKLE_CORES = 0.10f

    /** An unplugged battery under this percent pauses unattended passes. */
    const val LOW_BATTERY_PERCENT = 20

    /** A pass slows once the phone is this close to throttling, whatever its status says. */
    const val HEADROOM_SLOW = 0.9f

    /**
     * A charging pass on a MODERATE status with at least this much headroom left is slowed, not stopped: a phone on a fast
     * charger often reports MODERATE for hours while far from throttling, and would never be scanned.
     */
    const val HEADROOM_FOR_MODERATE_PASS = 0.85f

    fun cores(priority: JobPriority): Float = when (priority) {
        JobPriority.AUTOMATIC -> AUTOMATIC_CORES
        JobPriority.USER -> USER_CORES
        JobPriority.MANUAL -> MANUAL_CORES
    }

    /** The pause [job] would be in right now (or null): for a card that has no line to show for work that is queued. */
    fun pauseNow(state: DeviceState, job: ScanJob): ScanCondition.Paused? =
        decide(state, job).takeIf { it.verdict == Verdict.PAUSE }?.let { ScanCondition.Paused(it.reason ?: Reason.THERMAL) }

    fun decide(state: DeviceState, job: ScanJob): Decision {
        pauseReason(state, job)?.let { return Decision(Verdict.PAUSE, it, 0f) }
        val base = cores(job.priority)
        var cores = base
        var reason: Reason? = null
        if (state.thermalStatus >= Thermal.LIGHT || (state.thermalHeadroom >= HEADROOM_SLOW)) {
            cores = minOf(cores, base * SLOW_SHARE)
            reason = Reason.THERMAL
        }
        if (state.memoryFor(job) == MemoryPressure.ELEVATED) {
            cores = minOf(cores, base * SLOW_SHARE)
            if (reason == null) reason = Reason.LOW_MEMORY
        }
        if (state.appVisible && state.userInteracting) {
            cores = minOf(cores, TRICKLE_CORES)
            if (reason == null) reason = Reason.USING_APP
        }
        return if (reason == null) Decision(Verdict.RUN, null, cores) else Decision(Verdict.SLOW, reason, cores)
    }

    /** MODERATE is not a stop for a charging unattended pass that still has headroom (see [HEADROOM_FOR_MODERATE_PASS]). */
    private fun thermalPause(s: DeviceState, job: ScanJob): Boolean = when {
        s.thermalStatus >= Thermal.SEVERE -> true
        s.thermalStatus == Thermal.MODERATE -> !(job.unattended && s.charging && s.thermalHeadroom < HEADROOM_FOR_MODERATE_PASS)
        else -> false
    }

    private fun pauseReason(s: DeviceState, job: ScanJob): Reason? = when {
        thermalPause(s, job) -> Reason.THERMAL
        s.memoryFor(job) == MemoryPressure.CRITICAL -> Reason.LOW_MEMORY
        !job.unattended -> null
        s.batterySaver -> Reason.BATTERY_SAVER
        !s.charging && s.batteryPercent < LOW_BATTERY_PERCENT -> Reason.LOW_BATTERY
        job.onlyWhileCharging && !s.charging -> Reason.NOT_CHARGING
        else -> null
    }
}

/** What a scan is doing, for the one line Settings shows. */
sealed interface ScanCondition {
    data object Idle : ScanCondition
    data object Running : ScanCondition
    data class Slowed(val reason: Reason) : ScanCondition
    data class Paused(val reason: Reason) : ScanCondition

    /** Queued behind [behind] (the name of the scan that holds the gate). */
    data class Waiting(val behind: String) : ScanCondition

    /** Photos are being added to the Vault (the import's journal is on disk): their originals are still in the library, in the clear, so nothing reads them yet. */
    data object VaultImport : ScanCondition

    companion object {
        fun of(d: Decision): ScanCondition = when (d.verdict) {
            Verdict.RUN -> Running
            Verdict.SLOW -> Slowed(d.reason ?: Reason.USING_APP)
            Verdict.PAUSE -> Paused(d.reason ?: Reason.THERMAL)
        }
    }
}

/** The copy of the status line ("Paused: phone is warm"). Null when there is nothing to say. */
object ScanStatusText {
    /** The words of [ScanCondition.VaultImport]; the Back up photos page says the same (`BackupMessages.VAULT_FIRST`, a test keeps them equal). */
    const val VAULT_IMPORT = "Finish adding to the Vault first"

    /**
     * True while the scan says why its queued retry is not running yet: it waited for another scan, or an import into the Vault
     * stopped it. A "Paused: ..." line is not one: a "Scan now" is attended, so it waits for the phone in the process and never ends
     * on a pause; a pause left under a queued "Scan now" is an automatic pass's, and the work's own constraint lines ("Waits for the
     * charger. Turn off Only while charging") say why it is queued.
     */
    fun heldBack(c: ScanCondition?): Boolean = c is ScanCondition.Waiting || c == ScanCondition.VaultImport

    fun line(c: ScanCondition): String? = when (c) {
        ScanCondition.Idle, ScanCondition.Running -> null
        is ScanCondition.Paused -> "Paused: ${paused(c.reason)}"
        is ScanCondition.Slowed -> slowed(c.reason)
        is ScanCondition.Waiting -> "Waiting: ${c.behind} is scanning"
        ScanCondition.VaultImport -> VAULT_IMPORT
    }

    private fun paused(r: Reason) = when (r) {
        Reason.THERMAL -> "phone is warm"
        Reason.LOW_MEMORY -> "low memory"
        Reason.BATTERY_SAVER -> "battery saver is on"
        Reason.LOW_BATTERY -> "battery is low"
        Reason.NOT_CHARGING -> "waiting for the charger"
        Reason.USING_APP -> "you are using the app"
    }

    private fun slowed(r: Reason) = when (r) {
        Reason.THERMAL -> "Slowed: phone is warm"
        Reason.LOW_MEMORY -> "Slowed: low memory"
        Reason.USING_APP -> "Slowed while you use the app"
        else -> "Slowed: ${paused(r)}"
    }
}
