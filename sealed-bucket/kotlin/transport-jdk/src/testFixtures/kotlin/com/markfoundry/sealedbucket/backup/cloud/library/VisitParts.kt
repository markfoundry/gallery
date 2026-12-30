package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.restore.FakeRestorePhone
import com.markfoundry.sealedbucket.backup.cloud.restore.LocalMatch
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job

/**
 * The phone's parts of a library visit ([LibraryVisit]) over a [CloudRig]: a reader per session (closed with its scope), the caches in [dir], the
 * phone's own files and its look at the phone as the test sets them. For `LibraryVisitTest` here and the app's tile cases.
 */
class VisitParts(
    private val rig: CloudRig,
    private val dir: File,
    @Volatile var link: Link = Link.UNMETERED,
    @Volatile var refuse: CloudWhy? = null,
    @Volatile var phone: FakeRestorePhone? = null,
    val onPhone: Map<String, String> = emptyMap(),
    /** The phone's own files by object id, as the engine's LocalCopies answers them; every question is recorded. */
    val copies: Map<String, String> = emptyMap(),
    /** The look at the phone for the marks comes back only once this is complete (a slow phone). */
    val holdMatch: CompletableDeferred<Unit>? = null,
    /** Every question to the phone's files blocks until this opens, as the engine's does while its first look runs (a slow phone). */
    val slowPhone: CountDownLatch? = null,
    /** The session's first look at the phone throws this (a failure no one foresaw). */
    val warmThrows: Throwable? = null,
) : LibraryParts {
    val readers = CopyOnWriteArrayList<CloudReader>()
    val asked = CopyOnWriteArrayList<String>()
    val dates = CopyOnWriteArrayList<(String) -> Long?>()
    @Volatile var clearedCopies = 0
    private val local = LocalCopies { id ->
        if (id == LibraryVisit.WARM_ID) warmThrows?.let { throw it }
        slowPhone?.await()
        asked += id
        copies[id]
    }

    override fun open(scope: CoroutineScope): LibraryOpen {
        refuse?.let { return LibraryOpen.Cannot(it) }
        val r = rig.reader(link = { link })
        r.closeWith(scope.coroutineContext.job)
        readers += r
        return LibraryOpen.Ready(r)
    }

    override fun index(reader: CloudReader) = LibraryIndex(reader, SegmentCache(File(dir, SegmentCache.ROOT), reader.stamp) { FREE }, privateFolder = { it == "Private/" })

    override fun thumbs(reader: CloudReader, takenOf: (String) -> Long?): ThumbStore {
        dates += takenOf
        return ThumbStore(reader, File(dir, ThumbStore.DIR), freeBytes = { FREE }, takenOf = takenOf, phone = local)
    }

    override fun originals(reader: CloudReader, sizeOf: (String) -> Long?) = CloudOriginals(reader, File(dir, "cloud-open"), sizeOf, { FREE }, phone = local)

    /** Tier B: the id a backup would give a library file now, here by name. */
    override suspend fun match(reader: CloudReader): LocalMatch? {
        holdMatch?.await()
        return phone?.let { p -> SessionPhone({ p }, { emptyMap() }, { s -> onPhone[s.name] ?: "none" }, { "" }).match() }
    }

    override fun forgetSaved() {
        File(dir, SegmentCache.ROOT).deleteRecursively()
        ThumbStore.forget(File(dir, ThumbStore.DIR))
    }

    override fun clearSavedCopies() {
        clearedCopies++
    }
}

private const val FREE = 1L shl 40
