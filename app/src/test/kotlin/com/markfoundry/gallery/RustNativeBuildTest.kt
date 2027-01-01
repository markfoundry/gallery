package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Rust format layer reaches the phone through a native library and JNA, and none of that is visible to a debug build or a unit test:
 * a library left out of the APK, a keep rule that went missing or a test-only module that leaks into a release fail on the phone, at the
 * first call. So the build files are read here, like the manifest is. The library itself is checked on the built APK by
 * `tools/play/verify-release.sh` (RUST LIB, 16 KB, ARM64 ONLY).
 */
class RustNativeBuildTest {
    private val build = File("build.gradle.kts").readText()
    private val rules = File("proguard-rules.pro").readText()

    @Test
    fun theAppPacksTheLibraryTheRustModuleBuilds() {
        assertTrue(build.contains("""jniLibs.srcDir("../sealed-bucket/kotlin/rust-bridge/build/jniLibs")"""))
        // Built before anything is packed: the folder is a source folder, so no task output wires the dependency by itself.
        assertTrue(Regex("""tasks\.named\("preBuild"\)\s*\{\s*dependsOn\(gradle\.includedBuild\("sealed-bucket"\)\.task\(":rust-bridge:androidLib"\)\)""").containsMatchIn(build))
        assertTrue(build.contains("""ndk { abiFilters += "arm64-v8a" }"""))
        // The shipped file is the one sealed-bucket/rust/ builds (verify-release.sh compares them), so AGP must not strip it again.
        assertTrue(build.contains("""keepDebugSymbols += "**/libgcb_ffi.so""""))
    }

    @Test
    fun theLibraryAndItsTestJvmAreBuiltByTheRustModule() {
        val rust = File("../sealed-bucket/kotlin/rust-bridge/build.gradle.kts").readText()
        for (task in listOf("hostLib", "androidLib")) assertTrue(task, rust.contains("""register<BuildRustLib>("$task")"""))
        // The package is a build of its own, which this one includes under the name the preBuild line uses.
        assertTrue(File("../settings.gradle.kts").readText().contains("""includeBuild("sealed-bucket/kotlin") { name = "sealed-bucket" }"""))
        assertTrue(File("../sealed-bucket/kotlin/settings.gradle.kts").readText().contains("\":rust-bridge\""))
        // A crate the library is built from but not listed as an input leaves the library stale while the bindings move on.
        val ffiPaths = Regex("""path = "\.\./([a-z]+)"""").findAll(File("../sealed-bucket/rust/ffi/Cargo.toml").readText())
        val workspacePaths = Regex("""path = "([a-z]+)"""").findAll(File("../sealed-bucket/rust/Cargo.toml").readText())
        val crates = (ffiPaths + workspacePaths).map { it.groupValues[1] }.toSet()
        assertTrue(crates.toString(), crates.containsAll(listOf("core", "engine")))
        for (crate in crates + "ffi") assertTrue(crate, rust.contains("""fileTree(rust.dir("$crate"))"""))
        // Every module that runs a test against the library takes the same path setup: the package's one copy, the app's by its path.
        assertTrue(build.contains("""apply(from = rootProject.file("sealed-bucket/kotlin/gradle/rust-tests.gradle.kts"))"""))
        assertTrue("one copy, in the package", !File("../gradle/rust-tests.gradle.kts").exists())
        for (module in listOf("core", "transport-jdk", "rust-bridge", "oracle")) {
            val file = File("../sealed-bucket/kotlin/$module/build.gradle.kts").readText()
            assertTrue(module, file.contains("""apply(from = rootProject.file("gradle/rust-tests.gradle.kts"))"""))
        }
    }

    @Test
    fun theAppAndThePackageBuildWithOneKotlinAndOneJna() {
        // The package is an included build with a buildscript of its own: a Kotlin plugin or a JNA that drifts from the app's would put two
        // of each into one build.
        fun one(file: String, pattern: String): String {
            val found = Regex(pattern, RegexOption.MULTILINE).findAll(File(file).readText()).map { it.groupValues[1] }.toList()
            assertEquals("$file: $pattern", 1, found.size)
            return found.single()
        }
        val kotlin = one("../build.gradle.kts", """id\("org\.jetbrains\.kotlin\.android"\) version "([^"]+)"""")
        assertEquals("the Compose compiler plugin", kotlin, one("../build.gradle.kts", """id\("org\.jetbrains\.kotlin\.plugin\.compose"\) version "([^"]+)""""))
        assertEquals("the package's Kotlin plugin", kotlin, one("../sealed-bucket/kotlin/build.gradle.kts", """classpath\("org\.jetbrains\.kotlin:kotlin-gradle-plugin:([^"]+)"\)"""))
        val jna = """^jnaVersion=(\S+)$"""
        assertEquals("jnaVersion", one("../gradle.properties", jna), one("../sealed-bucket/kotlin/gradle.properties", jna))
    }

    @Test
    fun cargoBuildFoldersAreIgnoredWhereCargoPutsThemAndNowhereElse() {
        // An unanchored target/ would also hide any later folder of that name, sources included. The app's covers rust/target/, left
        // in a checkout from before the package moved; the package's its own rust/target/.
        for ((file, wanted) in listOf("../.gitignore" to "/rust/target/", "../sealed-bucket/.gitignore" to "/rust/target/")) {
            val lines = File(file).readLines().map { it.trim() }
            assertTrue("$file: $wanted", wanted in lines)
            assertTrue("$file: no unanchored target", lines.none { it.trimEnd('/').endsWith("target") && !it.startsWith("/") })
        }
    }

    @Test
    fun jnaAndTheBindingsKeepTheirNamesInARelease() {
        // JNA's native side finds com.sun.jna classes by name, and the bindings' structures, callbacks and native methods are read by reflection.
        for (rule in listOf(
            "-keep class com.sun.jna.** { *; }",
            "-keepclassmembers class * extends com.sun.jna.** { public *; }",
            "-keep class com.markfoundry.sealedbucket.ffi.** { *; }",
            "-dontwarn java.awt.**",
        )) assertTrue(rule, rules.lines().any { it.trim() == rule })
    }

    @Test
    fun aBuildWithTheLibraryAndNoJnaFailsEveryTimeUnlessItIsNamedNotInstallable() {
        val guard = build.substringAfter("tasks.matching { it.name.startsWith(\"merge\") && it.name.endsWith(\"NativeLibs\") }.configureEach {").substringBefore("\n}\n")
        assertTrue("the guard is there", guard.contains("\"libgcb_ffi.so\" in packed && \"libjnidispatch.so\" !in packed") && guard.contains("throw GradleException("))
        // A flagged build's result must never let an unflagged one through: the flag is an input, and the check is never skipped as up to date or cached.
        for (line in listOf("inputs.property(\"jnaMissingOk\", missingOk)", "outputs.upToDateWhen { false }", "outputs.cacheIf { false }")) {
            assertTrue(line, guard.lines().any { it.trim() == line })
        }
        assertTrue(build.contains("providers.gradleProperty(\"jna.missing.ok\").map { it == \"true\" }.orElse(false)"))
    }

    @Test
    fun noReleaseBuildHoldsTheFormatOracle() {
        val builds = listOf("build.gradle.kts", "../sealed-bucket/kotlin/core/build.gradle.kts", "../sealed-bucket/kotlin/transport-jdk/build.gradle.kts", "../sealed-bucket/kotlin/rust-bridge/build.gradle.kts")
        for (file in builds) assertEquals(file, emptyList<String>(), oracleInRelease(File(file).readText()))
        // The scan sees the lines it should.
        assertEquals(1, oracleInRelease("    implementation(project(\":oracle\"))").size)
        assertEquals(1, oracleInRelease("    api(project(\":oracle\"))").size)
        assertEquals(1, oracleInRelease("    releaseImplementation(project(\":oracle\"))").size)
        assertEquals(0, oracleInRelease("    testImplementation(project(\":oracle\"))\n    debugImplementation(project(\":oracle\"))\n    // :oracle").size)
    }

    /** Lines that name the old format code (a test-only module) other than as a test or debug dependency, or in a comment. */
    private fun oracleInRelease(text: String): List<String> = text.lines().filter { line ->
        val t = line.trim()
        ("\":oracle\"" in t || "sealedbucket:oracle" in t) && !t.startsWith("//") && !t.startsWith("*") && !t.startsWith("testImplementation") && !t.startsWith("debugImplementation")
    }

    @Test
    fun theRustLicenceTextsOfTheAppAreTheOnesInLicenses() {
        for ((raw, licences) in listOf("licence_mpl_2_uniffi" to "MPL-2.0-UniFFI", "licence_bsd_3_subtle" to "BSD-3-Clause-subtle", "licence_mit_bytes" to "MIT-bytes")) {
            assertEquals(raw, File("../licenses/$licences.txt").readText(), File("src/main/res/raw/$raw.txt").readText())
        }
        assertTrue(File("../licenses/MPL-2.0-UniFFI.txt").readText().startsWith("Mozilla Public License Version 2.0"))
    }
}
