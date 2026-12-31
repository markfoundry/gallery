package com.markfoundry.gallery.vault

import com.markfoundry.gallery.isOutOfSpace
import com.markfoundry.sealedbucket.vault.RecoveryCode
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.crypto.Cipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Vault-only preferences, kept in the vault folder (not in AppSettings or its backup). Nothing secret. */
data class VaultConfig(
    /** Lock this long after the app leaves the foreground; 0 = at once. One of [AutoLock.CHOICES_SEC]. */
    val lockAfterSec: Int = 0,
    /** Off by default. When set, this many wrong PINs in a row delete the vault for good. */
    val wipeAfterFailures: Int? = null,
    val lastExportMs: Long = 0,
    val lastExportItems: Int = 0,
) {
    /** The grid's reminder card: until the first export, and again once [REMINDER_AFTER] items were added since. */
    fun exportReminderDue(items: List<VaultItem>): Boolean =
        items.isNotEmpty() && (lastExportMs == 0L || items.count { it.importedMs > lastExportMs } >= REMINDER_AFTER)

    internal fun toJson() = JSONObject()
        .put("lockAfterSec", lockAfterSec).put("wipeAfter", wipeAfterFailures ?: 0)
        .put("lastExportMs", lastExportMs).put("lastExportItems", lastExportItems).toString()

    companion object {
        const val REMINDER_AFTER = 50
        val WIPE_CHOICES: List<Int?> = listOf(null, 10, 15, 20)

        internal fun fromJson(text: String): VaultConfig {
            val o = JSONObject(text)
            return VaultConfig(
                lockAfterSec = o.optInt("lockAfterSec").takeIf { it in AutoLock.CHOICES_SEC } ?: 0,
                wipeAfterFailures = o.optInt("wipeAfter").takeIf { it > 0 },
                lastExportMs = o.optLong("lastExportMs"),
                lastExportItems = o.optInt("lastExportItems"),
            )
        }
    }
}

sealed interface VaultState {
    data object NotSetUp : VaultState

    /**
     * `keys.json` is damaged: it holds every way in (PIN, recovery code, fingerprint), so the items cannot be opened
     * on this phone. An export file still opens in a new vault ([Vault.discardDamaged], then setup).
     */
    data object Damaged : VaultState

    data class Locked(
        val biometricOn: Boolean,
        /** New fingerprints were enrolled on the phone, so fingerprint unlock was turned off. */
        val biometricInvalidated: Boolean,
        val waitMs: Long,
        val failures: Int,
    ) : VaultState

    data class Open(
        val store: VaultStore,
        /** Opened with the recovery code: the UI must ask for a new PIN before anything else. */
        val mustChangePin: Boolean,
        val biometricInvalidated: Boolean,
    ) : VaultState
}

sealed interface UnlockResult {
    data object Opened : UnlockResult

    data class WrongPin(val freeTriesLeft: Int, val waitMs: Long) : UnlockResult

    data class Wait(val remainingMs: Long) : UnlockResult

    /** The phone's key for the PIN is gone or the PIN data is damaged: only the recovery code opens it now. */
    data object PinUnavailable : UnlockResult

    /**
     * This PIN try could not be counted (its note could not be written), so it was not made. The recovery code still opens the
     * Vault. [outOfSpace]: the phone is full; else the write failed some other way.
     */
    data class NotRecorded(val outOfSpace: Boolean) : UnlockResult

    /** Wipe-after-failures was on and the limit was reached: the vault is gone. */
    data object Wiped : UnlockResult

    /** The code is mistyped (wrong length, a character outside the alphabet, or a failed checksum). Not counted. */
    data class BadCode(val problem: RecoveryCode.Parsed) : UnlockResult

    data object WrongCode : UnlockResult

    data object BiometricFailed : UnlockResult

    data object NotSetUp : UnlockResult

    /** The key file is damaged ([VaultState.Damaged]): nothing opens this vault now. */
    data object Damaged : UnlockResult
}

sealed interface SetupStart {
    data class Ready(val draft: SetupDraft) : SetupStart

    data class Refused(val problem: PinRules.Problem) : SetupStart

    data object Mismatch : SetupStart
}

/** A vault that exists only in memory until [Vault.finishSetup]: closing setup early leaves nothing on disk. */
class SetupDraft internal constructor(internal val pin: String, internal val keys: VaultKeys, val recoveryCode: RecoveryCode) {
    /**
     * [Vault.finishSetup] wrote the key file from this draft. A repeat (a retry after a later step failed) then finishes the steps
     * that are left and never makes new keys. The vault keeps no reference to the draft.
     */
    @Volatile
    internal var committed: Boolean = false

    /** Every step of setup is done and the vault is open: a repeat confirm (two quick taps, or one after a lock) is a no-op. */
    @Volatile
    internal var finished: Boolean = false
}

/**
 * A new recovery code that exists only in memory until [Vault.confirmRecoveryCode]: the old code and the PIN keep working
 * and the key file is unchanged until then. Closing the page, or a lock, drops it. The vault keeps no reference to it.
 */
class RecoveryDraft internal constructor(internal val pending: KeyHierarchy.PendingRecovery, internal val sessionId: String) {
    val code: RecoveryCode get() = pending.code

    /** [Vault.confirmRecoveryCode] wrote it: a repeat confirm (two quick taps) is then a no-op. */
    @Volatile
    internal var committed: Boolean = false

    /** Never prints the code. */
    override fun toString() = "RecoveryDraft(hidden)"
}

sealed interface BiometricStart {
    /** Show BiometricPrompt with this cipher in a CryptoObject, then call [Vault.unlockWithBiometric]. */
    data class Prompt(val cipher: Cipher) : BiometricStart

    data object Off : BiometricStart

    /** The key was invalidated by a new enrollment; fingerprint unlock is now off. */
    data object Invalidated : BiometricStart

    data object Unavailable : BiometricStart
}

sealed interface ExportOutcome {
    data class Saved(val items: Int, val bytes: Long) : ExportOutcome

    /** "The export did not finish. The Vault is unchanged." */
    data class Failed(val reason: String) : ExportOutcome

    data object Stopped : ExportOutcome
}

/**
 * The vault engine. One instance per process (see `vault/android/VaultHolder`). Calls that derive keys
 * (setup, PIN unlock, PIN change, export with a passphrase) take hundreds of milliseconds: run them off the
 * main thread. [state] is safe to collect from any thread.
 */
class Vault(
    val dir: File,
    private val platform: VaultPlatform,
    /** Runs the background lock timer; null in tests (call [onAppForeground] to apply a due lock). */
    private val scope: CoroutineScope? = null,
) {
    private val hierarchy = KeyHierarchy(File(dir, "keys.json"), platform)
    private val configFile = File(dir, "vault.json")
    private val journalFile = File(dir, "import.journal")
    private val codeNoteFile = File(dir, "code.note")
    private val throttle = AttemptThrottle(File(dir, "attempts.json"), platform.clock, platform.durability)
    private val lockListeners = mutableListOf<() -> Unit>()
    private var biometricInvalidated = false
    private var lockTimer: Job? = null

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<VaultConfig> = _config.asStateFlow()

    val autoLock = AutoLock(platform.clock::elapsedMs, _config.value.lockAfterSec * 1000L)

    private val _state = MutableStateFlow(closedState())
    val state: StateFlow<VaultState> = _state.asStateFlow()

    /** The open vault's files and items, or null while locked. */
    val store: VaultStore? get() = (_state.value as? VaultState.Open)?.store

    val hasBiometricHardware: Boolean get() = platform.biometric != null

    fun exists(): Boolean = hierarchy.exists()

    /** Milliseconds until another PIN try is allowed (0 = now). */
    fun waitMs(): Long = throttle.remainingMs()

    /** Called on every lock, for example to drop decrypted bitmaps from the image cache. */
    fun addLockListener(listener: () -> Unit) {
        synchronized(lockListeners) { lockListeners += listener }
    }

    // ---- Setup ----

    /** Steps 1 and 2 of setup: validates and confirms the PIN, makes keys and the recovery code in memory only. */
    fun beginSetup(pin: String, confirm: String): SetupStart {
        PinRules.check(pin)?.let { return SetupStart.Refused(it) }
        if (pin != confirm) return SetupStart.Mismatch
        return SetupStart.Ready(SetupDraft(pin, VaultKeys.generate(), RecoveryCode.generate()))
    }

    /**
     * Step 3: the user typed the code's last 4 characters. Writes the vault and opens it. False when they do not match.
     * Throws an [IOException] when a write fails (a full disk): call again with the same draft to finish. The key file is
     * written once; a retry after it was written does the steps that are left, with the same keys.
     */
    @Synchronized
    fun finishSetup(draft: SetupDraft, typedLastFour: String): Boolean {
        if (!draft.recoveryCode.matchesLastFour(typedLastFour)) return false
        // A second tap on "Create Vault" while the first was still deriving keys: the vault this draft made is already here.
        if (draft.finished && hierarchy.exists()) return true
        if (!(draft.committed && hierarchy.exists())) {
            // A key file with the state still NotSetUp is what an earlier call of this process wrote before a later step failed
            // (the draft was dropped by Back, or the page was recreated): nothing was ever opened from it, so it is cleared below.
            check(!hierarchy.exists() || _state.value == VaultState.NotSetUp) { "a vault already exists" }
            dir.mkdirs()
            dir.listFiles()?.forEach { it.delete() } // leftovers of a deleted vault
            hierarchy.create(draft.keys, draft.pin, draft.recoveryCode)
            draft.committed = true
        }
        throttle.reset()
        saveConfig(VaultConfig())
        open(draft.keys, mustChangePin = false)
        draft.finished = true
        return true
    }

    // ---- Unlock and lock ----

    @Synchronized
    fun unlockWithPin(pin: String): UnlockResult {
        if (!hierarchy.exists()) return UnlockResult.NotSetUp
        return damagedOr {
            when (val c = checkPin(pin)) {
                is PinCheck.Good -> {
                    open(c.keys, mustChangePin = false)
                    UnlockResult.Opened
                }
                is PinCheck.Bad -> c.result.also { refreshClosed() }
            }
        }
    }

    /**
     * Opens with the recovery code, also during a PIN lockout. The UI must then ask for a new PIN
     * ([VaultState.Open.mustChangePin]); a successful open clears the wrong-PIN count.
     */
    @Synchronized
    fun unlockWithRecoveryCode(text: String): UnlockResult {
        if (!hierarchy.exists()) return UnlockResult.NotSetUp
        val parsed = RecoveryCode.parse(text)
        if (parsed !is RecoveryCode.Parsed.Ok) return UnlockResult.BadCode(parsed)
        // Not throttled and not counted toward wipe: 128 random bits cannot be guessed, and a PIN lockout
        // must never close the way back in.
        return damagedOr {
            try {
                val keys = hierarchy.openWithRecovery(parsed.code)
                throttle.succeeded()
                open(keys, mustChangePin = true)
                UnlockResult.Opened
            } catch (_: WrongSecretException) {
                refreshClosed()
                UnlockResult.WrongCode
            }
        }
    }

    fun biometricStart(): BiometricStart {
        val bio = platform.biometric ?: return BiometricStart.Unavailable
        val iv = hierarchy.biometricIv() ?: return BiometricStart.Off
        val cipher = try {
            if (!bio.isAvailable()) return BiometricStart.Unavailable
            bio.decryptCipher(iv)
        } catch (_: Exception) {
            // A keystore or biometric service error must never reach the screen that asked: fingerprint unlock stays on for next time.
            BiometricCipher.Unavailable
        }
        return when (cipher) {
            is BiometricCipher.Ready -> BiometricStart.Prompt(cipher.cipher)
            BiometricCipher.Unavailable -> BiometricStart.Unavailable
            BiometricCipher.Invalidated, BiometricCipher.Missing -> {
                hierarchy.removeBiometric()
                biometricInvalidated = true
                refreshClosed()
                BiometricStart.Invalidated
            }
        }
    }

    /** [cipher] is the one from [BiometricStart.Prompt], returned authenticated by the prompt. */
    @Synchronized
    fun unlockWithBiometric(cipher: Cipher): UnlockResult = damagedOr {
        try {
            val keys = hierarchy.openWithBiometric(cipher)
            throttle.succeeded()
            open(keys, mustChangePin = false)
            UnlockResult.Opened
        } catch (_: GeneralSecurityException) {
            UnlockResult.BiometricFailed
        } catch (_: IllegalStateException) { // cipher not authenticated
            UnlockResult.BiometricFailed
        }
    }

    /**
     * "Start a new Vault" on the damaged page: deletes what is left of a vault whose key file is damaged (its items can
     * never be opened), so setup can begin. Needs no PIN because nothing in it can be opened; refused (false) for a
     * vault that is not damaged.
     */
    @Synchronized
    fun discardDamaged(): Boolean {
        if (!hierarchy.isDamaged()) {
            refreshClosed() // the file reads again (the failure was passing): back to the lock page
            return false
        }
        wipe()
        return true
    }

    /** Drops the keys and the decrypted item list. Running jobs stop at their next step and can be resumed. */
    @Synchronized
    fun lock() {
        // A picker or dialog that held the auto-lock belongs to the screens that are going away now.
        autoLock.releaseAll()
        val open = _state.value as? VaultState.Open ?: return
        open.store.close()
        _state.value = closedState()
        synchronized(lockListeners) { lockListeners.toList() }.forEach { runCatching(it) }
    }

    // ---- While open ----

    sealed interface PinChange {
        data object Changed : PinChange
        data class Refused(val problem: PinRules.Problem) : PinChange
        data object Mismatch : PinChange

        /** The current PIN was not accepted (WrongPin, Wait, PinUnavailable or Wiped). */
        data class Denied(val reason: UnlockResult) : PinChange

        /**
         * The new PIN could not be written, so nothing changed: the old PIN, or the recovery-code open, still stands. Try again.
         * [outOfSpace]: the phone is full (the page says to free up space); else the Keystore or the file failed some other way.
         */
        data class NotSaved(val outOfSpace: Boolean) : PinChange
    }

    /** An action that needs the current PIN even while open: done, or why the PIN was refused. */
    sealed interface PinGated<out T> {
        data class Done<T>(val value: T) : PinGated<T>
        data class Denied(val reason: UnlockResult) : PinGated<Nothing>
    }

    /**
     * Sets a new PIN. Needs [currentPin], except right after a recovery-code unlock
     * ([VaultState.Open.mustChangePin]), when the old PIN is the thing that was forgotten.
     */
    @Synchronized
    fun changePin(currentPin: String?, pin: String, confirm: String): PinChange {
        val open = requireOpen()
        PinRules.check(pin)?.let { return PinChange.Refused(it) }
        if (pin != confirm) return PinChange.Mismatch
        if (!open.mustChangePin) {
            val c = checkPin(currentPin.orEmpty())
            if (c is PinCheck.Bad) return PinChange.Denied(c.result)
        }
        try {
            hierarchy.changePin(open.store.keys(), pin)
        } catch (e: IOException) {
            return PinChange.NotSaved(e.isOutOfSpace())
        } catch (e: GeneralSecurityException) { // the phone's key is gone: sealing makes a new one, and can fail
            return PinChange.NotSaved(e.isOutOfSpace())
        } catch (e: ProviderException) { // the Keystore could not make or use the key (a full disk)
            return PinChange.NotSaved(e.isOutOfSpace())
        }
        // Whoever changes the PIN has proved who they are (the old PIN, or the recovery code): no count from before may survive.
        throttle.reset()
        _state.value = open.copy(mustChangePin = false)
        return PinChange.Changed
    }

    /**
     * Checks [currentPin] while open, so "Change PIN" and "Delete Vault" can refuse a wrong one before asking for
     * anything else. Counted and throttled like every PIN try.
     */
    @Synchronized
    fun confirmPin(currentPin: String): PinGated<Unit> {
        requireOpen()
        return when (val c = checkPin(currentPin)) {
            is PinCheck.Good -> PinGated.Done(Unit)
            is PinCheck.Bad -> PinGated.Denied(c.result)
        }
    }

    /** A cipher to show in the "Turn on fingerprint unlock" prompt, or null when no strong biometric is enrolled. */
    fun biometricEnrollCipher(): Cipher? {
        requireOpen()
        return platform.biometric?.takeIf { it.isAvailable() }?.newEncryptCipher()
    }

    /** [cipher] is from [biometricEnrollCipher], returned authenticated by the prompt. */
    @Synchronized
    fun enableBiometric(cipher: Cipher) {
        val open = requireOpen()
        hierarchy.setBiometric(open.store.keys(), cipher)
        biometricInvalidated = false
        _state.value = open.copy(biometricInvalidated = false)
    }

    fun disableBiometric() = hierarchy.removeBiometric()

    val biometricOn: Boolean get() = hierarchy.biometricIv() != null

    /**
     * Step 1 of a new recovery code: makes it in memory and returns it, to show once. Needs the current PIN: whoever holds
     * an unlocked phone must not be able to swap the owner's way back in. The old code keeps working and the key file is
     * unchanged until [confirmRecoveryCode].
     */
    @Synchronized
    fun newRecoveryCode(currentPin: String): PinGated<RecoveryDraft> {
        val open = requireOpen()
        return when (val c = checkPin(currentPin)) {
            is PinCheck.Good -> PinGated.Done(RecoveryDraft(hierarchy.prepareRecovery(open.store.keys()), open.store.sessionId)).also { writeCodeNote(CodeNote.Unsaved) }
            is PinCheck.Bad -> PinGated.Denied(c.result)
        }
    }

    /**
     * What the recovery-code page left for the person to be told after the next unlock. It is a file, so a lock, a call or the
     * app being killed with the page open still gets told. The file holds one word, never the code.
     */
    enum class CodeNote(internal val word: String) {
        /** A new code was shown and not saved: the old one still works. */
        Unsaved("unsaved"),

        /** A new code was saved and the old one stopped working: the vault locked before the person was told. */
        Saved("saved"),
    }

    /** The note waiting to be shown, or null. It does not know whether the page is still open: ask when a vault opens. */
    @Synchronized
    fun pendingCodeNote(): CodeNote? = try {
        if (codeNoteFile.exists()) CodeNote.entries.firstOrNull { it.word == codeNoteFile.readText().trim() } else null
    } catch (_: IOException) {
        null
    }

    /** The person was told [shown]: forgets it. A newer, different note is kept. */
    @Synchronized
    fun clearCodeNote(shown: CodeNote) {
        if (pendingCodeNote() == shown) platform.durability.remove(codeNoteFile)
    }

    /** The person chose to leave the new-code page without saving it: that is no surprise, so no note after the next unlock. */
    fun dropRecoveryDraft() = clearCodeNote(CodeNote.Unsaved)

    /** Best effort: the note is a courtesy, so a write that fails (a full phone) must not fail what it belongs to. */
    private fun writeCodeNote(note: CodeNote) {
        platform.durability.remove(codeNoteFile) // first: a note that cannot be replaced must not be left saying the old thing
        try {
            platform.durability.writeAtomically(codeNoteFile, note.word.toByteArray())
        } catch (_: IOException) {
        }
    }

    /**
     * Step 2: the user typed the new code's last 4 characters, so it was saved somewhere. Writes it, and the old code stops
     * working; older export files keep the old code. False when the 4 characters do not match, when the vault locked since
     * [draft] was made (a lock drops it), or when the write failed: the old code still works and this can be tried again.
     * A repeat for a draft that was written is true and writes nothing.
     */
    @Synchronized
    fun confirmRecoveryCode(draft: RecoveryDraft, typedLastFour: String): Boolean {
        if (!draft.code.matchesLastFour(typedLastFour)) return false
        if (draft.committed) return true
        val open = _state.value as? VaultState.Open ?: return false
        if (open.store.sessionId != draft.sessionId) return false
        return try {
            hierarchy.commitRecovery(draft.pending)
            draft.committed = true
            writeCodeNote(CodeNote.Saved)
            true
        } catch (_: IOException) {
            false
        }
    }

    @Synchronized
    fun updateConfig(change: (VaultConfig) -> VaultConfig) {
        val next = change(_config.value)
        saveConfig(next)
        autoLock.lockAfterMs = next.lockAfterSec * 1000L
    }

    /** "Delete Vault" in settings: needs the current PIN, then [wipe]s. */
    @Synchronized
    fun deleteVault(currentPin: String): PinGated<Unit> {
        requireOpen()
        return when (val c = checkPin(currentPin)) {
            is PinCheck.Good -> PinGated.Done(wipe())
            is PinCheck.Bad -> PinGated.Denied(c.result)
        }
    }

    /** Deletes the vault for good: key wrappers and keys first (so the files cannot be opened), then the files. */
    @Synchronized
    internal fun wipe() {
        (_state.value as? VaultState.Open)?.store?.close()
        hierarchy.destroy()
        throttle.reset()
        dir.listFiles()?.forEach { it.delete() }
        _config.value = VaultConfig()
        biometricInvalidated = false
        _state.value = VaultState.NotSetUp
        synchronized(lockListeners) { lockListeners.toList() }.forEach { runCatching(it) }
    }

    // ---- Import from the library ----

    fun importer(source: ImportSource, trasher: OriginalsTrasher, space: SpaceProbe): ImportJob {
        val store = requireOpen().store
        return ImportJob(store, journal(store), source, trasher, space, platform.clock)
    }

    /** For the "Finish adding {n} items?" banner after an interrupted import. */
    fun pendingImport(): PendingImport? = store?.let { journal(it).pending(it) }

    // ---- Export file ----

    /**
     * Writes the export to [open], then reads it back through [reopen] and checks every item. "Last export"
     * changes only when that check passes. The file opens with the recovery code, or with the passphrase [phrase].
     */
    fun exportTo(
        open: () -> OutputStream,
        reopen: () -> InputStream,
        phrase: CharArray? = null,
        onBytes: (Int) -> Unit = {},
        shouldStop: () -> Boolean = { false },
    ): ExportOutcome {
        return try {
            val store = requireOpen().store
            require(phrase == null || PassphraseRules.isAcceptable(phrase)) { "passphrase too weak" }
            val snapshot = store.items.value
            val summary = open().use { out ->
                ExportFile.write(store, snapshot, hierarchy.read().recovery, out, phrase, platform.kdf, platform.pinParams, platform.clock.wallMs(), onBytes, shouldStop)
                    .also { (out as? FileOutputStream)?.let(platform.durability::syncFile) }
            }
            when (val check = reopen().use { ExportFile.verify(store, it, snapshot) }) {
                is ExportCheck.Ok -> {
                    updateConfig { it.copy(lastExportMs = platform.clock.wallMs(), lastExportItems = summary.items) }
                    ExportOutcome.Saved(summary.items, summary.bytes)
                }
                is ExportCheck.Damaged -> ExportOutcome.Failed("check failed: ${check.reason}")
            }
        } catch (_: StoppedException) {
            ExportOutcome.Stopped
        } catch (e: Exception) {
            if (e is VaultLockedException) ExportOutcome.Failed("locked") else ExportOutcome.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Counts and whether a passphrase exists, without any secret. Null when it is not an export file. */
    fun exportInfo(open: () -> InputStream): ExportInfo? = try {
        open().use(ExportFile::readInfo)
    } catch (_: Exception) {
        null
    }

    /** Merges an export file (from this or another install) into the open vault, skipping duplicates by hash. */
    fun importFile(
        open: () -> InputStream,
        secret: ExportSecret,
        onBytes: (Int) -> Unit = {},
        shouldStop: () -> Boolean = { false },
    ): FileImportResult {
        return try {
            val store = requireOpen().store
            open().use { ExportFile.importInto(store, it, secret, platform.kdf, platform.clock::wallMs, onBytes, shouldStop) }
        } catch (_: VaultLockedException) {
            FileImportResult.Stopped(0) // locked before it began: nothing was added
        } catch (e: Exception) {
            FileImportResult.Damaged(e.message ?: e.javaClass.simpleName)
        }
    }

    // ---- App lifecycle (auto-lock) ----

    fun onAppBackground() {
        val wait = autoLock.onBackground()
        if (_state.value !is VaultState.Open) return
        lockTimer?.cancel()
        if (wait == 0L) {
            lock()
        } else {
            lockTimer = scope?.launch {
                delay(wait)
                if (autoLock.isDue()) lock()
            }
        }
    }

    fun onAppForeground() {
        lockTimer?.cancel()
        lockTimer = null
        if (autoLock.onForeground()) lock()
    }

    /** Before opening the system file picker or a system dialog from a vault screen. Pair with [releaseAutoLock]. */
    fun holdAutoLock(): AutoLock.Hold = autoLock.hold()

    fun releaseAutoLock(hold: AutoLock.Hold?) {
        if (hold != null) autoLock.release(hold)
    }

    // ---- Internals ----

    private sealed interface PinCheck {
        class Good(val keys: VaultKeys) : PinCheck
        class Bad(val result: UnlockResult) : PinCheck
    }

    /** The one place a PIN is checked: throttled, counted before the check, and subject to wipe-after-failures. */
    private fun checkPin(pin: String): PinCheck {
        val count = when (val gate = throttle.begin()) {
            is AttemptThrottle.Gate.Wait -> return PinCheck.Bad(UnlockResult.Wait(gate.remainingMs))
            is AttemptThrottle.Gate.NotRecorded -> return PinCheck.Bad(UnlockResult.NotRecorded(gate.outOfSpace))
            is AttemptThrottle.Gate.Open -> gate.failuresIncludingThis
        }
        return try {
            PinCheck.Good(hierarchy.openWithPin(pin)).also { throttle.succeeded() }
        } catch (_: WrongSecretException) {
            val wipeAt = _config.value.wipeAfterFailures
            if (wipeAt != null && count >= wipeAt) {
                wipe()
                PinCheck.Bad(UnlockResult.Wiped)
            } else {
                PinCheck.Bad(UnlockResult.WrongPin((AttemptThrottle.FREE_TRIES - count).coerceAtLeast(0), AttemptThrottle.lockoutMs(count)))
            }
        } catch (_: KeyUnavailableException) {
            PinCheck.Bad(UnlockResult.PinUnavailable)
        } catch (_: VaultDamagedException) {
            PinCheck.Bad(UnlockResult.Damaged) // closed, the next state is Damaged; open, the action is refused
        }
    }

    private fun open(keys: VaultKeys, mustChangePin: Boolean) {
        val w = hierarchy.read()
        val store = VaultStore(dir, w.vaultId, keys, platform.durability)
        store.load(protectedUuids = journal(store).uuids())
        _state.value = VaultState.Open(store, mustChangePin, biometricInvalidated)
    }

    private fun journal(store: VaultStore) = ImportJournal(journalFile, store.vaultId, { store.metaAead }, platform.durability)

    private fun requireOpen(): VaultState.Open = _state.value as? VaultState.Open ?: throw VaultLockedException()

    /** Runs an unlock; a damaged key file found on the way moves to [VaultState.Damaged] instead of throwing. */
    private inline fun damagedOr(block: () -> UnlockResult): UnlockResult = try {
        block()
    } catch (_: VaultDamagedException) {
        if (_state.value !is VaultState.Open) _state.value = VaultState.Damaged
        UnlockResult.Damaged
    }

    private fun closedState(): VaultState =
        if (!hierarchy.exists()) {
            VaultState.NotSetUp
        } else if (hierarchy.isDamaged()) {
            VaultState.Damaged
        } else {
            VaultState.Locked(
                biometricOn = platform.biometric != null && hierarchy.biometricIv() != null,
                biometricInvalidated = biometricInvalidated,
                waitMs = throttle.remainingMs(),
                failures = throttle.failures,
            )
        }

    private fun refreshClosed() {
        if (_state.value !is VaultState.Open) _state.value = closedState()
    }

    private fun loadConfig(): VaultConfig = try {
        VaultConfig.fromJson(configFile.readText())
    } catch (_: Exception) {
        VaultConfig()
    }

    private fun saveConfig(c: VaultConfig) {
        _config.value = c
        dir.mkdirs()
        platform.durability.writeAtomically(configFile, c.toJson().toByteArray())
    }
}
