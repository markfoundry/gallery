package com.markfoundry.gallery.settings

/**
 * The libraries inside the app and their licences, for About. [groups] are the Maven group ids a library covers; a
 * unit test checks every `implementation` line of the app's build file is covered, so the list cannot drift.
 */
object OpenSourceLicences {
    data class Library(val name: String, val licence: String, val groups: List<String>)

    val all = listOf(
        Library(
            "AndroidX and Jetpack Compose", "Apache License 2.0",
            listOf("androidx.compose", "androidx.activity", "androidx.core", "androidx.lifecycle", "androidx.navigation", "androidx.exifinterface", "androidx.work"),
        ),
        Library("Media3 (video playback)", "Apache License 2.0", listOf("androidx.media3")),
        Library("Material icons", "Apache License 2.0", listOf("androidx.compose.material")),
        Library("Coil (image loading)", "Apache License 2.0", listOf("io.coil-kt")),
        Library("Kotlin and kotlinx.coroutines", "Apache License 2.0", listOf("org.jetbrains.kotlin", "org.jetbrains.kotlinx")),
        Library("ONNX Runtime (People, on the phone)", "MIT License", listOf("com.microsoft.onnxruntime")),
        Library("Tink (Vault encryption)", "Apache License 2.0", listOf("com.google.crypto.tink")),
        Library("Bouncy Castle (Vault PIN key)", "MIT License (Bouncy Castle licence)", listOf("org.bouncycastle")),
    )

    fun covers(group: String): Boolean = all.any { lib -> lib.groups.any { group == it || group.startsWith("$it.") } }
}
