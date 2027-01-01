package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.ffi.BackupControlPort
import com.markfoundry.sealedbucket.ffi.EngineRepository
import com.markfoundry.sealedbucket.ffi.EngineSetup
import com.markfoundry.sealedbucket.ffi.LedgerPort
import com.markfoundry.sealedbucket.ffi.LinkSourcePort
import com.markfoundry.sealedbucket.ffi.RunNotesPort
import com.markfoundry.sealedbucket.ffi.SourceReaderPort
import com.markfoundry.sealedbucket.ffi.ThumbnailMakerPort

/**
 * The Rust engine over the package's [Host] (docs/RUST_WIRING.md, W1): its folders, device key, consent and log as the engine's ports,
 * plain [transports] for the network (the engine signs and checks every request itself, so never a gateway), and the destination read at
 * each call. Held back: no facade uses it yet (section 4 of that page); the tests drive the engine through the real library with it.
 */
@SealedBucketInternal
object EngineHost {
    fun repository(host: Host, transports: () -> BucketTransport, destination: () -> Destination?): EngineRepository = EngineRepository(
        FolderStore(host.keep),
        FolderStore(host.cache),
        SecretWrapPortOf(host.wrap),
        TransportsPortOf(transports),
        ConsentPortOf(host.consent),
        SystemClock(host.elapsedMs),
        CoreLogPort(host.log),
        PlacesPortOf(destination),
    )

    /**
     * The setup of a destination over [repository]'s folders and network, under [consent]: the form's, for exactly the host and bucket
     * typed in it, as Kotlin's `CloudSession.setup(context, consent)` takes it. Never the repository's saved consent.
     */
    fun setup(repository: EngineRepository, consent: BucketConsent): EngineSetup = repository.setup(ConsentPortOf(consent))

    /** The phone's backup ledger as the engine's port. */
    fun ledger(ledger: BackupLedger, log: CoreLog): LedgerPort = LedgerPortOf(ledger, log)

    /** How the phone is connected now, as the engine's port. */
    fun link(now: () -> Link): LinkSourcePort = LinkSourcePortOf(now)

    // The run's own ports, written by the app: each method with no declared error guarded, so a throw in it crosses as [PortFailed].
    fun reader(reader: SourceReaderPort): SourceReaderPort = GuardedReader(reader)

    fun thumbnails(maker: ThumbnailMakerPort): ThumbnailMakerPort = GuardedThumbnails(maker)

    fun control(control: BackupControlPort): BackupControlPort = GuardedControl(control)

    fun notes(notes: RunNotesPort): RunNotesPort = GuardedNotes(notes)
}
