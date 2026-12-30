package com.markfoundry.gallery.backup.cloud.engine

import com.markfoundry.gallery.backup.BackupLedger
import com.markfoundry.gallery.backup.cloud.CoreLog
import com.markfoundry.gallery.backup.cloud.Destination
import com.markfoundry.gallery.backup.cloud.Host
import com.markfoundry.gallery.backup.cloud.SealedBucketInternal
import com.markfoundry.gallery.backup.cloud.library.Link
import com.markfoundry.gallery.net.BucketTransport
import com.markfoundry.sealedbucket.ffi.EngineRepository
import com.markfoundry.sealedbucket.ffi.LedgerPort
import com.markfoundry.sealedbucket.ffi.LinkSourcePort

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
        SystemClock(),
        SecureRng(),
        CoreLogPort(host.log),
        PlacesPortOf(destination),
    )

    /** The phone's backup ledger as the engine's port. */
    fun ledger(ledger: BackupLedger, log: CoreLog): LedgerPort = LedgerPortOf(ledger, log)

    /** How the phone is connected now, as the engine's port. */
    fun link(now: () -> Link): LinkSourcePort = LinkSourcePortOf(now)
}
