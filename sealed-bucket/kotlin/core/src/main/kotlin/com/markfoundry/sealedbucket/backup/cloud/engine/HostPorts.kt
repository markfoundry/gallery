package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.backup.cloud.SecretWrap
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.ffi.Cancel
import com.markfoundry.sealedbucket.ffi.ClockPort
import com.markfoundry.sealedbucket.ffi.ConsentPort
import com.markfoundry.sealedbucket.ffi.HostException
import com.markfoundry.sealedbucket.ffi.LinkSourcePort
import com.markfoundry.sealedbucket.ffi.LogPort
import com.markfoundry.sealedbucket.ffi.PlacesPort
import com.markfoundry.sealedbucket.ffi.SecretWrapPort
import java.security.GeneralSecurityException
import java.security.ProviderException
import com.markfoundry.sealedbucket.ffi.Destination as EngineDestination
import com.markfoundry.sealedbucket.ffi.Link as EngineLink

// The engine's simple ports over what the package has today (docs/RUST_WIRING.md section 2). The engine calls them on its own threads,
// so each is thread safe. A port method without a declared error must never throw: a throw there ends the whole engine call (section 3).
// Each either answers its safe default or throws [PortFailed], never the original.

/**
 * Wall time, the engine's back-off waits and the host's elapsed clock. [elapsed]: `Host.elapsedMs`, milliseconds that only go forward and keep
 * counting while the device sleeps (the bucket's own time is its last `Date` plus the time since on it). [step]: how often a wait looks at the
 * stop, since a `Cancel` cannot wake a thread here.
 */
internal class SystemClock(private val elapsed: () -> Long = { System.nanoTime() / NANOS_PER_MS }, private val step: Long = STEP_MS) : ClockPort {
    override fun nowMs(): Long = guarded { System.currentTimeMillis() }

    override fun elapsedMs(): Long = guarded { elapsed() }

    /**
     * Waits [ms] or until [cancel] is pressed: false when it was. An interrupt of the waiting thread is a stop too (false), and the thread
     * keeps its flag for its owner, so every later wait on it is a stop at once: never a wait of 0 ms that the engine takes as waited.
     */
    override fun sleepMs(ms: Long, cancel: Cancel): Boolean = guarded {
        val end = System.nanoTime() + ms.coerceIn(0, Long.MAX_VALUE / NANOS_PER_MS / 2) * NANOS_PER_MS
        while (!cancel.isCancelled()) {
            val leftNs = end - System.nanoTime()
            if (leftNs <= 0) return@guarded true
            val left = (leftNs + NANOS_PER_MS - 1) / NANOS_PER_MS
            try {
                Thread.sleep(minOf(left, step))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return@guarded false
            }
        }
        false
    }

    private companion object {
        const val STEP_MS = 50L
        const val NANOS_PER_MS = 1_000_000L
    }
}

/** The engine's log lines (ids, counts and kinds only) to the package's [CoreLog]. A log that fails drops the line. */
internal class CoreLogPort(private val log: CoreLog) : LogPort {
    override fun d(tag: String, message: String) = quietly { log.d(tag, message) }

    override fun i(tag: String, message: String) = quietly { log.i(tag, message) }

    override fun w(tag: String, message: String) = quietly { log.w(tag, message) }

    private inline fun quietly(write: () -> Unit) {
        try {
            write()
        } catch (_: Throwable) {
            // Nothing to tell: the line is lost, the engine's call goes on.
        }
    }
}

/** The user's consent to a host and bucket, asked before every request. A consent that cannot be read is no consent. */
internal class ConsentPortOf(private val consent: BucketConsent) : ConsentPort {
    override fun allows(host: String, bucket: String): Boolean = try {
        consent.allows(host, bucket)
    } catch (_: Throwable) {
        false
    }
}

/** Where the backup lives, read at each call. A choice that cannot be read is no destination (nothing is sent). */
internal class PlacesPortOf(private val chosen: () -> Destination?) : PlacesPort {
    override fun destination(): EngineDestination? = try {
        chosen()?.let { EngineDestination(it.host, it.bucket, it.prefix, it.region) }
    } catch (_: Throwable) {
        null
    }
}

/** How the phone is connected now. A network that cannot be read is no network (nothing waits for one). */
internal class LinkSourcePortOf(private val now: () -> Link) : LinkSourcePort {
    override fun link(): EngineLink = try {
        when (now()) {
            Link.UNMETERED -> EngineLink.UNMETERED
            Link.METERED -> EngineLink.METERED
            Link.NONE -> EngineLink.OFFLINE
        }
    } catch (_: Throwable) {
        EngineLink.OFFLINE
    }
}

/**
 * The device key that seals the secrets file and the share site. Kotlin's [SecretWrap] cannot tell a lost key from changed bytes (both are a
 * [GeneralSecurityException]), so both are [HostException.Failed]; the engine reads either as "no secrets", as Kotlin's `CloudSecrets.load` does.
 * The secret handed in to seal is this side's copy and is wiped once sealed or refused. What [unseal] returns cannot be: the generated code
 * copies it across after this returns (docs/RUST_WIRING.md, section 3).
 */
internal class SecretWrapPortOf(private val wrap: SecretWrap) : SecretWrapPort {
    override fun seal(plain: ByteArray, ad: ByteArray): ByteArray = try {
        guarded { wrap.seal(plain, ad) }
    } finally {
        plain.fill(0)
    }

    override fun unseal(sealed: ByteArray, ad: ByteArray): ByteArray = guarded { wrap.open(sealed, ad) }

    private inline fun guarded(block: () -> ByteArray): ByteArray = try {
        block()
    } catch (_: GeneralSecurityException) {
        throw HostException.Failed("the device key refused")
    } catch (_: ProviderException) {
        throw HostException.Failed("the key store failed")
    }
}
