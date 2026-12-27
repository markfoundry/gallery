package com.markfoundry.gallery.ui.vault

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.vault.ExportOutcome
import com.markfoundry.gallery.vault.FileImportResult
import com.markfoundry.gallery.vault.PinRules
import com.markfoundry.gallery.vault.VaultController.Task
import com.markfoundry.gallery.vault.VaultItem
import java.util.UUID
import kotlin.math.PI
import kotlin.math.round
import kotlin.math.sin

/** Pure helpers behind the vault screens (unit-tested): ids, keypad sizing, motion curves, announcements. */
internal object VaultLogic {
    /**
     * A grid id for a vault item: negative (library ids are positive, so a vault tile never shares a key or a shared
     * element with a library photo) and stable for the item's UUID.
     */
    fun tileId(uuid: String): Long {
        val u = runCatching { UUID.fromString(uuid) }.getOrNull()
        val bits = if (u != null) u.mostSignificantBits xor u.leastSignificantBits else uuid.hashCode().toLong()
        return bits or Long.MIN_VALUE
    }

    /** The vault item as the grid draws it; the picture comes from the vault, not from MediaStore. */
    fun asTile(item: VaultItem) = MediaItem(
        id = tileId(item.uuid), isVideo = item.isVideo, mime = item.mime, name = item.name, takenMs = item.takenMs,
        dateSource = if (item.takenMs > 0) DateSource.TAKEN else DateSource.UNKNOWN, sizeBytes = item.sizeBytes,
        width = item.width, height = item.height, durationMs = item.durationMs, bucket = item.album,
        relativePath = item.relativePath, favorite = item.favorite, addedSec = item.importedMs / 1000,
    )

    /**
     * The keypad's key size: as large as the design's [maxPx] while the explanation above it still fits without
     * scrolling, smaller (down to [minPx]) when it would not, so the warning on setup stays on screen (5.28). Below
     * [minPx] the explanation scrolls instead.
     */
    fun keySize(availablePx: Int, aboveKeypadPx: Int, rowGapPx: Int, footerPx: Int, minPx: Int, maxPx: Int): Int =
        (keyRoom(availablePx, aboveKeypadPx, rowGapPx, footerPx) / KEY_ROWS).coerceIn(minPx, maxPx)

    /** What is left for the four rows of keys once the text above, the footer and the gaps between the rows have their share. */
    private fun keyRoom(availablePx: Int, aboveKeypadPx: Int, rowGapPx: Int, footerPx: Int): Int =
        availablePx - aboveKeypadPx - footerPx - rowGapPx * (KEY_ROWS - 1)

    /**
     * Whether the explanation ([aboveKeypadPx], with the PIN dots) fits above the keypad even with the smallest keys
     * ([minPx]). When it does not it scrolls, and a page whose first lines matter (the setup's data-loss warning) puts
     * them first and shows that there is more below.
     */
    fun headerFits(availablePx: Int, aboveKeypadPx: Int, rowGapPx: Int, footerPx: Int, minPx: Int): Boolean =
        keyRoom(availablePx, aboveKeypadPx, rowGapPx, footerPx) >= minPx * KEY_ROWS

    const val KEY_ROWS = 4

    /**
     * The line of error under the dots while the keys are off: a lockout takes the "Wrong PIN" that caused it, because the
     * countdown shows in its place anyway and nothing has been typed since, so the line must not come back when the lockout ends.
     * Whenever there is an error under a lockout it goes, whichever of the two arrived first.
     */
    fun errorUnderLockout(locked: Boolean, error: String?): String? = if (locked) null else error

    /** Where a header of [headerPx] starts in the [roomPx] above the dots: centred when it is shorter, else at the top (it scrolls). */
    fun headerTop(roomPx: Int, headerPx: Int): Int = ((roomPx - headerPx) / 2).coerceAtLeast(0)

    /**
     * Whether leaving the vault setup asks first. Nothing is written until Create Vault, so on the first step with no PIN typed
     * yet there is nothing to lose and the page just closes; from the second step on, or with digits in, the question stands.
     */
    fun asksBeforeLeavingSetup(onFirstStep: Boolean, typedDigits: Int): Boolean = !onFirstStep || typedDigits > 0

    /** The Dot shake (DESIGN-DOT 7.D12): right, left, right, left, right, rest, one hard step each. */
    fun dotShake(progress: Float): Float {
        val step = round(progress.coerceIn(0f, 1f) * DOT_SHAKE_STEPS).toInt()
        return if (step <= 0 || step >= DOT_SHAKE_STEPS) 0f else if (step % 2 == 1) 1f else -1f
    }

    const val DOT_SHAKE_STEPS = 6
    const val DOT_SHAKE_MS = 240

    /** The wrong-PIN shake (5.28): 3 cycles over [progress] 0..1, in units of the amplitude; ends at rest. */
    fun shake(progress: Float): Float = if (progress <= 0f || progress >= 1f) 0f else sin(2 * PI * SHAKE_CYCLES * progress).toFloat()

    const val SHAKE_CYCLES = 3
    const val SHAKE_MS = 300

    /** A dot filling in: 1 to 1.25 and back to 1 over [progress] 0..1 (5.28). */
    fun dotPop(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        return 1f + DOT_POP * (if (p < 0.5f) p * 2 else (1 - p) * 2)
    }

    const val DOT_POP = 0.25f

    /** Progress is announced in steps of 10% (5.32): the step [fraction] falls in, 0 to 10. */
    fun tenth(fraction: Float): Int = (fraction.coerceIn(0f, 1f) * 10).toInt()

    /**
     * What the lockout countdown says to TalkBack (5.30): only at the start, then at 30, 10 and 0 seconds, so the
     * spoken text changes at those points and nowhere else. [initialMs] is the wait when it began.
     */
    fun lockoutSpeech(remainingMs: Long, initialMs: Long): String {
        val sec = (remainingMs + 999) / 1000
        return when {
            sec <= 0 -> "You can enter your PIN again"
            sec <= 10 -> "Try again in 10 seconds"
            sec <= 30 -> "Try again in 30 seconds"
            else -> VaultCopy.waitText(initialMs)
        }
    }

    fun isRunning(task: Task): Boolean = task is Task.Importing || task is Task.Exporting || task is Task.ReadingFile || task is Task.MovingOut

    /**
     * The screen stays on while an import, export or file import runs: the default lock is "right away", so the screen
     * going off would stop a 5 GB task. Those run on their own progress page; moving out does not (the grid or the
     * viewer stays up), so it never pins the screen on over vault photos. Leaving the app still locks as before.
     */
    fun keepsScreenOn(task: Task): Boolean = task is Task.Importing || task is Task.Exporting || task is Task.ReadingFile

    /** How far a running task is, 0..1; null once it has ended. */
    fun fraction(task: Task): Float? = when (task) {
        is Task.Importing -> task.progress?.fraction ?: 0f
        is Task.Exporting -> part(task.bytesDone, task.bytesTotal)
        is Task.ReadingFile -> part(task.bytesDone, task.bytesTotal)
        is Task.MovingOut -> part(task.done.toLong(), task.total.toLong())
        else -> null
    }

    private fun part(done: Long, total: Long) = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)

    /** A finished task did everything asked: nothing left behind, failed or stopped. */
    fun succeeded(task: Task): Boolean = when (task) {
        is Task.Imported -> task.result.let { it.failed.isEmpty() && it.left == 0 && !it.interrupted && it.notEnoughSpace == null }
        is Task.Exported -> task.outcome is ExportOutcome.Saved
        is Task.FileImported -> task.result is FileImportResult.Imported
        is Task.MovedOut -> task.result.failed.isEmpty()
        else -> false
    }

    /** The result page's headline and the lines under it. */
    fun summary(task: Task): Pair<String, List<String>> = when (task) {
        is Task.Imported -> VaultCopy.importSummary(task.result).let { it.first() to it.drop(1) }
        is Task.Exported -> VaultCopy.exportTitle(task.outcome) to listOf(VaultCopy.exportBody(task.outcome))
        is Task.FileImported -> VaultCopy.fileImportMessage(task.result) to emptyList()
        else -> "" to emptyList()
    }
}

/** A PIN being typed on the keypad. Digits live only in this object, in memory; nothing saves them. */
@Stable
internal class PinEntry(val length: Int = PinRules.LENGTH) {
    var digits: String by mutableStateOf("")
        private set

    val count: Int get() = digits.length
    val isFull: Boolean get() = digits.length == length

    /** Adds [digit]; true when this made the PIN complete. Ignored once full. */
    fun type(digit: Char): Boolean {
        if (isFull || digit !in '0'..'9') return false
        digits += digit
        return isFull
    }

    fun backspace() {
        digits = digits.dropLast(1)
    }

    fun clear() {
        digits = ""
    }
}

/** The vault's own back stack (pages inside the open vault). Back pops; the root is never popped. */
@Stable
internal class PageStack<T>(root: T) {
    private val pages = mutableStateListOf(root)

    val top: T get() = pages.last()
    val depth: Int get() = pages.size

    fun push(page: T) {
        if (pages.last() != page) pages += page
    }

    /** False at the root. */
    fun pop(): Boolean {
        if (pages.size == 1) return false
        pages.removeAt(pages.lastIndex)
        return true
    }

    /** Back to the root. */
    fun reset() {
        while (pages.size > 1) pages.removeAt(pages.lastIndex)
    }
}
