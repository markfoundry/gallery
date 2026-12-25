package com.markfoundry.gallery.convert

import java.util.EnumMap

/** One or many photos' findings added up for the sheet: how many can go, what stays and why, what is asked to be ticked. */
object SingleSummary {
    /** [count] photos have this [reason]; [text] says what it means. */
    class Group(val reason: SkipReason, val count: Int, val text: String)

    class Summary(val ready: Int, val stays: Map<SkipReason, Int>, val toAccept: List<Group>, val notes: List<Group>)

    fun of(assessments: Collection<SingleRules.Assessment>, accepted: Set<SkipReason>): Summary {
        val stays = EnumMap<SkipReason, Int>(SkipReason::class.java)
        val asks = EnumMap<SkipReason, Int>(SkipReason::class.java)
        val notes = EnumMap<SkipReason, Int>(SkipReason::class.java)
        val texts = EnumMap<SkipReason, String>(SkipReason::class.java)
        var ready = 0
        for (a in assessments) {
            for (f in a.findings) texts.putIfAbsent(f.reason, f.text)
            // Only a photo that could go ahead asks for ticks: one that is blocked anyway has nothing to accept.
            if (a.blocks.isEmpty()) for (f in a.accepts) asks[f.reason] = (asks[f.reason] ?: 0) + 1
            for (f in a.notes) notes[f.reason] = (notes[f.reason] ?: 0) + 1
            if (a.ready(accepted)) {
                ready++
            } else {
                val why = a.blocks.firstOrNull()?.reason ?: a.accepts.first { it.reason !in accepted }.reason
                stays[why] = (stays[why] ?: 0) + 1
            }
        }
        fun groups(m: Map<SkipReason, Int>) = m.entries.sortedBy { it.key.ordinal }.map { (r, n) -> Group(r, n, texts.getValue(r)) }
        return Summary(ready, stays, groups(asks), groups(notes))
    }
}
