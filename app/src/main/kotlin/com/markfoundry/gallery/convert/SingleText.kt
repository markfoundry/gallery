package com.markfoundry.gallery.convert

import com.markfoundry.gallery.AppInfo

/** The lines of the single-photo tools, in one place so the sheet, the snackbar and TalkBack say the same. */
object SingleText {
    enum class Kind { CONVERT, COMPRESS }

    const val NOT_READY = "Nothing more was converted: your tags could not be read or saved. Open Tags and choose Try again."
    const val NO_ROOM = "Not enough free space on this phone. Nothing was converted."
    const val CONVERT_FAILED = "Could not convert. Nothing was changed."
    const val COMPRESS_FAILED = "Could not compress. Nothing was changed."
    const val LEFTOVERS = "The last conversion still has something to put right (a tag or album could not move back yet). Try again in a moment."
    const val UNDO_BUSY = "Another conversion is running. Try Undo again when it ends."
    val NO_ACTIONS = "${AppInfo.NAME} cannot ask Android to move the JPG to Trash from here. Open the photo again and retry, or keep the JPG."

    /**
     * What a conversion run did. [name] is the new file's name when exactly one was made. [trashed]: JPGs now in Trash.
     * [declined]: HEICs whose JPG stayed because the Trash request was answered no. [pending]: HEICs whose JPG still waits for
     * that answer. [stuck]: HEICs whose JPG stayed but whose tags or albums could not move back to it yet.
     */
    class ConvertTally(
        val converted: Int,
        val before: Long,
        val after: Long,
        val name: String?,
        val stays: Map<SkipReason, Int>,
        val fate: JpgFate,
        val trashed: Int = 0,
        val declined: Int = 0,
        val pending: Int = 0,
        val stuck: Int = 0,
        val cancelled: Boolean = false,
        val noSpace: Boolean = false,
        val notReady: Boolean = false,
    )

    fun progress(kind: Kind, done: Int, total: Int): String {
        val verb = if (kind == Kind.CONVERT) "Converting" else "Compressing"
        return if (total <= 1) "$verb..." else "$verb $done of $total"
    }

    fun convertResult(t: ConvertTally): String {
        val stayed = t.stays.values.sum()
        if (t.converted == 0) {
            val only = t.stays.keys.singleOrNull()
            return when {
                t.noSpace -> NO_ROOM
                t.notReady -> NOT_READY
                stayed == 1 && only != null && !t.cancelled -> SingleRules.decide(only, t.fate)?.text ?: only.why
                stayed > 0 -> "${if (t.cancelled) "Cancelled. " else ""}Nothing was converted. $stayed stayed: ${ConvertText.reasons(t.stays)}."
                t.cancelled -> "Cancelled. Nothing was converted."
                else -> "Nothing was converted."
            }
        }
        val head = if (t.converted == 1 && stayed == 0) SingleSize.result(t.before, t.after, t.name) else SingleSize.total(t.converted, t.before, t.after)
        val parts = ArrayList<String>()
        if (stayed > 0) parts += "$stayed stayed: ${ConvertText.reasons(t.stays)}"
        if (t.trashed > 0) parts += if (t.trashed == 1) "The JPG is in Trash" else "The JPGs are in Trash"
        if (t.declined > 0) parts += if (t.declined == 1) "The JPG stayed" else "The JPGs stayed"
        if (t.pending > 0) parts += if (t.pending == 1) "The JPG moves to Trash when you allow it" else "The JPGs move to Trash when you allow it"
        if (t.stuck > 0) parts += if (t.stuck == 1) "1 photo's tags or albums could not move back to its JPG yet" else "${t.stuck} photos' tags or albums could not move back to their JPGs yet"
        if (t.noSpace) parts += "It stopped: not enough free space"
        if (t.notReady) parts += "It stopped: your tags could not be read or saved"
        if (t.cancelled) parts += "Cancelled"
        return if (parts.isEmpty()) head else "$head. ${parts.joinToString(". ")}."
    }

    /**
     * What a compression run did. [stayed]: photos left as they were on purpose (an animated picture, HDR or a moving part the
     * owner did not accept, a Samsung file replace would damage); [failed]: photos that could not be written or saved.
     */
    fun compressResult(saved: Int, before: Long, after: Long, name: String?, notSmaller: Int, stayed: Int = 0, failed: Int = 0, cancelled: Boolean = false): String {
        if (saved == 0) {
            return when {
                cancelled && notSmaller == 0 && stayed == 0 && failed == 0 -> "Cancelled. Nothing was saved."
                failed > 0 && notSmaller == 0 && stayed == 0 -> SingleText.COMPRESS_FAILED
                notSmaller == 1 && stayed == 0 && failed == 0 -> SingleSize.NOT_SMALLER_COMPRESS
                else -> {
                    val parts = ArrayList<String>()
                    if (notSmaller > 0) parts += "$notSmaller would not get smaller"
                    if (stayed > 0) parts += "$stayed stayed as they were"
                    if (failed > 0) parts += "$failed could not be compressed"
                    "${if (cancelled) "Cancelled. " else ""}Nothing was saved. ${parts.joinToString(". ")}."
                }
            }
        }
        val head = if (saved == 1 && notSmaller == 0 && stayed == 0 && failed == 0) SingleSize.result(before, after, name) else SingleSize.total(saved, before, after)
        val parts = ArrayList<String>()
        if (notSmaller > 0) parts += "$notSmaller would not get smaller"
        if (stayed > 0) parts += "$stayed stayed as they were"
        if (failed > 0) parts += "$failed could not be compressed"
        if (cancelled) parts += "Cancelled"
        return if (parts.isEmpty()) head else "$head. ${parts.joinToString(". ")}."
    }

    /**
     * What a start after a crash tells the owner: a run the app died in the middle of. [done] photos were converted, [notReached]
     * were not reached (they stay as they were), [duplicates] have a HEIC beside a JPG that did not go to Trash.
     */
    fun interrupted(done: Int, notReached: Int, duplicates: Int): String {
        val parts = ArrayList<String>()
        parts += "A conversion stopped part way"
        parts += "$done ${if (done == 1) "photo was" else "photos were"} converted"
        if (notReached > 0) parts += "$notReached ${if (notReached == 1) "was" else "were"} not reached and ${if (notReached == 1) "stays" else "stay"} as ${if (notReached == 1) "it was" else "they were"}"
        if (duplicates > 0) parts += "$duplicates ${if (duplicates == 1) "JPG was" else "JPGs were"} not moved to Trash, so ${if (duplicates == 1) "it has" else "they have"} a HEIC beside ${if (duplicates == 1) "it" else "them"}"
        return parts.joinToString(". ") + "."
    }
}
