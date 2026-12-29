package com.markfoundry.gallery.backup.cloud.rust

import com.markfoundry.sealedbucket.ffi.CodeRead
import com.markfoundry.sealedbucket.ffi.codeFormat
import com.markfoundry.sealedbucket.ffi.codeParse
import com.markfoundry.sealedbucket.ffi.codeRandom

/** The recovery code of a cloud backup through the Rust core, in plain Kotlin types: its spelling, its checksum and a fresh secret. Every call passes [RustFormat]'s gate. */
object RustCode {
    /** What a typed code reads as. [Ok.raw] is the code's 16 bytes, a copy the caller owns and wipes. */
    sealed interface Read {
        class Ok(val raw: ByteArray) : Read
        class WrongLength(val characters: Int) : Read
        class BadCharacter(val character: String) : Read
        data object BadChecksum : Read
        data object VaultCode : Read
    }

    /**
     * The verdict on [typed], tidied as the core does it (ASCII upper case, separators dropped, look-alikes mapped). UniFFI cannot take a lone
     * surrogate, and the core names a bad character whole where Kotlin names one UTF-16 unit: the caller checks the characters first.
     */
    fun parse(typed: String): Read = when (val r = RustFormat.call { codeParse(typed) }) {
        is CodeRead.Ok -> Read.Ok(r.raw)
        is CodeRead.WrongLength -> Read.WrongLength(r.characters.toInt())
        is CodeRead.BadCharacter -> Read.BadCharacter(r.character)
        CodeRead.BadChecksum -> Read.BadChecksum
        CodeRead.VaultCode -> Read.VaultCode
    }

    /** The code of a 16-byte secret as it is shown: its 32 characters (secret and checksum) in 8 groups of 4, with dashes. */
    fun format(raw: ByteArray): String = try {
        RustFormat.call { codeFormat(raw) }
    } catch (e: FormatRefusal) {
        throw if (e.why == FormatRefusal.Why.REFUSED) IllegalArgumentException(e.message, e) else e
    }

    /** A fresh secret of 16 bytes from the operating system. */
    fun random(): ByteArray = try {
        RustFormat.call { codeRandom() }
    } catch (e: FormatRefusal) {
        throw IllegalStateException(e.message, e)
    }
}
