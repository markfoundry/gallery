package com.markfoundry.gallery.backup.cloud.engine

import com.markfoundry.gallery.backup.cloud.CoreLog
import com.markfoundry.gallery.backup.cloud.Destination
import com.markfoundry.gallery.backup.cloud.SecretWrap
import com.markfoundry.gallery.backup.cloud.library.Link
import com.markfoundry.gallery.net.BucketConsent
import com.markfoundry.sealedbucket.ffi.Cancel
import com.markfoundry.sealedbucket.ffi.ClockPort
import com.markfoundry.sealedbucket.ffi.ConsentPort
import com.markfoundry.sealedbucket.ffi.HostException
import com.markfoundry.sealedbucket.ffi.LinkSourcePort
import com.markfoundry.sealedbucket.ffi.LogPort
import com.markfoundry.sealedbucket.ffi.PlacesPort
import com.markfoundry.sealedbucket.ffi.RngPort
import com.markfoundry.sealedbucket.ffi.SecretWrapPort
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.security.SecureRandom
import com.markfoundry.sealedbucket.ffi.Destination as EngineDestination
import com.markfoundry.sealedbucket.ffi.Link as EngineLink

// The engine's simple ports over what the package has today (docs/RUST_WIRING.md section 2). The engine calls them on its own threads,
// so each is thread safe. A port method without a declared error must never throw: a throw there ends the whole engine call (section 3).

/** Wall time and the engine's back-off waits. [step]: how often a wait looks at the stop, since a `Cancel` cannot wake a thread here. */
internal class SystemClock(private val step: Long = STEP_MS) : ClockPort {
    override fun nowMs(): Long = System.currentTimeMillis()

    /** Waits [ms] or until [cancel] is pressed: false when it was. An interrupt ends the wait early, and keeps the thread's flag. */
    override fun sleepMs(ms: Long, cancel: Cancel): Boolean {
        val end = System.nanoTime() + ms.coerceIn(0, Long.MAX_VALUE / NANOS_PER_MS / 2) * NANOS_PER_MS
        while (!cancel.isCancelled()) {
            val leftNs = end - System.nanoTime()
            if (leftNs <= 0) return true
            val left = (leftNs + NANOS_PER_MS - 1) / NANOS_PER_MS
            try {
                Thread.sleep(minOf(left, step))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return !cancel.isCancelled()
            }
        }
        return false
    }

    private companion object {
        const val STEP_MS = 50L
        const val NANOS_PER_MS = 1_000_000L
    }
}

/** The engine's one source of randomness: keys, salts, codes and the upload order. */
internal class SecureRng(private val random: SecureRandom = SecureRandom()) : RngPort {
    override fun bytes(len: UInt): ByteArray {
        if (len > MAX.toUInt()) throw HostException.Failed("more random bytes than any key or salt")
        return ByteArray(len.toInt()).also(random::nextBytes)
    }

    private companion object {
        const val MAX = 1 shl 20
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
        } catch (_: RuntimeException) {
            // Nothing to tell: the line is lost, the engine's call goes on.
        }
    }
}

/** The user's consent to a host and bucket, asked before every request. A consent that cannot be read is no consent. */
internal class ConsentPortOf(private val consent: BucketConsent) : ConsentPort {
    override fun allows(host: String, bucket: String): Boolean = try {
        consent.allows(host, bucket)
    } catch (_: RuntimeException) {
        false
    }
}

/** Where the backup lives, read at each call. A choice that cannot be read is no destination (nothing is sent). */
internal class PlacesPortOf(private val chosen: () -> Destination?) : PlacesPort {
    override fun destination(): EngineDestination? = try {
        chosen()?.let { EngineDestination(it.host, it.bucket, it.prefix, it.region) }
    } catch (_: RuntimeException) {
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
    } catch (_: RuntimeException) {
        EngineLink.OFFLINE
    }
}

/**
 * The device key that seals the secrets file and the share site. Kotlin's [SecretWrap] cannot tell a lost key from changed bytes (both are a
 * [GeneralSecurityException]), so both are [HostException.Failed]; the engine reads either as "no secrets", as Kotlin's `CloudSecrets.load` does.
 */
internal class SecretWrapPortOf(private val wrap: SecretWrap) : SecretWrapPort {
    override fun seal(plain: ByteArray, ad: ByteArray): ByteArray = guarded { wrap.seal(plain, ad) }

    override fun unseal(sealed: ByteArray, ad: ByteArray): ByteArray = guarded { wrap.open(sealed, ad) }

    private inline fun guarded(block: () -> ByteArray): ByteArray = try {
        block()
    } catch (_: GeneralSecurityException) {
        throw HostException.Failed("the device key refused")
    } catch (_: ProviderException) {
        throw HostException.Failed("the key store failed")
    }
}
