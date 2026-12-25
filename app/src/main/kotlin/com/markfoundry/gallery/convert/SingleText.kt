package com.markfoundry.gallery.convert

/** The lines of the single-photo tools, in one place so the sheet, the snackbar and TalkBack say the same. */
object SingleText {
    enum class Kind { CONVERT, COMPRESS }

    /** What a conversion run did: [name] is the new file's name when exactly one was made; [declined]: HEICs whose JPG stayed after Trash was asked. */
    class ConvertTally(
        val converted: Int,
        val before: Long,
        val after: Long,
        val name: String?,
        val stays: Map<SkipReason, Int>,
        val declined: Int,
        val fate: JpgFate,
    )

    fun progress(kind: Kind, done: Int, total: Int): String {
        val verb = if (kind == Kind.CONVERT) "Converting" else "Compressing"
        return if (total <= 1) "$verb..." else "$verb $done of $total"
    }

    fun convertResult(t: ConvertTally): String {
        val stayed = t.stays.values.sum()
        if (t.converted == 0) {
            val only = t.stays.keys.singleOrNull()
            if (stayed == 1 && only != null) return SingleRules.decide(only, t.fate)?.text ?: only.why
            return "Nothing was converted. $stayed stayed: ${ConvertText.reasons(t.stays)}."
        }
        val head = if (t.converted == 1 && stayed == 0) SingleSize.result(t.before, t.after, t.name) else SingleSize.total(t.converted, t.before, t.after)
        val tail = buildString {
            if (stayed > 0) append(". $stayed stayed: ${ConvertText.reasons(t.stays)}")
            if (t.declined > 0) append(if (t.declined == 1) ". The JPG stayed" else ". The JPGs stayed")
        }
        return "$head$tail" + if (t.converted == 1 && stayed == 0 && t.declined == 0) "" else "."
    }

    fun compressResult(saved: Int, before: Long, after: Long, name: String?, notSmaller: Int): String {
        if (saved == 0) return if (notSmaller == 1) SingleSize.NOT_SMALLER_COMPRESS else "Nothing was saved. $notSmaller would not get smaller."
        if (saved == 1 && notSmaller == 0) return SingleSize.result(before, after, name)
        val tail = if (notSmaller > 0) ". $notSmaller would not get smaller." else ""
        return SingleSize.total(saved, before, after) + tail
    }
}
