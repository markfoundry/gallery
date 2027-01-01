import javax.inject.Inject
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The door to the Rust format layer: the Kotlin bindings UniFFI generated from rust/ffi (checked in under src/generated, never edited) and
// the tasks that build the two native libraries from rust/ (nothing binary is in git). Plain JVM like :core: no Android, no socket.
// The module ships no JNA itself (compile only): the app brings it, so Android never gets a jar and an aar together.
plugins {
    `java-library`
    // No version: the root build has the Kotlin Gradle plugin on its classpath already, and builds run offline.
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
    sourceSets.named("main") { kotlin.srcDir("src/generated/kotlin") }
}

/**
 * Builds one native library with rust/build-libs.sh into [outDir] (build/jniLibs for Android, build/host for the JVM tests). The inputs
 * are everything cargo compiles; cargo itself (offline, locked) decides what is stale inside rust/target.
 */
abstract class BuildRustLib : DefaultTask() {
    @get:Inject
    abstract val exec: ExecOperations

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val script: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** `android` or `host`, as build-libs.sh takes it. */
    @get:Input
    abstract val flavour: Property<String>

    @get:OutputDirectory
    abstract val outDir: DirectoryProperty

    @TaskAction
    fun build() {
        exec.exec { commandLine(script.get().asFile.absolutePath, flavour.get(), "--out", outDir.get().asFile.absolutePath) }
    }
}

// The Rust workspace of the package (sealed-bucket/rust), beside this build.
val rust = layout.projectDirectory.dir("../../rust")
// What cargo compiles into the library (gcb-ffi takes the engine). A test, a README or a bench changes nothing in it.
val rustSources = files(
    fileTree(rust.dir("core")) { include("src/**", "Cargo.toml") },
    fileTree(rust.dir("engine")) { include("src/**", "Cargo.toml") },
    fileTree(rust.dir("ffi")) { include("src/**", "Cargo.toml", "uniffi.toml") },
    rust.file("Cargo.toml"),
    rust.file("Cargo.lock"),
)

val hostLib = tasks.register<BuildRustLib>("hostLib") {
    group = "rust"
    description = "libgcb_ffi.dylib for the JVM tests on this Mac: build/host."
    script.set(rust.file("build-libs.sh"))
    sources.from(rustSources)
    flavour.set("host")
    outDir.set(layout.buildDirectory.dir("host"))
}

val androidLib = tasks.register<BuildRustLib>("androidLib") {
    group = "rust"
    description = "libgcb_ffi.so for arm64-v8a: the app packs build/jniLibs."
    script.set(rust.file("build-libs.sh"))
    sources.from(rustSources)
    flavour.set("android")
    outDir.set(layout.buildDirectory.dir("jniLibs"))
    // One cargo job at a time, also inside one Gradle run.
    mustRunAfter(hostLib)
}

dependencies {
    // The module ships no JNA: the app brings it (the aar), the tests of each module add the jar.
    compileOnly("net.java.dev.jna:jna:${providers.gradleProperty("jnaVersion").get()}")

    testImplementation("junit:junit:4.13.2")
    // Reads the vectors in the smoke test; the same jar the core's tests use.
    testImplementation("org.json:json:20240303")
}

apply(from = rootProject.file("gradle/rust-tests.gradle.kts"))

// The smoke test opens objects committed under vectors/: a changed vector must run it again. The guard reads this module's own files as
// text (a dash in a comment changes no class): so must a change to any of them.
tasks.test {
    inputs.files("../../vectors").withPropertyName("vectors")
    inputs.files("src", "build.gradle.kts", "../../rust/build-libs.sh", "../gradle/rust-tests.gradle.kts").withPropertyName("scannedFiles")
}

// The Kotlin JVM plugin puts its scripting compiler plugin (for .kts script sources) on every compilation's plugin classpath. This module
// has no scripts, and that plugin's 2.5.0 jars are not in the offline Gradle cache.
configurations.matching { it.name.startsWith("kotlinCompilerPluginClasspath") }.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-scripting-compiler-embeddable")
}
