package com.markfoundry.gallery.vault

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Library items waiting to move into the Vault: "Move to Vault" in a selection or the viewer puts them here and
 * opens the Vault, which takes them once it is unlocked and starts the import (design 5.32).
 *
 * In memory only, and nothing secret: these are the library's own ids and names, still in the library. A new
 * request replaces the previous one, and a request older than [MAX_AGE_MS] is dropped rather than imported, so a
 * Vault opened much later never moves photos the user no longer has in mind.
 */
class VaultInbox(private val now: () -> Long) {
    private class Request(val items: List<ImportCandidate>, val atMs: Long)

    private val request = MutableStateFlow<Request?>(null)
    private val _count = MutableStateFlow(0)

    /** How many items wait (0 = none). */
    val count: StateFlow<Int> = _count.asStateFlow()

    fun offer(items: List<ImportCandidate>) {
        val unique = items.distinctBy { it.sourceId }
        request.value = if (unique.isEmpty()) null else Request(unique, now())
        _count.value = unique.size
    }

    /** The waiting items if the request is still fresh, emptying the inbox either way. */
    fun take(): List<ImportCandidate> {
        val r = request.value
        clear()
        return if (r != null && now() - r.atMs in 0..MAX_AGE_MS) r.items else emptyList()
    }

    fun clear() {
        request.value = null
        _count.value = 0
    }

    companion object {
        const val MAX_AGE_MS = 5 * 60_000L

        /** The process's one inbox, shared by `MediaActions.moveToVault` and the Vault screens. */
        val shared = VaultInbox(VaultClock.System::elapsedMs)
    }
}
