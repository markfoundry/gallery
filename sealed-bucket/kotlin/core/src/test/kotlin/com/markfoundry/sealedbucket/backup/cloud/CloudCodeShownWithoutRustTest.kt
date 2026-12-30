package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.rust.FormatUnavailable
import com.markfoundry.sealedbucket.backup.cloud.rust.RustFormat
import com.markfoundry.sealedbucket.vault.RecoveryCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.InvocationTargetException
import java.net.URL
import java.net.URLClassLoader

/**
 * A page shows the recovery code while it draws (the setup's confirm step, "show the code again"): the code as shown is spelled in Kotlin, so
 * it never loads the native library on the main thread and never fails with [FormatUnavailable]. The check runs [CloudCode] in a class loader
 * that has the package and the Rust layer's classes but no JNA, as an app built before JNA ships would.
 */
class CloudCodeShownWithoutRustTest {
    private class WithoutJna(urls: Array<URL>) : URLClassLoader(urls, getPlatformClassLoader()) {
        fun loaded(name: String) = findLoadedClass(name) != null
    }

    private fun withoutJna(): WithoutJna {
        val bindings = Class.forName("com.markfoundry.sealedbucket.ffi.FfiException")
        val anchors = listOf(CloudCode::class.java, RecoveryCode::class.java, RustFormat::class.java, bindings, Unit::class.java)
        return WithoutJna(anchors.map { it.protectionDomain.codeSource.location }.distinct().toTypedArray())
    }

    @Test
    fun aCodeIsShownWithTheNativeLibraryUnavailableAndNoRustCall() {
        val code = CloudCode.generate()
        val loader = withoutJna()
        assertTrue("the loader must not find JNA", runCatching { loader.loadClass("com.sun.jna.Native") }.isFailure)
        val type = loader.loadClass(CloudCode::class.java.name)
        val there = type.getDeclaredConstructor(ByteArray::class.java).apply { isAccessible = true }.newInstance(code.secret.copyOf())

        assertEquals(code.text, type.getMethod("getText").invoke(there))
        assertEquals(code.groups, type.getMethod("getGroups").invoke(there))
        assertEquals(code.lastFour, type.getMethod("getLastFour").invoke(there))
        assertEquals(code.forSpeech(), type.getMethod("forSpeech").invoke(there))
        assertEquals(true, type.getMethod("matchesLastFour", String::class.java).invoke(there, code.lastFour.lowercase()))
        assertFalse("showing a code reached the Rust layer", loader.loaded(RustFormat::class.java.name))

        // The control: in the same loader a typed code is read by Rust, which is unusable there.
        val companion = type.getField("Companion").get(null)
        val e = assertThrows(InvocationTargetException::class.java) { companion.javaClass.getMethod("parse", String::class.java).invoke(companion, code.text) }
        assertEquals(FormatUnavailable::class.java.name, e.cause?.javaClass?.name)
        assertTrue(loader.loaded(RustFormat::class.java.name))
        code.wipe()
    }
}
